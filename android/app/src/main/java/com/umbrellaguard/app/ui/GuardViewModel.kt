package com.umbrellaguard.app.ui

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.os.Build
import android.os.PersistableBundle
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.umbrellaguard.app.UmbrellaGuardApp
import com.umbrellaguard.app.ble.BleClient
import com.umbrellaguard.app.ble.BleLog
import com.umbrellaguard.app.ble.Command
import com.umbrellaguard.app.ble.DevicePairer
import com.umbrellaguard.app.ble.GuardService
import com.umbrellaguard.app.ble.GuardUiState
import com.umbrellaguard.app.ble.PairPhase
import com.umbrellaguard.app.ble.PairResult
import com.umbrellaguard.app.ble.QrPayload
import com.umbrellaguard.app.ble.ScanState
import com.umbrellaguard.app.data.DeviceStore
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 저장된 기기 주소. [loaded] 가 false 면 아직 DataStore 를 읽는 중 */
data class SavedDevice(val loaded: Boolean = false, val address: String? = null)

/** 등록(페어링) 진행 상태 */
sealed interface RegisterState {
    data object Idle : RegisterState

    /**
     * @param pinForDisplay QR 등록일 때만 있다. 자동 입력이 안 될 때 사용자가 보고 입력한다(APP_SPEC 5.3.1 대체 흐름).
     *                      등록이 끝나면(성공/실패 모두) 상태에서 사라진다.
     */
    data class InProgress(
        val address: String,
        val phase: PairPhase,
        val pinForDisplay: String?,
    ) : RegisterState

    data class Failed(val address: String, val result: PairResult, val viaQr: Boolean) : RegisterState

    data object Done : RegisterState
}

/**
 * 화면과 BLE 계층(BleClient, GuardService, DevicePairer, DeviceStore)을 잇는다.
 *
 * - 등록: QR(F-1) 또는 스캔 목록(F-1b) -> 본딩 -> 주소 저장 -> GuardService 로 연결
 * - 연결 유지: 저장된 기기가 있고 권한이 있으면 GuardService 를 시작한다(F-7)
 * - 명령: ARM / DISARM 은 BleClient 로 보낸다. 완료 여부는 state.pendingCommand 로 표시
 */
class GuardViewModel(app: Application) : AndroidViewModel(app) {

    private val client: BleClient = (app as UmbrellaGuardApp).bleClient
    private val store = DeviceStore(app)
    private val pairer = DevicePairer(app)

    val state: StateFlow<GuardUiState> = client.state
    val scan: StateFlow<ScanState> = client.scan

    val saved: StateFlow<SavedDevice> = store.savedAddress
        .map { SavedDevice(loaded = true, address = it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SavedDevice())

    private val _register = MutableStateFlow<RegisterState>(RegisterState.Idle)
    val register: StateFlow<RegisterState> = _register.asStateFlow()

    private var pairJob: Job? = null
    private var pinCopied = false

    // ------------------------------------------------------------ 연결, 명령

    /** 저장된 기기에 연결한다(이미 연결 중이면 BleClient 가 무시). 권한이 없으면 false. */
    fun connectSaved(): Boolean {
        val address = saved.value.address ?: return false
        return GuardService.start(getApplication(), address)
    }

    fun arm() = client.send(Command.ARM)

    fun disarm() = client.send(Command.DISARM)

    // ------------------------------------------------------------ 등록

    fun startScan() = client.startScan(filterByName = true)

    /** QR 등록 (F-1). 이미 등록이 진행 중이면 받은 QR 을 버린다(카메라는 프레임마다 결과를 낸다). */
    fun registerWithQr(payload: QrPayload) {
        if (pairJob?.isActive == true) return payload.clear()
        startPairing(payload.mac, payload)
    }

    /** 수동 등록 (F-1b). 사용자가 시스템 PIN 창에 직접 입력한다. */
    fun registerManual(address: String) {
        if (pairJob?.isActive == true) return
        startPairing(address, null)
    }

    /** 실패 화면의 "다시 시도". QR 등록은 PIN 을 이미 지웠으므로 QR 을 다시 찍어야 한다. */
    fun retryManual(address: String) = registerManual(address)

    fun cancelRegistration() {
        pairJob?.cancel()
        pairJob = null
        clearCopiedPin()
        _register.value = RegisterState.Idle
    }

    /** 등록 결과(완료/실패)를 확인했을 때 */
    fun acknowledgeRegistration() {
        _register.value = RegisterState.Idle
    }

    /** 대체 흐름: 화면에 보이는 PIN 을 클립보드에 복사한다 (Android 13+ 는 민감 정보로 표시). */
    fun copyPin() {
        val pin = (_register.value as? RegisterState.InProgress)?.pinForDisplay ?: return
        val clip = ClipData.newPlainText("PIN", pin.replace(" ", ""))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        clipboard()?.setPrimaryClip(clip)
        pinCopied = true
    }

    private fun startPairing(address: String, qr: QrPayload?) {
        client.stopScan()
        val pinBytes = qr?.pinBytes()
        _register.value = RegisterState.InProgress(address, PairPhase.SEARCHING, qr?.pinForDisplay())
        pairJob = viewModelScope.launch {
            val result = try {
                pairer.pair(address, pinBytes) { phase ->
                    _register.update { (it as? RegisterState.InProgress)?.copy(phase = phase) ?: it }
                }
            } finally {
                // APP_SPEC 5.3.1-4: 등록이 끝나면(성공, 실패, 취소 모두) PIN 을 메모리에서 지운다.
                pinBytes?.fill(0)
                qr?.clear()
                clearCopiedPin()
            }
            if (result == PairResult.SUCCESS) {
                store.save(address)
                BleLog.evt("등록 완료: $address")
                GuardService.start(getApplication(), address)
                _register.value = RegisterState.Done
            } else {
                _register.value = RegisterState.Failed(address, result, viaQr = qr != null)
            }
        }
    }

    private fun clearCopiedPin() {
        if (!pinCopied) return
        pinCopied = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { clipboard()?.clearPrimaryClip() }
        }
    }

    private fun clipboard(): ClipboardManager? =
        getApplication<Application>().getSystemService(ClipboardManager::class.java)

    override fun onCleared() {
        clearCopiedPin()
    }
}
