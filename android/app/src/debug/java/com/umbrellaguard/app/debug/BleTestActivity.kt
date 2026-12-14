package com.umbrellaguard.app.debug

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import com.umbrellaguard.app.ble.Mode
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.umbrellaguard.app.UmbrellaGuardApp
import com.umbrellaguard.app.ble.BleClient
import com.umbrellaguard.app.ble.BleLog
import com.umbrellaguard.app.ble.Command
import com.umbrellaguard.app.ble.Connection
import com.umbrellaguard.app.ble.GuardService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * BLE 통신 코어 테스트 화면 (디버그 빌드 전용).
 *
 * 스캔 -> 기기 선택(GuardService 로 연결) -> 명령 버튼 -> 송수신 로그 확인.
 * 실제 앱 화면(ui/)과 분리되어 있어서 UI 작업과 겹치지 않는다.
 */
class BleTestActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val client = (application as UmbrellaGuardApp).bleClient
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    BleTestScreen(client, Modifier.safeDrawingPadding())
                }
            }
        }
    }
}

/** 연결/기기 상태를 색으로 크게 표시 */
@Composable
private fun StatusBadge(connection: Connection, mode: Mode?) {
    val (bg, label) = when {
        connection == Connection.CONNECTING -> Color(0xFF757575) to "연결 중…"
        connection != Connection.CONNECTED -> Color(0xFF424242) to "연결 안 됨"
        mode == Mode.DISARMED -> Color(0xFF9E9E9E) to "해제"
        mode == Mode.SETTLING -> Color(0xFFF9A825) to "준비 중"
        mode == Mode.ARMED -> Color(0xFF2E7D32) to "보관 중"
        mode == Mode.ALARM -> Color(0xFFC62828) to "경보!"
        else -> Color(0xFF757575) to "상태 확인 중"
    }
    Text(
        label,
        color = Color.White,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        modifier = Modifier
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

private fun neededPermissions(): List<String> =
    BleClient.requiredPermissions() +
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }

private fun allGranted(context: Context, permissions: List<String>) = permissions.all {
    context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
}

@Composable
private fun BleTestScreen(client: BleClient, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val state by client.state.collectAsStateWithLifecycle()
    val scan by client.scan.collectAsStateWithLifecycle()
    val log by BleLog.entries.collectAsStateWithLifecycle()

    val permissions = remember { neededPermissions() }
    var granted by remember { mutableStateOf(allGranted(context, permissions)) }
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { granted = allGranted(context, permissions) }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(permissions.toTypedArray()) }

    var nameFilter by remember { mutableStateOf(true) }
    val connected = state.connection == Connection.CONNECTED
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.KOREA) }

    Column(
        modifier.fillMaxSize().padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text("BLE 테스트 (디버그 빌드 전용)", style = MaterialTheme.typography.titleMedium)
        if (!granted) {
            Button(onClick = { launcher.launch(permissions.toTypedArray()) }) { Text("권한 요청") }
        }

        // ---- 현재 상태 (GuardUiState)
        val alertCount = log.count { it.kind == BleLog.Kind.RX && it.text.startsWith("ALERT") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            StatusBadge(state.connection, state.mode)
            Column {
                Text("경보(ALERT) 수신: ${alertCount}회", fontWeight = FontWeight.Bold)
                Text("※ 경보 알림(F-5)은 아직 미구현. 이 표시와 로그로 확인", fontSize = 11.sp, color = Color.Gray)
            }
        }
        Text("연결: ${state.connection}   주소: ${state.address ?: "-"}")
        Text("기기 모드: ${state.mode ?: "-"}   처리 중: ${state.pendingCommand ?: "-"}")
        Text(
            "INFO: " + (state.info?.let { "fw=${it.fw ?: "?"} proto=${it.proto} sensor=${if (it.sensorOk) "ok" else "err"}" } ?: "-") +
                "   오류: ${state.error ?: "-"}",
        )

        // ---- 스캔
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { client.startScan(nameFilter) }, enabled = granted && !scan.scanning) {
                Text(if (scan.scanning) "스캔 중…" else "스캔 (10초)")
            }
            Checkbox(checked = nameFilter, onCheckedChange = { nameFilter = it })
            Text("이름 UMBRELLA 로 거르기", fontSize = 13.sp)
        }
        scan.devices.take(5).forEach { d ->
            OutlinedButton(
                onClick = { GuardService.start(context, d.address) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    "연결 ▶ ${d.name ?: "(이름 없음)"}  ID ${d.deviceId}  ${d.rssi}dBm" +
                        if (d.bonded) "  본딩됨" else "",
                    fontSize = 13.sp,
                )
            }
        }

        // ---- 명령
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Command.entries.forEach { cmd ->
                Button(onClick = { client.send(cmd) }, enabled = connected) { Text(cmd.name) }
            }
            OutlinedButton(onClick = { GuardService.stop(context) }) { Text("연결 해제") }
            OutlinedButton(onClick = { BleLog.clear() }) { Text("로그 지우기") }
        }

        HorizontalDivider()

        // ---- 로그 (최신이 아래)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true) {
            items(log.asReversed()) { e ->
                val color = when (e.kind) {
                    BleLog.Kind.TX -> Color(0xFF1565C0)
                    BleLog.Kind.RX -> Color(0xFF2E7D32)
                    BleLog.Kind.ERR -> Color(0xFFC62828)
                    BleLog.Kind.EVT -> Color.Unspecified
                }
                Text(
                    "${timeFormat.format(Date(e.atMillis))} ${e.kind.name.padEnd(3)} ${e.text}",
                    color = color,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                )
            }
        }
    }
}
