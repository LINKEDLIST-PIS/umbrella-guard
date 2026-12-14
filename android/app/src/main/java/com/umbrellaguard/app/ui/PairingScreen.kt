package com.umbrellaguard.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.umbrellaguard.app.R
import com.umbrellaguard.app.ble.PairPhase
import com.umbrellaguard.app.ble.PairResult

/** 등록(페어링) 진행 중 화면 (APP_SPEC 5.3.1). 자동 입력이 안 될 때를 위해 QR 의 PIN 을 크게 보여 준다. */
@Composable
fun PairingProgressScreen(
    state: RegisterState.InProgress,
    onCopyPin: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.pair_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.pair_device_id, state.address.replace(":", "").takeLast(6)),
            style = MaterialTheme.typography.bodyLarge,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator()
            Text(
                when {
                    state.phase == PairPhase.SEARCHING -> stringResource(R.string.pair_searching)
                    state.pinForDisplay != null -> stringResource(R.string.pair_bonding_qr)
                    else -> stringResource(R.string.pair_bonding_manual)
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        if (state.phase == PairPhase.BONDING && state.pinForDisplay != null) {
            Card(Modifier.fillMaxWidth()) {
                Column(
                    Modifier.padding(20.dp).fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(R.string.pair_pin_label), style = MaterialTheme.typography.labelLarge)
                    Text(
                        state.pinForDisplay,
                        style = MaterialTheme.typography.displayMedium,
                        fontFamily = FontFamily.Monospace,
                    )
                    OutlinedButton(onClick = onCopyPin) { Text(stringResource(R.string.action_copy_pin)) }
                }
            }
        }
        OutlinedButton(onClick = onCancel, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}

/** 등록 실패 화면 (F-1a). QR 등록은 PIN 을 지웠으므로 "다시 시도" 는 QR 을 다시 찍게 한다. */
@Composable
fun PairingFailedScreen(
    state: RegisterState.Failed,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(stringResource(R.string.pair_failed_title), style = MaterialTheme.typography.headlineSmall)
        Text(
            pairResultText(state.result),
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_retry))
        }
        OutlinedButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.action_done))
        }
    }
}

@Composable
private fun pairResultText(result: PairResult): String = stringResource(
    when (result) {
        PairResult.SUCCESS -> R.string.pair_success
        PairResult.NOT_FOUND -> R.string.pair_not_found
        PairResult.REJECTED -> R.string.pair_rejected
        PairResult.TIMEOUT -> R.string.pair_timeout
        PairResult.START_FAILED -> R.string.pair_start_failed
        PairResult.PERMISSION -> R.string.pair_permission
        PairResult.BLUETOOTH_OFF -> R.string.pair_bluetooth_off
    },
)

@Preview(showBackground = true)
@Composable
private fun PairingProgressPreview() {
    // 미리보기 전용 값. 실제 기기 PIN 이 아니다.
    MaterialTheme {
        PairingProgressScreen(
            state = RegisterState.InProgress("00:00:00:A1:B2:C3", PairPhase.BONDING, "000 000"),
            onCopyPin = {},
            onCancel = {},
        )
    }
}
