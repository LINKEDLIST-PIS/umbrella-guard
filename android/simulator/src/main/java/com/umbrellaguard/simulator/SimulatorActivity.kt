package com.umbrellaguard.simulator

import android.content.pm.PackageManager
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 패드용 가짜 우산 기기 화면 */
class SimulatorActivity : ComponentActivity() {

    private lateinit var server: Hm10Server

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) // 시험 중 패드가 꺼지지 않게
        // 화면 회전 등으로 Activity 가 다시 만들어져도 같은 서버를 쓴다 (서버가 여러 개 생기면 안 됨)
        server = Hm10Server.get(this)
        setContent {
            MaterialTheme {
                Surface(Modifier.fillMaxSize()) {
                    SimulatorScreen(server, Modifier.safeDrawingPadding())
                }
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) server.stop()
        super.onDestroy()
    }
}

@Composable
private fun SimulatorScreen(server: Hm10Server, modifier: Modifier = Modifier) {
    val state by server.state.collectAsStateWithLifecycle()
    val log by SimLog.entries.collectAsStateWithLifecycle()
    val context = androidx.compose.ui.platform.LocalContext.current

    var granted by remember { mutableStateOf(server.hasPermissions()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = Hm10Server.PERMISSIONS.all { p ->
            context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
        }
        if (granted) server.start()
    }
    LaunchedEffect(Unit) {
        if (granted) server.start() else launcher.launch(Hm10Server.PERMISSIONS.toTypedArray())
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss.SSS", Locale.KOREA) }

    Column(
        modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("UG 시뮬레이터 · 가짜 우산 기기 (HM-10, fw ${FirmwareSim.FW_VERSION})", style = MaterialTheme.typography.titleLarge)
        if (!granted) {
            Button(onClick = { launcher.launch(Hm10Server.PERMISSIONS.toTypedArray()) }) { Text("블루투스 권한 요청") }
        }

        // ---- 상태
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            ModeBadge(state.mode)
            Column {
                Text(
                    when {
                        !state.running -> "정지됨"
                        state.central != null -> "폰 연결됨: ${state.central}" + if (state.notifyOn) " · Notify 켜짐" else " · Notify 꺼짐"
                        state.advertising -> "광고 중 · 폰의 연결을 기다리는 중"
                        else -> "시작 중…"
                    },
                    fontWeight = FontWeight.Bold,
                )
                Text("블루투스 이름: ${state.adapterName ?: "-"}   센서: ${if (state.sensorOk) "정상" else "고장"}   패킷: ${state.packetSize}B", fontSize = 13.sp)
            }
        }

        // ---- 시작 / 정지 / 이름
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { server.start() }, enabled = granted && !state.running) { Text("시작") }
            OutlinedButton(onClick = { server.stop() }, enabled = state.running) { Text("정지") }
            OutlinedButton(onClick = { server.renameToUmbrella() }, enabled = granted) { Text("이름을 UMBRELLA로") }
            OutlinedButton(onClick = { server.restoreName() }, enabled = granted) { Text("원래 이름으로") }
        }

        // ---- 시험 버튼
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = { server.triggerMovement() }, enabled = state.mode == SimMode.ARMED) { Text("우산 움직이기 (경보)") }
            OutlinedButton(onClick = { server.disconnectCentral() }, enabled = state.central != null) { Text("연결 끊기") }
            OutlinedButton(onClick = { server.reboot() }, enabled = state.running) { Text("재부팅") }
            Text("센서 고장", fontSize = 13.sp)
            Switch(checked = !state.sensorOk, onCheckedChange = { server.setSensorOk(!it) })
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Notify 패킷 크기", fontSize = 13.sp)
            listOf(20, 7, 3).forEach { size ->
                if (state.packetSize == size) {
                    Button(onClick = {}) { Text("${size}B") }
                } else {
                    OutlinedButton(onClick = { server.setPacketSize(size) }) { Text("${size}B") }
                }
            }
            OutlinedButton(onClick = { SimLog.clear() }) { Text("로그 지우기") }
        }

        HorizontalDivider()
        Text("로그 (기기 입장: RX = 폰이 보낸 명령, TX = 기기 응답)", fontSize = 12.sp, color = Color.Gray)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), reverseLayout = true) {
            items(log.asReversed()) { e ->
                val color = when (e.kind) {
                    SimLog.Kind.RX -> Color(0xFF1565C0)
                    SimLog.Kind.TX -> Color(0xFF2E7D32)
                    SimLog.Kind.ERR -> Color(0xFFC62828)
                    SimLog.Kind.EVT -> Color.Unspecified
                }
                Text(
                    "${timeFormat.format(Date(e.atMillis))} ${e.kind.name.padEnd(3)} ${e.text}",
                    color = color,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun ModeBadge(mode: SimMode) {
    val (bg, label) = when (mode) {
        SimMode.DISARMED -> Color(0xFF9E9E9E) to "해제"
        SimMode.SETTLING -> Color(0xFFF9A825) to "준비 중"
        SimMode.ARMED -> Color(0xFF2E7D32) to "보관 중"
        SimMode.ALARM -> Color(0xFFC62828) to "경보!"
    }
    Text(
        "$label\n${mode.name}",
        color = Color.White,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}
