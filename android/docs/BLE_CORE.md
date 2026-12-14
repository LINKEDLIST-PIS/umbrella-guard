# BLE 통신 코어

> 브랜치 `feature/ble-core` · 기준 명세 [APP_SPEC](../../docs/APP_SPEC.md) (fw 1.1.0, proto=1)

## 요약

앱이 우산 기기(HM-10)를 **찾고, 연결하고, 명령을 보내고, 기기가 보내는 상태를 받아 화면 상태로 바꾸는** 통신 부분입니다.

| 기능 | 상태 | 명세 |
|---|---|---|
| 스캔 (FFE0 + 이름 `UMBRELLA`, 최대 10초) | ✅ | 5.3-1 |
| 연결 → 서비스 검색 → Notify 켜기 → `STATUS` / `INFO` 자동 전송 | ✅ | 5.3, F-2, 3.6 |
| GATT 작업을 하나씩 순서대로 실행 (GattQueue) | ✅ | 5.3-3 |
| 명령 완료 판정 (`OK:` + `STATE:`), 1초 무응답 시 재전송 1회 (CommandTracker) | ✅ | F-3, 3.2 |
| 쪼개지거나 붙어서 오는 Notify를 줄 단위로 재조립 | ✅ | F-4 |
| 끊기면 재연결 (133 오류는 1·2·4·8…30초 간격, 거리 끊김은 autoConnect) | ✅ | 5.3-2, 5.3-7 |
| 블루투스를 껐다 켜면 다시 연결 | ✅ | F-7 |
| 복구 불가 오류(권한, 본딩, 인증, HM-10 아님)면 재연결을 멈추고 서비스도 중지 | ✅ | 5.3.1-3 |
| 본딩 확인 (디버그 빌드는 건너뜀), 인증 오류 감지 | ✅ | 5.3.1-2, 5.3.1-3 |
| Foreground Service가 연결 유지, 상태 알림 문구 갱신 | ✅ | 5.4, F-7 |
| TX/RX/상태 로그 (Logcat + 화면) | ✅ | R-2 기반 |
| 디버그 전용 테스트 화면 (adb로 실행) | ✅ | - |
| 본딩/PIN 자동 입력, QR 등록, 수동 등록 (`DevicePairer`, `ui/`) | ✅ | F-1, F-1a, F-1b, 5.3.1 |
| 경보 알림(백그라운드), 해제할 때까지 경보음·진동(휴대폰 소리·진동·무음 모드를 따름, 경보음은 부저와 같은 0.2초 비프음), 알림의 "해제" 버튼 | ✅ 실기기 확인 | F-5 |
| 보호 중 끊김 10초 뒤 "우산과 연결이 끊겼습니다" 알림, 재연결 시 닫음 | ✅ 실기기 확인 | F-6 |
| 해제 요청 없이 보호 중 → 해제로 바뀌면 "기기가 재시작되어 보호가 해제되었습니다" 알림 | ✅ 실기기 확인 | F-8, 3.4 |

### 전체 흐름

```mermaid
flowchart TD
    UI["화면 (ui/ 또는 디버그 테스트 화면)"] -- "connect(MAC) / send(ARM)" --> SVC
    SVC["GuardService<br/>Foreground Service"] -- "connect()" --> BC
    UI -- "send(cmd)" --> BC

    subgraph BC["BleClient (BLE 전용 스레드)"]
        direction TB
        CT["CommandTracker<br/>명령 완료 판정 · 재전송"] -- "TX 바이트" --> GQ["GattQueue<br/>GATT 작업 하나씩"]
        GQ --> GATT[("Android BluetoothGatt")]
        GATT -- "Notify 바이트" --> LA["LineAssembler<br/>줄 재조립"]
        LA -- "한 줄" --> P["Protocol.parse<br/>메시지 해석"]
        P --> CT
        P --> ST["GuardUiState 갱신"]
    end

    GATT <-. "BLE (20바이트 패킷)" .-> DEV["우산 기기 HM-10<br/>또는 nRF Connect"]
    ST -- "StateFlow" --> UI
    ST -- "StateFlow" --> SVC
    BC -. "모든 사건" .-> LOG["BleLog → Logcat / 테스트 화면"]
```

