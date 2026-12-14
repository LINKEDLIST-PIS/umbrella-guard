package com.umbrellaguard.app.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import com.umbrellaguard.app.R
import com.umbrellaguard.app.ble.QrParseResult
import com.umbrellaguard.app.ble.QrPayload

/**
 * QR 등록 화면 (APP_SPEC F-1, 4.4, 5.3.1).
 * CAMERA 권한을 받고, 인식한 문자열을 [QrPayload.parse] 로 검사한다.
 * - Ok -> [onResult] (PIN 은 받는 쪽이 다 쓴 뒤 지운다)
 * - UnsupportedVersion -> "앱을 업데이트하세요"
 * - NotOurs -> 무시하고 계속 촬영
 */
@Composable
fun QrScanScreen(
    onResult: (QrPayload) -> Unit,
    modifier: Modifier = Modifier,
    onManualRegister: (() -> Unit)? = null,
    onBack: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    var cameraGranted by remember {
        mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var asked by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        cameraGranted = it
        asked = true
    }
    LaunchedEffect(Unit) { if (!cameraGranted) launcher.launch(Manifest.permission.CAMERA) }

    var message by remember { mutableStateOf<String?>(null) }
    val unsupported = stringResource(R.string.qr_unsupported)

    QrRegistrationContent(
        modifier = modifier,
        cameraContent = if (cameraGranted) {
            {
                QrCameraPreview(
                    onText = { raw ->
                        when (val r = QrPayload.parse(raw)) {
                            is QrParseResult.Ok -> onResult(r.payload)
                            QrParseResult.UnsupportedVersion -> message = unsupported
                            QrParseResult.NotOurs -> Unit
                        }
                    },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        } else {
            null
        },
        onManualRegister = onManualRegister,
        message = message ?: if (!cameraGranted && asked) stringResource(R.string.perm_camera_needed) else null,
        onBack = onBack,
    )
}

/** 수동 등록 화면 (APP_SPEC F-1b). 스캔 결과와 스캔 함수는 BLE 계층에서 받는다. */
@Composable
fun ScanScreen(
    onSelect: (address: String) -> Unit,
    modifier: Modifier = Modifier,
    devices: List<RegistrationDevice> = emptyList(),
    scanning: Boolean = false,
    onScan: (() -> Unit)? = null,
    message: String? = null,
    onBack: (() -> Unit)? = null,
) {
    ScanRegistrationContent(
        devices = devices,
        onSelect = onSelect,
        modifier = modifier,
        scanning = scanning,
        onScan = onScan,
        message = message,
        onBack = onBack,
    )
}


@Composable
private fun RegistrationHeader(onBack: (() -> Unit)?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(
                    painter = painterResource(R.drawable.ic_arrow_back),
                    contentDescription = stringResource(R.string.action_back),
                )
            }
        }
        Text("우산 등록", style = MaterialTheme.typography.headlineSmall)
    }
}
/** 화면에 필요한 표시용 데이터. 실제 BLE 검색 객체와는 분리한다. */
data class RegistrationDevice(
    val address: String,
    val name: String = "UMBRELLA",
) {
    val labelId: String get() = address.replace(":", "").takeLast(6).uppercase()
}

/**
 * QR 등록 화면 UI. 카메라 미리보기와 수동 등록 콜백은 밖에서 넣는다.
 * 단계 표시 → 안내 문구 → 카메라 창(모서리 틀 + 스캔 선) → 안내 카드 → 수동 등록.
 */
