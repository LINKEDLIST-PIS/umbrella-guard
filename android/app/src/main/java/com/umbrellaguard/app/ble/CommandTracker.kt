package com.umbrellaguard.app.ble

/** 지연 실행 예약. [delayMs] 뒤에 [action] 을 실행하고, 반환된 함수를 호출하면 예약이 취소된다. */
typealias Scheduler = (delayMs: Long, action: () -> Unit) -> (() -> Unit)

/** 명령 하나의 최종 결과 */
sealed interface CommandResult {
    /** 기대한 응답을 모두 받음 */
    data object Done : CommandResult

    /** 1 초 대기 + 재전송 1 회 후에도 응답 없음 -> 연결 이상 (APP_SPEC 3.2) */
    data object NoResponse : CommandResult

    /** 기기가 ERR:<code> 로 거절 (예: ERR:SENSOR) */
    data class DeviceError(val code: String) : CommandResult
}

/**
 * 보낸 명령이 "완료"됐는지 추적한다 (APP_SPEC F-3, 3.2).
 *
 * | 명령    | 완료 조건                              |
 * |---------|----------------------------------------|
 * | ARM     | OK:ARM 을 받은 뒤 STATE:<아무 상태>      |
 * | DISARM  | OK:DISARM 을 받은 뒤 STATE:DISARMED     |
 * | STATUS  | STATE:<아무 상태>                       |
 * | PING    | PONG                                   |
 * | INFO    | INFO:...                               |
 *
 * - 명령은 한 번에 하나씩 보낸다. 앞 명령이 끝나야 다음 명령을 보낸다.
 * - [timeoutMs] 안에 완료되지 않으면 한 번 다시 보내고, 그래도 안 되면 [CommandResult.NoResponse].
 * - 같은 명령이 이미 대기 중이면 다시 넣지 않는다(버튼 연타 방지).
 *
 * 블루투스와 시간을 직접 쓰지 않고 [send], [schedule] 을 주입받으므로 PC 단위 테스트가 가능하다.
 */
class CommandTracker(
    private val send: (Command) -> Unit,
    private val schedule: Scheduler,
    private val onResult: (Command, CommandResult) -> Unit,
    private val timeoutMs: Long = 1_000L,
) {
    private val queue = ArrayDeque<Command>()
    private var current: Command? = null
    private var attempts = 0
    private var gotOk = false
    private var cancelTimeout: (() -> Unit)? = null

    /** 지금 응답을 기다리는 명령. 없으면 null */
    val pending: Command? get() = current

    fun submit(cmd: Command) {
        if (cmd == current || cmd in queue) return
        queue.addLast(cmd)
        if (current == null) startNext()
    }

    /** 기기에서 받은 메시지를 넘겨준다. 대기 중인 명령의 완료 여부를 판단한다. */
    fun onMessage(msg: DeviceMsg) {
        val cmd = current ?: return
        when {
            isDeviceError(cmd, msg) -> finish(CommandResult.DeviceError((msg as DeviceMsg.Err).code))
            isDone(cmd, msg) -> finish(CommandResult.Done)
        }
    }

    /** 연결이 끊기면 호출. 대기 중인 명령과 타이머를 모두 버린다(결과 콜백 없음). */
    fun reset() {
        cancelTimeout?.invoke()
        cancelTimeout = null
        queue.clear()
        current = null
    }

    private fun isDone(cmd: Command, msg: DeviceMsg): Boolean = when (cmd) {
        Command.ARM, Command.DISARM -> {
            if (msg is DeviceMsg.Ok && msg.cmd == cmd.name) gotOk = true
            gotOk && msg is DeviceMsg.State && (cmd == Command.ARM || msg.mode == Mode.DISARMED)
        }
        Command.STATUS -> msg is DeviceMsg.State
        Command.PING -> msg is DeviceMsg.Pong
        Command.INFO -> msg is DeviceMsg.Info
    }

    /** ARM 의 ERR:SENSOR, 초기 펌웨어가 INFO 에 ERR:UNKNOWN 으로 답하는 경우 */
    private fun isDeviceError(cmd: Command, msg: DeviceMsg): Boolean =
        msg is DeviceMsg.Err && (cmd == Command.ARM || cmd == Command.INFO)

    private fun startNext() {
        val next = queue.removeFirstOrNull() ?: return
        current = next
        attempts = 0
        gotOk = false
        attempt()
    }

    private fun attempt() {
        val cmd = current ?: return
        attempts++
        send(cmd)
        cancelTimeout = schedule(timeoutMs) { onTimeout() }
    }

    private fun onTimeout() {
        cancelTimeout = null
        if (current == null) return
        if (attempts < MAX_ATTEMPTS) attempt() else finish(CommandResult.NoResponse)
    }

    private fun finish(result: CommandResult) {
        val cmd = current ?: return
        cancelTimeout?.invoke()
        cancelTimeout = null
        current = null
        onResult(cmd, result)   // 여기서 reset() 이 불릴 수 있다 (연결 이상 -> 재연결)
        if (current == null) startNext()
    }

    private companion object {
        /** 처음 1 회 + 재전송 1 회 (APP_SPEC 3.2) */
        const val MAX_ATTEMPTS = 2
    }
}