### 연결 순서

```mermaid
sequenceDiagram
    participant App as BleClient
    participant Dev as 기기 (HM-10)
    App->>Dev: connectGatt (TRANSPORT_LE)
    Dev-->>App: onConnectionStateChange (CONNECTED)
    App->>Dev: discoverServices
    Dev-->>App: onServicesDiscovered (FFE0/FFE1)
    App->>Dev: CCCD 쓰기 (Notify ON)
    Dev-->>App: onDescriptorWrite → 상태 CONNECTED
    App->>Dev: "STATUS\n"
    Dev-->>App: "STATE:DISARMED"
    App->>Dev: "INFO\n" (최초 1회)
    Dev-->>App: "INFO:fw=1.1.0,proto=1,sensor=ok"
    Note over App,Dev: 사용자가 보관 시작
    App->>Dev: "ARM\n"  (pendingCommand = ARM)
    Dev-->>App: "OK:ARM"
    Dev-->>App: "STATE:SETTLING"  → ARM 완료 (pendingCommand = null)
    Dev-->>App: "STATE:ARMED" (약 3초 뒤)
```

### 연결 상태 변화

```mermaid
stateDiagram-v2
    [*] --> DISCONNECTED
    DISCONNECTED --> CONNECTING: connect(MAC)
    CONNECTING --> CONNECTED: 서비스 검색 + Notify 켜기 성공
    CONNECTING --> CONNECTING: 연결 실패(133 등) → 1·2·4·8…30초 뒤 재시도
    CONNECTED --> CONNECTING: 끊김(거리 등) → autoConnect 로 자동 재연결
    CONNECTED --> CONNECTING: 명령 무응답(재전송 후) → 재연결
    CONNECTED --> DISCONNECTED: disconnect() / 인증 오류 / HM-10 아님
    CONNECTING --> DISCONNECTED: disconnect() / 권한 없음 / 본딩 없음
    CONNECTED --> DISCONNECTED: 블루투스 꺼짐 (연결 대상은 기억)
    CONNECTING --> DISCONNECTED: 블루투스 꺼짐 (연결 대상은 기억)
    DISCONNECTED --> CONNECTING: 블루투스 다시 켜짐
```

---

## 파일별 설명

경로는 모두 `android/app/src/` 기준입니다.

### 1. `main/.../ble/BleClient.kt`: 연결의 중심

앱 전체에 하나만 있습니다(`UmbrellaGuardApp.bleClient`). 공개 함수와 모든 BLE 콜백은 **BLE 전용 스레드**(`HandlerThread "ble"`)에서 실행되므로 내부 상태에 잠금이 필요 없습니다.

**공개 함수**

| 함수 | 하는 일 |
|---|---|
| `state: StateFlow<GuardUiState>` | 화면이 구독하는 상태 (연결, 기기 모드, 처리 중 명령, 오류, INFO) |
| `scan: StateFlow<ScanState>` | 스캔 중 여부, 찾은 기기 목록 |
| `gaveUp: SharedFlow<GuardError>` | 복구 불가 오류로 재연결을 포기했을 때 한 번 알림 (`GuardService`가 받아 서비스를 멈춤) |
| `startScan(filterByName)` | FFE0(+이름 `UMBRELLA`) 필터로 최대 10초 스캔. 권한이 없거나 블루투스가 꺼져 있으면 오류 |
| `stopScan()` | 스캔 중지 |
| `connect(address)` | 해당 MAC에 연결하고, `disconnect()` 전까지 끊겨도 다시 연결 |
| `disconnect()` | 연결을 끊고 재연결도 멈춤 |
| `send(cmd)` | 명령 전송. 연결 전에는 보내지 않음. 완료 여부는 `state.pendingCommand`로 확인 |
| `release()` | 정리 (앱 종료 시) |
| `requiredPermissions()` | Android 버전별로 필요한 블루투스 권한 목록 |