@Composable
fun QrRegistrationContent(
    modifier: Modifier = Modifier,
    cameraContent: (@Composable () -> Unit)? = null,
    onManualRegister: (() -> Unit)? = null,
    message: String? = null,
    onBack: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxSize()
            .background(UgColors.BlueMist)
            .padding(horizontal = 24.dp),
    ) {
        // ---- 상단: 뒤로 + 제목
        Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) {
                IconButton(onClick = onBack, modifier = Modifier.offset(x = (-12).dp)) {
                    Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.action_back), tint = UgColors.Charcoal)
                }
            }
            Text(stringResource(R.string.qr_title), color = UgColors.Charcoal, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold,
                modifier = Modifier.offset(x = if (onBack != null) (-8).dp else 0.dp))
        }

        // ---- 단계 표시
        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StepChip(1, stringResource(R.string.qr_step_scan), active = true)
            StepChip(2, stringResource(R.string.qr_step_pair), active = false)
            StepChip(3, stringResource(R.string.qr_step_done), active = false)
        }

        Spacer(Modifier.height(22.dp))
        Headline(stringResource(R.string.qr_headline), UgColors.Blue, Modifier.align(Alignment.CenterHorizontally))
        Text(stringResource(R.string.qr_sub), color = UgColors.TextGray, fontSize = 14.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
        Spacer(Modifier.height(20.dp))

        // ---- 카메라 창
        Box(
            Modifier.fillMaxWidth(0.86f).aspectRatio(1f).align(Alignment.CenterHorizontally)
                .shadow(14.dp, RoundedCornerShape(32.dp), spotColor = UgColors.Blue)
                .clip(RoundedCornerShape(32.dp)).background(UgColors.Charcoal),
            contentAlignment = Alignment.Center,
        ) {
            if (cameraContent != null) {
                cameraContent()
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    QrGlyph(Color.White.copy(alpha = 0.5f), Modifier.size(64.dp))
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.qr_camera_off), color = Color.White.copy(alpha = 0.8f), fontSize = 14.sp)
                }
            }
            ScanOverlay(Modifier.matchParentSize())
        }

        if (message != null) {
            Surface(shape = RoundedCornerShape(14.dp), color = UgColors.AlarmSoft, modifier = Modifier.fillMaxWidth().padding(top = 14.dp)) {
                Text(message, color = UgColors.Charcoal, fontSize = 13.sp, modifier = Modifier.padding(14.dp))
            }
        }

        Spacer(Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            InfoCard(stringResource(R.string.qr_where_label), stringResource(R.string.qr_where_value), UgColors.Blue, Modifier.weight(1f)) {
                QrGlyph(it, Modifier.size(22.dp))
            }
            InfoCard(stringResource(R.string.qr_pin_label), stringResource(R.string.qr_pin_value), UgColors.Gold, Modifier.weight(1f)) {
                Icon(Icons.Filled.Lock, null, tint = it, modifier = Modifier.size(22.dp))
            }
        }

        Spacer(Modifier.weight(1f))
        if (onManualRegister != null) {
            Box(
                Modifier.fillMaxWidth().padding(bottom = 22.dp).height(56.dp)
                    .clip(RoundedCornerShape(50)).background(Color.White)
                    .border(1.5.dp, UgColors.Blue.copy(alpha = 0.5f), RoundedCornerShape(50))
                    .clickable(onClick = onManualRegister),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.qr_manual), color = UgColors.Blue, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun StepChip(no: Int, label: String, active: Boolean) {
    Row(
        Modifier.clip(RoundedCornerShape(50))
            .background(if (active) UgColors.Blue else Color.White)
            .border(1.dp, if (active) UgColors.Blue else UgColors.GrayLight, RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$no", color = if (active) Color.White else UgColors.Gray, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.width(6.dp))
        Text(label, color = if (active) Color.White else UgColors.TextGray, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** 카메라 위 모서리 틀과 위아래로 움직이는 스캔 선 */
@Composable
private fun ScanOverlay(modifier: Modifier) {
    val t = rememberInfiniteTransition(label = "scan")
    val p by t.animateFloat(0f, 1f, infiniteRepeatable(tween(1800, easing = LinearEasing), RepeatMode.Reverse), label = "line")
    Canvas(modifier) {
        val inset = size.minDimension * 0.16f
        val l = inset
        val tp = inset
        val r = size.width - inset
        val b = size.height - inset
        val len = size.minDimension * 0.13f
        val st = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
        val c = Color.White
        fun corner(x: Float, y: Float, dx: Float, dy: Float) {
            drawLine(c, Offset(x, y), Offset(x + dx * len, y), st.width, StrokeCap.Round)
            drawLine(c, Offset(x, y), Offset(x, y + dy * len), st.width, StrokeCap.Round)
        }
        corner(l, tp, 1f, 1f); corner(r, tp, -1f, 1f); corner(l, b, 1f, -1f); corner(r, b, -1f, -1f)
        val y = tp + (b - tp) * p
        drawLine(UgColors.BlueLight, Offset(l + 8.dp.toPx(), y), Offset(r - 8.dp.toPx(), y), 3.dp.toPx(), StrokeCap.Round)
    }
}

/** 스캔 결과와 콜백을 받기만 한다. 여기에서는 BLE 검색 또는 페어링을 실행하지 않는다. */
@Composable
fun ScanRegistrationContent(
    devices: List<RegistrationDevice>,
    onSelect: (address: String) -> Unit,
    modifier: Modifier = Modifier,
    scanning: Boolean = false,
    onScan: (() -> Unit)? = null,
    message: String? = null,
    onBack: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RegistrationHeader(onBack)
        Text("수동 기기 등록", style = MaterialTheme.typography.titleLarge)
        Text("주변의 UMBRELLA 기기를 찾고 우산 라벨의 ID와 비교하세요.",
            style = MaterialTheme.typography.bodyMedium)
        Button(
            onClick = { onScan?.invoke() },
            enabled = onScan != null && !scanning,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (scanning) "검색 중" else "기기 검색") }

        if (scanning) {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CircularProgressIndicator()
                Text("주변 기기를 검색하고 있습니다.")
            }
        }
        if (message != null) {
            Text(message, color = MaterialTheme.colorScheme.error)
        }
        Text("검색된 기기 (${devices.size})", style = MaterialTheme.typography.titleMedium)
        if (devices.isEmpty() && !scanning) {
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Text(
                    if (onScan == null) "블루투스 검색 기능 연동 전" else "검색된 기기가 없습니다.",
                    modifier = Modifier.padding(20.dp),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        devices.forEach { device ->
            OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(device.name, style = MaterialTheme.typography.titleMedium)
                    Text("라벨 ID: ${device.labelId}", style = MaterialTheme.typography.bodyLarge)
                    Text("MAC: ${device.address}", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(
                        onClick = { onSelect(device.address) },
                        enabled = !scanning,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("이 우산 선택") }
                }
            }
        }
        Text("등록 전 우산 라벨과 검색된 기기의 ID가 같은지 확인하세요.",
            style = MaterialTheme.typography.bodySmall)
    }
}

@Preview(showBackground = true)
@Composable
private fun QrRegistrationPreview() {
    UmbrellaTheme { QrRegistrationContent(onManualRegister = {}, onBack = {}) }
}

@Preview(showBackground = true)
@Composable
private fun ScanRegistrationPreview() {
    // 예시 데이터는 미리보기에만 사용. 실제 검색 화면에는 표시하지 않는다.
    MaterialTheme {
        ScanRegistrationContent(
            devices = listOf(RegistrationDevice("00:00:00:A1:B2:C3")),
            onSelect = {},
            onScan = {},
        )
    }
}
