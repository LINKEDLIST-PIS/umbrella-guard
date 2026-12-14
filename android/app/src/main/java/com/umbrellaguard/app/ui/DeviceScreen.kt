package com.umbrellaguard.app.ui

import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.umbrellaguard.app.R
import com.umbrellaguard.app.ble.Command
import com.umbrellaguard.app.ble.Connection
import com.umbrellaguard.app.ble.GuardUiState
import com.umbrellaguard.app.ble.Mode

/**
 * 기기 화면 (APP_SPEC F-2, F-3).
 * 로고·서비스 이름·기기 선택 → 상태에 따라 색이 바뀌는 우산 → 상태 문구 → 연결/보호 카드
 * → 보호 시작/해제 통합 버튼 → QR 스캔으로 우산 추가.
 */
@Composable
fun DeviceScreen(
    state: GuardUiState,
    deviceAddress: String?,
    onArm: () -> Unit,
    onDisarm: () -> Unit,
    onRegister: () -> Unit,
    modifier: Modifier = Modifier,
    registerLabel: String = stringResource(R.string.action_add_umbrella),
    showReconnect: Boolean = false,
    onReconnect: () -> Unit = {},
    bleGranted: Boolean = true,
    onRequestBle: () -> Unit = {},
    notice: String? = null,
    noticeNeedsRegister: Boolean = false,
) {
    val look = lookOf(state, deviceAddress != null)

    SoftBackground(modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp)) {
            // ---- 로고 + 서비스 이름 + 기기 선택
            Row(Modifier.padding(top = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                AppLogo(58.dp)
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(stringResource(R.string.app_name), color = UgColors.Charcoal, fontSize = 26.sp, fontWeight = FontWeight.ExtraBold)
                    DeviceSelector(deviceAddress, registerLabel, showReconnect, onReconnect, onRegister)
                }
            }

            // ---- 우산 일러스트
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                val wobble = if (look.alarm) {
                    val t = rememberInfiniteTransition(label = "alarm")
                    t.animateFloat(-6f, 6f, infiniteRepeatable(tween(140), RepeatMode.Reverse), label = "wobble").value
                } else 0f
                UmbrellaHero(
                    tone = look.tone,
                    modifier = Modifier.fillMaxHeight(0.95f).aspectRatio(1f)
                        .graphicsLayer { rotationZ = -12f + wobble },
                )
            }

            Headline(look.headline(), look.accent, Modifier.align(Alignment.CenterHorizontally))
            Spacer(Modifier.height(18.dp))

            // ---- 연결 / 보호 카드
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                InfoCard(stringResource(R.string.label_connection), look.connectionValue(), look.connectionTint, Modifier.weight(1f)) {
                    SignalGlyph(it, Modifier.size(26.dp))
                }
                InfoCard(stringResource(R.string.label_guard), look.guardValue(), look.guardTint, Modifier.weight(1f)) {
                    Icon(Icons.Filled.Lock, null, tint = it, modifier = Modifier.size(22.dp))
                }
            }

            // ---- 안내 (권한, 오류, 다시 연결)
            Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!bleGranted) {
                    Notice(stringResource(R.string.perm_bluetooth_needed), actionLabel = stringResource(R.string.action_grant), onAction = onRequestBle)
                }
                if (notice != null) {
                    Notice(notice, warning = true, actionLabel = if (noticeNeedsRegister) registerLabel else null, onAction = onRegister)
                } else if (showReconnect) {
                    Notice(stringResource(R.string.detail_disconnected), actionLabel = stringResource(R.string.action_reconnect), onAction = onReconnect)
                }
            }
            Spacer(Modifier.height(16.dp))

            // ---- 보호 시작 / 해제 통합 버튼
            GuardButton(state, deviceAddress != null, onArm, onDisarm, onRegister, registerLabel)

            // ---- QR 스캔으로 우산 추가
            Row(
                Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp, bottom = 18.dp)
                    .clip(RoundedCornerShape(50)).clickable(onClick = onRegister).padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QrGlyph(UgColors.TextGray, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.action_scan_add), color = UgColors.TextGray, fontSize = 15.sp)
            }
        }
    }
}

@Composable
private fun DeviceSelector(
    deviceAddress: String?,
    registerLabel: String,
    showReconnect: Boolean,
    onReconnect: () -> Unit,
    onRegister: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val name = deviceAddress?.let { stringResource(R.string.device_label, deviceId(it)) }
        ?: stringResource(R.string.home_subtitle)
    Box {
        Row(
            Modifier.clip(RoundedCornerShape(50)).clickable { open = true }.padding(end = 4.dp, top = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(name, color = UgColors.TextGray, fontSize = 16.sp)
            Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.device_menu), tint = UgColors.TextGray)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = Color.White) {
            if (deviceAddress != null) {
                DropdownMenuItem(
                    text = { Text(name, fontWeight = FontWeight.SemiBold) },
                    leadingIcon = { Icon(Icons.Filled.Check, null, tint = UgColors.Blue) },
                    onClick = { open = false },
                )
            }
            if (showReconnect) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.action_reconnect)) },
                    leadingIcon = { Icon(Icons.Filled.Refresh, null) },
                    onClick = { open = false; onReconnect() },
                )
            }
            if (deviceAddress != null) HorizontalDivider()
            DropdownMenuItem(
                text = { Text(registerLabel, color = UgColors.Blue, fontWeight = FontWeight.SemiBold) },
                leadingIcon = { Icon(Icons.Filled.Add, null, tint = UgColors.Blue) },
                onClick = { open = false; onRegister() },
            )
        }
    }
}

