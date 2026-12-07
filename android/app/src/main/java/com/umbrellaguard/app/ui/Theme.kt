package com.umbrellaguard.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * BS13 전용색상 (BS13 전용색상.ai)
 * - 메인 블루 #0098D8
 * - 다크그레이 #485157, 라이트그레이 #B4B4B5, 골드 #BDAE80
 * 경보(빨강)만 기능상 따로 둔다.
 */
object UgColors {
    val Blue = Color(0xFF0098D8)
    val BlueLight = Color(0xFF5CC3EE)
    val BlueDeep = Color(0xFF0076AE)
    val BlueSoft = Color(0xFFE6F5FC)
    val BlueMist = Color(0xFFF3FAFE)

    val Charcoal = Color(0xFF485157)
    val Gray = Color(0xFFB4B4B5)
    val GrayLight = Color(0xFFDCDDDE)
    val Gold = Color(0xFFBDAE80)
    val GoldLight = Color(0xFFE3DAC0)
    val TextGray = Color(0xFF717071)

    val Alarm = Color(0xFFD9463E)
    val AlarmLight = Color(0xFFF29A93)
    val AlarmSoft = Color(0xFFFDECEA)
}

private val Scheme = lightColorScheme(
    primary = UgColors.Blue,
    onPrimary = Color.White,
    primaryContainer = UgColors.BlueSoft,
    onPrimaryContainer = UgColors.BlueDeep,
    secondary = UgColors.Charcoal,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE9EBEC),
    onSecondaryContainer = UgColors.Charcoal,
    tertiary = UgColors.Gold,
    onTertiary = Color.White,
    background = UgColors.BlueMist,
    onBackground = UgColors.Charcoal,
    surface = Color.White,
    onSurface = UgColors.Charcoal,
    surfaceVariant = Color(0xFFEEF2F4),
    onSurfaceVariant = UgColors.TextGray,
    outline = UgColors.Gray,
    error = UgColors.Alarm,
    errorContainer = UgColors.AlarmSoft,
    onErrorContainer = Color(0xFF6B1410),
)

@Composable
fun UmbrellaTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Scheme, content = content)
}
