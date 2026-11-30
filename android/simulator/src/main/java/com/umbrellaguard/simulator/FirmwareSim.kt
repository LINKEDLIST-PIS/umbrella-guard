package com.umbrellaguard.simulator

/** 지연 실행 예약. [delayMs] 뒤에 [action] 을 실행하고, 반환된 함수를 호출하면 예약이 취소된다. */
typealias Scheduler = (delayMs: Long, action: () -> Unit) -> (() -> Unit)

/** 기기 상태 (APP_SPEC 3.4) */
enum class SimMode { DISARMED, SETTLING, ARMED, ALARM }

/**
 * 우산 기기 펌웨어(fw 1.1.0, src/main/main.cpp)의 명령 처리와 상태 머신을 그대로 흉내 낸다.
 * 센서 대신 [triggerMovement] 버튼으로 "우산이 움직였다"를 만든다.
 *
 * 펌웨어와 같게 맞춘 부분:
 * - 명령은 대소문자 구분 없음, 최대 15 자(넘치는 글자는 버림), '\r' 또는 '\n' 으로 끝.
 *   줄바꿈 없이 100 ms 동안 입력이 없으면 명령으로 처리.
 * - "OK+" 로 시작하는 줄(HM-10 자체 알림)은 무시.
 * - ARM: 센서 고장이면 ERR:SENSOR. DISARMED 면 OK:ARM + SETTLING, 이미 무장/경보면 OK:ARM + 현재 STATE (멱등).
 * - SETTLING 3 초 뒤 ARMED. ALARM 에서는 STATE:ALARM 뒤 ALERT:MOVED 를 즉시, 이후 2 초마다.
 * - 연결되면 현재 STATE 를 한 번 보낸다(앱이 Notify 를 켜기 전이면 유실되는 것도 실제와 같다).
 *
 * 블루투스를 직접 쓰지 않으므로 PC 단위 테스트가 가능하다 (FirmwareSimTest).
 *
 * @param sendLine 기기 -> 앱 한 줄 전송 ("\r\n" 은 전송 쪽에서 붙인다)
 */
class FirmwareSim(
    private val sendLine: (String) -> Unit,
    private val schedule: Scheduler,
    private val onModeChanged: (SimMode) -> Unit = {},
) {
    var mode: SimMode = SimMode.DISARMED
        private set

    /** false 면 센서 고장 상태 (ARM 거부, INFO 의 sensor=fail) */
    var sensorOk: Boolean = true

    private val cmd = StringBuilder()
    private var cancelFlush: (() -> Unit)? = null
    private var cancelSettle: (() -> Unit)? = null
    private var cancelAlert: (() -> Unit)? = null

    /** 앱이 연결됐을 때 */
    fun onConnected() = sendState()

    /** 앱이 특성에 쓴 바이트 */
    fun onBytes(bytes: ByteArray) {
        for (b in bytes) feed((b.toInt() and 0xFF).toChar())
        cancelFlush?.invoke()
        cancelFlush = if (cmd.isNotEmpty()) {
            schedule(CMD_TIMEOUT_MS) {
                cancelFlush = null
                feed('\n')
            }
        } else {
            null
        }
    }

    /** 보관 중(ARMED)에 우산이 움직인 것처럼 경보를 낸다. ARMED 가 아니면 아무 일도 없다(false). */
    fun triggerMovement(): Boolean {
        if (mode != SimMode.ARMED) return false
        setMode(SimMode.ALARM)
        return true
    }

    /** 전원을 껐다 켠 것처럼 DISARMED 로 초기화한다. 연결은 전송 쪽에서 끊는다. */
    fun reboot() {
        cancelTimers()
        cmd.setLength(0)
        mode = SimMode.DISARMED
        onModeChanged(mode)
    }

    private fun feed(c: Char) {
        if (c == '\r' || c == '\n') {
            val s = cmd.toString()
            cmd.setLength(0)
            handle(s)
        } else if (cmd.length < CMD_MAX_LEN) {
            cmd.append(c)
        }
    }

    private fun handle(raw: String) {
        val s = raw.uppercase()
        if (s.isEmpty() || s.startsWith("OK+")) return
        when (s) {
            "ARM" -> {
                if (!sensorOk) return sendLine("ERR:SENSOR")
                sendLine("OK:ARM")
                if (mode == SimMode.DISARMED) setMode(SimMode.SETTLING) else sendState()
            }
            "DISARM" -> {
                sendLine("OK:DISARM")
                setMode(SimMode.DISARMED)
            }
            "STATUS" -> sendState()
            "PING" -> sendLine("PONG")
            "INFO" -> sendLine("INFO:fw=$FW_VERSION,proto=$PROTO_VERSION,sensor=${if (sensorOk) "ok" else "fail"}")
            else -> sendLine("ERR:UNKNOWN")
        }
    }

    private fun setMode(m: SimMode) {
        cancelTimers()
        mode = m
        onModeChanged(m)
        if (m == SimMode.SETTLING) {
            cancelSettle = schedule(SETTLE_MS) {
                cancelSettle = null
                setMode(SimMode.ARMED)
            }
        }
        sendState()
        if (m == SimMode.ALARM) alertLoop()
    }

    private fun alertLoop() {
        sendLine("ALERT:MOVED")
        cancelAlert = schedule(ALERT_REPEAT_MS) { alertLoop() }
    }

    private fun cancelTimers() {
        cancelSettle?.invoke()
        cancelSettle = null
        cancelAlert?.invoke()
        cancelAlert = null
    }

    private fun sendState() = sendLine("STATE:${mode.name}")

    companion object {
        const val FW_VERSION = "1.1.0"
        const val PROTO_VERSION = 1
        const val SETTLE_MS = 3_000L
        const val ALERT_REPEAT_MS = 2_000L
        const val CMD_TIMEOUT_MS = 100L
        const val CMD_MAX_LEN = 15
    }
}
