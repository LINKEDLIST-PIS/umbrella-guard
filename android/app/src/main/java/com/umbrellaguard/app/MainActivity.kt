package com.umbrellaguard.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.umbrellaguard.app.ble.BleClient
import com.umbrellaguard.app.ble.Connection
import com.umbrellaguard.app.ble.GuardError
import com.umbrellaguard.app.ble.GuardUiState
import com.umbrellaguard.app.ui.DeviceScreen
import com.umbrellaguard.app.ui.GuardViewModel
import com.umbrellaguard.app.ui.PairingFailedScreen
import com.umbrellaguard.app.ui.PairingProgressScreen
import com.umbrellaguard.app.ui.QrScanScreen
import com.umbrellaguard.app.ui.RegisterState
import com.umbrellaguard.app.ui.RegistrationDevice
import com.umbrellaguard.app.ui.ScanScreen

class MainActivity : ComponentActivity() {

    private val viewModel: GuardViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    GuardScreens(viewModel, Modifier.safeDrawingPadding())
                }
            }
        }
    }
}

private enum class Screen { DEVICE, QR, SCAN }

/** 다시 등록(QR 촬영)해야 풀리는 오류 (APP_SPEC F-1a, 5.3.1-3) */
private val NEEDS_REGISTER = setOf(GuardError.NOT_BONDED, GuardError.AUTH_FAILED, GuardError.SERVICE_NOT_FOUND)

private fun allGranted(context: Context, permissions: List<String>) = permissions.all {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun GuardScreens(vm: GuardViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by vm.state.collectAsStateWithLifecycle()
    val scan by vm.scan.collectAsStateWithLifecycle()
    val saved by vm.saved.collectAsStateWithLifecycle()
    val register by vm.register.collectAsStateWithLifecycle()
    var screen by rememberSaveable { mutableStateOf(Screen.DEVICE) }

    // ---- 블루투스 권한 (APP_SPEC 5.1)
    val blePermissions = remember { BleClient.requiredPermissions() }
    var bleGranted by remember { mutableStateOf(allGranted(context, blePermissions)) }
    val bleLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { bleGranted = allGranted(context, blePermissions) }
    val requestBle = { bleLauncher.launch(blePermissions.toTypedArray()) }
    LaunchedEffect(Unit) { if (!bleGranted) requestBle() }

    // ---- 알림 권한: 처음 보관 시작(ARM)할 때 요청 (APP_SPEC 5.4)
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }
    val onArm = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        vm.arm()
    }

    // ---- 등록된 기기가 있으면 연결을 유지한다 (F-7). 이미 연결 중이면 BleClient 가 무시한다.
    LaunchedEffect(bleGranted, saved.address) {
        if (bleGranted && saved.address != null) vm.connectSaved()
    }

    // ---- 처음 실행해서 등록된 기기가 없으면 QR 등록 화면부터
    var routed by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(saved.loaded) {
        if (saved.loaded && !routed) {
            routed = true
            if (saved.address == null) screen = Screen.QR
        }
    }

    // ---- 등록이 끝나면 기기 화면으로
    LaunchedEffect(register) {
        if (register is RegisterState.Done) {
            screen = Screen.DEVICE
            vm.acknowledgeRegistration()
        }
    }

    fun goBack() {
        screen = when (screen) {
            Screen.DEVICE, Screen.QR -> Screen.DEVICE
            Screen.SCAN -> Screen.QR
        }
    }

    // 실패 화면을 닫을 때는 기기 화면으로 간다. QR 화면으로 돌아가면 카메라가 아직 라벨을 비추고 있어
    // 같은 QR 을 바로 다시 인식해 페어링이 자동으로 반복될 수 있다(PIN 이 틀린 경우 실패가 되풀이됨).
    // 다시 시도하려면 실패 화면의 "다시 시도"를 누른다.
    fun closeFailed() {
        vm.acknowledgeRegistration()
        screen = Screen.DEVICE
    }

    val r = register
    BackHandler(enabled = screen != Screen.DEVICE || r is RegisterState.InProgress || r is RegisterState.Failed) {
        when (r) {
            is RegisterState.InProgress -> vm.cancelRegistration()
            is RegisterState.Failed -> closeFailed()
            else -> goBack()
        }
    }

    when {
        r is RegisterState.InProgress -> PairingProgressScreen(
            state = r,
            onCopyPin = vm::copyPin,
            onCancel = vm::cancelRegistration,
            modifier = modifier,
        )
        r is RegisterState.Failed -> PairingFailedScreen(
            state = r,
            onRetry = {
                if (r.viaQr) {
                    vm.acknowledgeRegistration()
                    screen = Screen.QR
                } else {
                    vm.retryManual(r.address)
                }
            },
            onClose = ::closeFailed,
            modifier = modifier,
        )
        screen == Screen.DEVICE -> DeviceHome(
            state = state,
            registered = saved.address != null,
            showNoDevice = saved.loaded && saved.address == null,
            bleGranted = bleGranted,
            onRequestBle = requestBle,
            onRegister = { screen = Screen.QR },
            onReconnect = { vm.connectSaved() },
            onArm = onArm,
            onDisarm = vm::disarm,
            modifier = modifier,
        )
        screen == Screen.QR -> QrScanScreen(
            onResult = vm::registerWithQr,
            modifier = modifier,
            onManualRegister = { screen = Screen.SCAN },
            onBack = ::goBack,
        )
        else -> ScanScreen(
            onSelect = vm::registerManual,
            modifier = modifier,
            devices = scan.devices.map { RegistrationDevice(it.address, it.name ?: "UMBRELLA") },
            scanning = scan.scanning,
            onScan = if (bleGranted) vm::startScan else requestBle,
            message = if (bleGranted) null else stringResource(R.string.perm_bluetooth_needed),
            onBack = ::goBack,
        )
    }
}