**내부 흐름 (호출 순서대로)**

| 단계 | 함수 | 하는 일 |
|---|---|---|
| 스캔 | `scanCallback` → `addFound()` | 찾은 기기를 목록에 추가 (주소 기준 중복 제거) |
| | `stopScanInternal()` | 10초가 되거나 연결을 시작하면 스캔 종료 |
| 연결 | `openGatt(autoConnect)` | 예약된 재시도를 지우고 남은 연결을 닫은 뒤(연결 중복 방지), 권한, 블루투스, **본딩 여부** 확인 후 `connectGatt` |
| | `onConnectionChange()` | 연결되면 서비스 검색을 큐에 넣음. 끊기면 `closeGatt()` 후 재연결 예약 |
| | `scheduleReconnect(wasReady)` | 쓰던 중 끊김이면 autoConnect=true, 연결 실패면 1·2·4·8…30초 백오프 |
| | `onServicesFound()` | FFE0/FFE1을 찾으면 Notify 켜기를 큐에 넣음. 없으면 `SERVICE_NOT_FOUND` |
| | `enableNotify()` | `setCharacteristicNotification` + CCCD에 `01 00` 쓰기 (API 33 분기) |
| | `onNotifyEnabled()` | 성공하면 **CONNECTED**, `STATUS`와 (처음이면) `INFO` 전송. 인증 오류(5, 15)면 `AUTH_FAILED` |
| 쓰기 | `writeBytes()` | 20바이트씩 나눠 GATT 큐에 넣음 |
| | `writeChunk()` | Write Without Response가 있으면 그것을, 없으면 기본 쓰기 사용 (API 33 분기) |
| | `onWritten()` | 쓰기 완료 → 다음 GATT 작업. 인증 오류면 연결 해제 |
| 수신 | `gattCallback.onCharacteristicChanged` | 받은 바이트를 `LineAssembler`로 (API 33 이상/이하 콜백 둘 다 처리) |
| | `onLine(line)` | `Protocol.parse` → `CommandTracker`에 전달 → 상태 갱신 (STATE, ALERT→ALARM, INFO, ERR:SENSOR) |
| | `onCommandResult()` | 명령 완료/실패 처리. 무응답이면 `NO_RESPONSE` 후 재연결. INFO 무응답이면 proto=0으로 간주 |
| 정리 | `dropConnection()` | 비정상 상황: 연결을 버리고 백오프로 재연결 |
| | `disconnectInternal()` | 사용자 요청 또는 복구 불가: 끊고 재연결하지 않음 |
| | `giveUp(error)` | 복구 불가 오류: 오류 표시 + `disconnectInternal()` + `gaveUp` 알림 |
| | `onAdapterState()` | 블루투스 꺼짐: 연결을 닫고 대상은 기억. 켜짐: 백오프를 초기화하고 다시 연결 |
| | `closeGatt()` | 큐, 명령 추적, 줄 버퍼를 비우고 **`disconnect()` + `close()`** (연결 슬롯 누수 방지) |
| 보호 | `opTimeoutRunnable` | GATT 콜백이 5초 안에 안 오면 연결 재시작 |

### 2. `main/.../ble/GattQueue.kt`: GATT 작업 줄 세우기

Android BLE는 앞 작업의 콜백이 오기 전에 다음 작업을 시작하면 **조용히 실패**합니다. 이 클래스가 작업을 한 줄로 세웁니다.

| 함수 | 하는 일 |
|---|---|
| `enqueue(name, start)` | 작업 추가. 실행 중인 작업이 없으면 바로 시작 |
| `complete()` | GATT 콜백이 오면 호출 → 다음 작업 시작 |
| `clear()` | 연결이 끊기면 모두 버림 |
| `currentName`, `size` | 지금 기다리는 작업 이름 (로그용), 남은 작업 수 |

### 3. `main/.../ble/CommandTracker.kt`: 명령이 끝났는지 판단

