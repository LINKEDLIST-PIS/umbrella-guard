package com.umbrellaguard.app.ble

/**
 * 연결 상태.
 * CONNECTED 는 GATT 연결 + Notify 켜기까지 끝나서 **명령을 주고받을 수 있는 상태**를 뜻한다.
 */
enum class Connection { DISCONNECTED, CONNECTING, CONNECTED }

/** 화면에 안내해야 하는 오류. 화면 문구는 UI 담당이 정한다. */
enum class GuardError {
    /** 블루투스 권한 없음 (BLUETOOTH_SCAN / BLUETOOTH_CONNECT) */
    PERMISSION,

    /** 폰의 블루투스가 꺼져 있음 */
    BLUETOOTH_OFF,

    /** 등록한 기기와 본딩 정보가 없음 -> 다시 등록(QR 촬영) 안내 (APP_SPEC F-1a, 5.3.1-3) */
    NOT_BONDED,

    /** 연결은 됐지만 인증 오류(GATT 5, 15) -> 다시 페어링 안내 (APP_SPEC 5.3.1-3) */
    AUTH_FAILED,

    /** FFE0/FFE1 이 없는 기기 (HM-10 이 아님) */
    SERVICE_NOT_FOUND,

    /** 명령 재전송 후에도 응답 없음 -> 재연결 중 (APP_SPEC 3.2) */
    NO_RESPONSE,

    /** 기기 센서 오류로 보관 시작 실패 (ERR:SENSOR) */
    SENSOR,
}

/** INFO 응답 (APP_SPEC 3.6). INFO 에 응답하지 않는 초기 펌웨어는 proto = 0 으로 본다. */
data class DeviceInfo(
    val fw: String?,
    val proto: Int,
    val sensorOk: Boolean,
) {
    /** 기기 프로토콜이 앱보다 새로움 -> "앱 업데이트 필요" 안내 (아는 메시지는 계속 처리) */
    val needsAppUpdate: Boolean get() = proto > Protocol.VERSION
}

/**
 * UI 가 구독하는 상태 (APP_SPEC 5.5). BleClient 가 갱신한다.
 *
 * **UI 담당과의 약속(데이터 형식)이다.** 항목을 바꾸면 화면 코드도 함께 바꿔야 한다.
 */
data class GuardUiState(
    val connection: Connection = Connection.DISCONNECTED,
    /** 연결 대상 기기 MAC 주소 */
    val address: String? = null,
    /** 마지막으로 받은 STATE. 연결 전이거나 아직 STATUS 응답이 없으면 null */
    val mode: Mode? = null,
    val lastRxAtMillis: Long? = null,
    /** 응답을 기다리는 ARM / DISARM. 화면은 이 동안 "처리 중"을 표시한다 (F-3). */
    val pendingCommand: Command? = null,
    /** 안내할 오류. 다음 ARM/DISARM 을 보내거나 다시 연결되면 지운다. */
    val error: GuardError? = null,
    /** INFO 응답. 아직 받지 않았으면 null */
    val info: DeviceInfo? = null,
)

/** 스캔으로 찾은 기기 (수동 등록 목록, 테스트 화면) */
data class FoundDevice(
    val address: String,
    val name: String?,
    val rssi: Int,
    val bonded: Boolean,
) {
    /** 라벨에 인쇄된 기기 ID (MAC 끝 6자리, APP_SPEC 4.4) */
    val deviceId: String get() = address.replace(":", "").takeLast(6)
}

data class ScanState(
    val scanning: Boolean = false,
    val devices: List<FoundDevice> = emptyList(),
)