/** 기기 화면: 권한/등록/오류 안내 + DeviceScreen (상태, 보관 시작/해제) */
@Composable
private fun DeviceHome(
    state: GuardUiState,
    registered: Boolean,
    showNoDevice: Boolean,
    bleGranted: Boolean,
    onRequestBle: () -> Unit,
    onRegister: () -> Unit,
    onReconnect: () -> Unit,
    onArm: () -> Unit,
    onDisarm: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxSize()) {
        Column(
            Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (!bleGranted) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.perm_bluetooth_needed))
                        Button(onClick = onRequestBle) { Text(stringResource(R.string.action_grant)) }
                    }
                }
            }
            if (showNoDevice) {
                Text(stringResource(R.string.no_device_registered), style = MaterialTheme.typography.bodyMedium)
            }

            val error = state.error
            val errorText = errorText(error) ?: state.info?.takeIf { it.needsAppUpdate }
                ?.let { stringResource(R.string.error_app_update) }
            if (errorText != null) {
                Text(errorText, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (state.pendingCommand != null) {
                Text(stringResource(R.string.pending_command), style = MaterialTheme.typography.bodyMedium)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onRegister) {
                    Text(
                        stringResource(
                            when {
                                error in NEEDS_REGISTER -> R.string.action_register_again
                                registered -> R.string.action_register_other
                                else -> R.string.action_register
                            },
                        ),
                    )
                }
                if (registered && bleGranted && state.connection == Connection.DISCONNECTED &&
                    error !in NEEDS_REGISTER
                ) {
                    OutlinedButton(onClick = onReconnect) { Text(stringResource(R.string.action_reconnect)) }
                }
            }
        }
        DeviceScreen(
            state = state,
            onArm = onArm,
            onDisarm = onDisarm,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun errorText(error: GuardError?): String? = when (error) {
    null -> null
    GuardError.PERMISSION -> stringResource(R.string.error_permission)
    GuardError.BLUETOOTH_OFF -> stringResource(R.string.error_bluetooth_off)
    GuardError.NOT_BONDED -> stringResource(R.string.error_not_bonded)
    GuardError.AUTH_FAILED -> stringResource(R.string.error_auth_failed)
    GuardError.SERVICE_NOT_FOUND -> stringResource(R.string.error_service_not_found)
    GuardError.NO_RESPONSE -> stringResource(R.string.error_no_response)
    GuardError.SENSOR -> stringResource(R.string.error_sensor)
}