| 명령 | 완료 조건 |
|---|---|
| `ARM` | `OK:ARM`을 받은 **뒤에** `STATE:` |
| `DISARM` | `OK:DISARM`을 받은 뒤에 `STATE:DISARMED` |
| `STATUS` | `STATE:` |
| `PING` | `PONG` |
| `INFO` | `INFO:` |

| 함수 | 하는 일 |
|---|---|
| `submit(cmd)` | 명령을 줄에 세움. 같은 명령이 이미 대기 중이면 무시 (버튼 연타 방지) |
| `onMessage(msg)` | 받은 메시지로 완료 여부 판단 |
| `reset()` | 연결이 끊기면 대기 명령과 타이머를 버림 |
| `pending` | 지금 응답을 기다리는 명령 |
| (내부) `attempt()` / `onTimeout()` | 1초 안에 완료되지 않으면 1회 재전송, 그래도 안 되면 `NoResponse` |

시간과 전송 함수를 바깥에서 주입받기 때문에 블루투스 없이 PC에서 테스트할 수 있습니다.

### 4. `main/.../ble/BleLog.kt`: 통신 기록

| 함수 | 출력 예 |
|---|---|
| `tx(text)` | `TX: ARM` (앱 → 기기) |
| `rx(text)` | `RX: STATE:ARMED` (기기 → 앱) |
| `evt(text)` | `EVT: 연결 상태: CONNECTING -> CONNECTED` |
| `err(text)` | `ERR: 연결 끊김/실패 status=133 (GATT_ERROR …)` |
| `entries` | 최근 300개 기록 (테스트 화면, 이후 통신 로그 화면 R-2) |

Logcat 태그는 `BleClient`입니다. **PIN은 절대 기록하지 않습니다.**

### 5. `main/.../ble/GuardUiState.kt`: 화면과의 약속 (UI 담당 필독)

| 타입 | 항목 | 설명 |
|---|---|---|
| `GuardUiState` | `connection` | `DISCONNECTED` / `CONNECTING` / `CONNECTED` (명령을 주고받을 수 있는 상태) |
| | `address` | 연결 대상 MAC |
| | `mode` | `DISARMED` / `SETTLING` / `ARMED` / `ALARM`, 모르면 `null` |
| | `pendingCommand` | 응답을 기다리는 `ARM`/`DISARM` → "처리 중" 표시 |
| | `error` | 안내할 오류 (`GuardError`) |
| | `info` | fw, proto, sensor. `needsAppUpdate`면 "앱 업데이트 필요" |
| | `lastRxAtMillis` | 마지막 수신 시각 |
| `GuardError` | `PERMISSION`, `BLUETOOTH_OFF`, `NOT_BONDED`, `AUTH_FAILED`, `SERVICE_NOT_FOUND`, `NO_RESPONSE`, `SENSOR` | 화면 문구는 UI 담당이 정함 |
| `ScanState` / `FoundDevice` | `scanning`, `devices`, `deviceId` | 수동 등록 목록용. `deviceId`는 라벨에 인쇄된 MAC 끝 6자리 |

### 6. `main/.../ble/GuardService.kt`: 백그라운드 연결 유지

| 함수 | 하는 일 |
|---|---|
| `start(context, address)` | `BLUETOOTH_CONNECT` 권한을 확인한 뒤 Foreground Service 시작 + 연결 |
| `stop(context)` | 연결을 끊고 서비스 종료 |
| `onStartCommand()` | "기기 연결 확인 중" 알림으로 foreground 시작, 상태와 `gaveUp` 구독 시작(연결 전에 구독). `gaveUp`을 받으면 `stopSelf()`. 알림의 "해제"(`ACTION_DISARM`)를 받으면 진동을 멈추고 DISARM 전송 |
| `watchAlarm()` | ALARM이면 `AlarmAlert`로 해제할 때까지 소리·진동(휴대폰 모드를 따름: 소리 모드는 우산 부저와 같은 0.2초 비프음+진동, 진동 모드는 진동만, 무음·방해 금지는 없음). 앱이 백그라운드면 경보 알림을 한 번 띄움(F-5). 해제되면 소리·진동과 알림을 멈춤 |
| `watchDisconnect()` | 마지막 모드가 해제가 아닐 때(보호 중) 끊기면 10초 기다린 뒤 끊김 알림(F-6). 다시 연결되면 알림을 닫음 |
| `watchRestart()` | 앱에서 DISARM을 보내지 않았는데(보낸 뒤 5초 안은 제외) 보호 중에서 DISARMED로 바뀌면 재시작 안내(F-8). 전원 차단 뒤 재연결, 연결 중 아두이노 리셋 모두 해당. 다시 보호를 시작하면 알림을 닫음 |
| `statusText()` | 상태에 따라 알림 문구 선택: 연결 확인 중 / 연결됨 · 해제 상태 / 우산 보관 중 · 연결됨 / 도난 경보 발생 |