@Composable
private fun Notice(text: String, warning: Boolean = false, actionLabel: String? = null, onAction: () -> Unit = {}) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = if (warning) UgColors.AlarmSoft else Color.White,
        border = if (warning) null else BorderStroke(1.dp, UgColors.BlueSoft),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (warning) {
                Icon(Icons.Filled.Warning, null, tint = UgColors.Alarm, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text, fontSize = 13.sp, color = UgColors.Charcoal, modifier = Modifier.weight(1f).padding(vertical = 6.dp))
            if (actionLabel != null) {
                TextButton(onClick = onAction) { Text(actionLabel, fontWeight = FontWeight.Bold, color = UgColors.Blue) }
            }
        }
    }
}

/** 보호 시작과 해제를 하나로 합친 버튼. 등록된 우산이 없으면 등록으로 안내한다. */
@Composable
private fun GuardButton(
    state: GuardUiState,
    registered: Boolean,
    onArm: () -> Unit,
    onDisarm: () -> Unit,
    onRegister: () -> Unit,
    registerLabel: String,
) {
    if (!registered) {
        PillButton(registerLabel, listOf(UgColors.BlueLight, UgColors.Blue), onRegister,
            leading = { QrGlyph(Color.White, Modifier.size(24.dp)) })
        return
    }
    val connected = state.connection == Connection.CONNECTED
    val pending = state.pendingCommand != null
    val mode = state.mode
    val arming = mode == Mode.DISARMED || mode == null || !connected
    val enabled = connected && !pending && mode != null

    val label = when {
        pending && state.pendingCommand == Command.ARM -> stringResource(R.string.pending_arm)
        pending -> stringResource(R.string.pending_disarm)
        mode == Mode.ALARM && connected -> stringResource(R.string.action_stop_alarm)
        arming -> stringResource(R.string.action_arm)
        else -> stringResource(R.string.action_disarm)
    }
    val colors = when {
        mode == Mode.ALARM && connected -> listOf(UgColors.AlarmLight, UgColors.Alarm)
        arming || state.pendingCommand == Command.ARM -> listOf(UgColors.BlueLight, UgColors.Blue)
        else -> listOf(Color(0xFF6B757B), UgColors.Charcoal)
    }
    PillButton(
        label = label,
        colors = colors,
        onClick = { if (arming) onArm() else onDisarm() },
        enabled = enabled,
        loading = pending,
        leading = { Icon(Icons.Filled.Lock, null, tint = Color.White, modifier = Modifier.size(24.dp)) },
    )
    Text(
        when {
            !connected -> stringResource(R.string.hint_need_connection)
            pending -> stringResource(R.string.pending_command)
            mode == null -> stringResource(R.string.state_unknown)
            arming -> stringResource(R.string.hint_arm)
            mode == Mode.ALARM -> stringResource(R.string.hint_alarm)
            else -> stringResource(R.string.hint_disarm)
        },
        color = UgColors.TextGray, fontSize = 12.sp,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
    )
}

/** 화면 상태 한 벌: 우산 색, 문구, 카드 값 */
private class Look(
    val tone: UmbrellaTone,
    val accent: Color,
    val headlineRes: Int,
    val connectionRes: Int,
    val connectionTint: Color,
    val guardRes: Int,
    val guardTint: Color,
    val alarm: Boolean = false,
) {
    @Composable fun headline() = stringResource(headlineRes)
    @Composable fun connectionValue() = stringResource(connectionRes)
    @Composable fun guardValue() = stringResource(guardRes)
}

private fun lookOf(state: GuardUiState, registered: Boolean): Look {
    if (!registered) return Look(ToneReady, UgColors.Blue, R.string.headline_no_device,
        R.string.conn_none, UgColors.Gray, R.string.guard_none, UgColors.Gray)
    return when (state.connection) {
        Connection.DISCONNECTED -> Look(ToneIdle, UgColors.Gray, R.string.headline_disconnected,
            R.string.conn_disconnected, UgColors.Gray, R.string.guard_none, UgColors.Gray)
        Connection.CONNECTING -> Look(ToneConnecting, UgColors.Gold, R.string.headline_connecting,
            R.string.conn_connecting, UgColors.Gold, R.string.guard_none, UgColors.Gray)
        Connection.CONNECTED -> when (state.mode) {
            Mode.ALARM -> Look(ToneAlarm, UgColors.Alarm, R.string.headline_alarm,
                R.string.conn_connected, UgColors.Blue, R.string.state_alarm, UgColors.Alarm, alarm = true)
            Mode.ARMED -> Look(ToneGuarding, UgColors.Blue, R.string.headline_armed,
                R.string.conn_connected, UgColors.Blue, R.string.state_armed, UgColors.Blue)
            Mode.SETTLING -> Look(ToneGuarding, UgColors.Gold, R.string.headline_settling,
                R.string.conn_connected, UgColors.Blue, R.string.state_settling_short, UgColors.Gold)
            Mode.DISARMED -> Look(ToneReady, UgColors.Blue, R.string.headline_ready,
                R.string.conn_connected, UgColors.Blue, R.string.state_disarmed, UgColors.Gray)
            null -> Look(ToneReady, UgColors.Blue, R.string.headline_unknown,
                R.string.conn_connected, UgColors.Blue, R.string.state_unknown, UgColors.Gray)
        }
    }
}

private fun deviceId(address: String) = address.replace(":", "").takeLast(6).uppercase()