### 7. 그 밖에 바뀐 파일

| 파일 | 변경 |
|---|---|
| `main/.../ble/Protocol.kt` | `LineAssembler.reset()` 추가: 끊길 때 받다 만 줄을 버림 |
| `main/.../UmbrellaGuardApp.kt` | `bleClient` 하나를 앱 전체에서 공유 |
| `main/res/values/strings.xml` | 상태 알림 문구 3개 추가 |
| `app/build.gradle.kts` | `BuildConfig.ALLOW_UNBONDED`: 디버그 `true`(본딩 없는 테스트 기기용), 배포 `false` |
| `debug/AndroidManifest.xml` | 디버그 빌드에만 테스트 화면 등록 |
| `debug/.../debug/BleTestActivity.kt` | 테스트 화면: 권한 요청, 스캔, 기기 선택, 명령 버튼, 색깔별 로그 |

### 8. 테스트 (`test/.../ble/`)

| 파일 | 개수 | 확인하는 것 |
|---|---|---|
| `GattQueueTest` | 3 | 순서 보장, 시작 실패 시 건너뛰기, clear |
| `CommandTrackerTest` | 10 | ARM/DISARM 완료 조건, 순서 뒤바뀐 STATE, 1초 재전송, NoResponse, 순차 전송, ERR:SENSOR, 연타, reset |
| `ProtocolTest`, `QrPayloadTest` | 8 + 5 | (기존) 메시지 해석, 줄 재조립, QR 해석 |

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-21"
.\gradlew.bat :app:testDebugUnitTest      # 26개 모두 통과
```

---

## 직접 해 보기

1. Android Studio에서 ▶ Run (또는 `.\gradlew.bat installDebug`)
2. `adb shell am start -n com.umbrellaguard.app/.debug.BleTestActivity` 로 테스트 화면을 열고 권한을 허용합니다.
3. **스캔 (10초)** 를 누릅니다. 기기가 없으면 `스캔 종료: 0대 발견`이 나오면 정상입니다.
4. 다른 폰이나 패드의 nRF Connect로 FFE0 서비스를 광고하면 목록에 나타납니다. 누르면 연결되고, 명령 버튼으로 송수신을 확인합니다.
5. Logcat 필터: `package:mine tag:BleClient`

로그 색: <span style="color:#1565C0">TX 파랑</span> · <span style="color:#2E7D32">RX 초록</span> · <span style="color:#C62828">ERR 빨강</span> · EVT 기본색

## 알려진 한계

- **디버그 빌드는 본딩을 확인하지 않습니다.** 실제 기기에 디버그 빌드로 연결하면 PIN 없이 연결을 시도하고, 쓰기에서 인증 오류(`AUTH_FAILED`)가 날 수 있습니다. 배포 빌드는 QR 등록(F-1) 흐름으로 본딩한 기기만 연결합니다.
- 서비스는 `START_NOT_STICKY`입니다. 시스템이 앱을 종료하면 다시 시작하지 않습니다. 재시작된 서비스는 연결할 기기 주소를 모르므로 `START_STICKY`는 아직 쓰지 않습니다.
- 재시작 안내(F-8)는 앱에서 보낸 DISARM만 구분합니다. 시리얼 모니터로 해제하거나, 보호 중에 시리얼 모니터를 열어 Uno가 리셋되면 재시작 알림이 뜹니다.
