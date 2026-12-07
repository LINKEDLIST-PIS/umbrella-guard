package com.umbrellaguard.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.umbrellaguard.app.R

/** 우산 일러스트 색 한 벌 (밝은 쪽, 기본, 손잡이) */
data class UmbrellaTone(val light: Color, val base: Color, val handle: Color)

val ToneIdle = UmbrellaTone(UgColors.GrayLight, UgColors.Gray, UgColors.Gray)
val ToneConnecting = UmbrellaTone(UgColors.GoldLight, UgColors.Gold, UgColors.Gold)
val ToneReady = UmbrellaTone(Color(0xFFA9DEF5), UgColors.BlueLight, UgColors.Blue)
val ToneGuarding = UmbrellaTone(UgColors.BlueLight, UgColors.Blue, UgColors.BlueDeep)
val ToneAlarm = UmbrellaTone(UgColors.AlarmLight, UgColors.Alarm, UgColors.Alarm)

/** 앱 로고: 둥근 사각 타일 + 흰 우산 */
@Composable
fun AppLogo(size: Dp, modifier: Modifier = Modifier, inverted: Boolean = false) {
    val shape = RoundedCornerShape(size * 0.28f)
    Box(
        modifier.size(size).shadow(if (inverted) 0.dp else 8.dp, shape, spotColor = UgColors.Blue)
            .clip(shape)
            .background(if (inverted) Color.White else UgColors.Blue),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_umbrella),
            contentDescription = null,
            tint = if (inverted) UgColors.Blue else Color.White,
            modifier = Modifier.size(size * 0.62f),
        )
    }
}

/** 레퍼런스의 하늘 배경: 옅은 그라데이션 + 구름 + 언덕 */
@Composable
fun SoftBackground(modifier: Modifier = Modifier, content: @Composable BoxScope.() -> Unit) {
    Box(modifier.background(UgColors.BlueMist)) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            cloud(Offset(w * 0.86f, h * 0.17f), w * 0.11f)
            cloud(Offset(w * 0.2f, h * 0.27f), w * 0.09f)
            // 언덕
            // 단색 언덕 두 겹. 가로 전체, 화면 끝까지 채워서 경계선이 생기지 않게 한다
            val hill1 = Path().apply {
                moveTo(0f, h * 0.42f)
                cubicTo(w * 0.3f, h * 0.34f, w * 0.6f, h * 0.46f, w, h * 0.5f)
                lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(hill1, UgColors.BlueSoft)
            val hill2 = Path().apply {
                moveTo(0f, h * 0.58f)
                cubicTo(w * 0.35f, h * 0.52f, w * 0.7f, h * 0.42f, w, h * 0.39f)
                lineTo(w, h); lineTo(0f, h); close()
            }
            drawPath(hill2, Color.White.copy(alpha = 0.6f))
        }
        content()
    }
}

private fun DrawScope.cloud(c: Offset, r: Float) {
    val col = Color.White.copy(alpha = 0.92f)
    drawCircle(col, r, c)
    drawCircle(col, r * 0.75f, Offset(c.x - r * 0.95f, c.y + r * 0.3f))
    drawCircle(col, r * 0.7f, Offset(c.x + r * 0.95f, c.y + r * 0.35f))
    drawRoundRect(col, Offset(c.x - r * 1.6f, c.y + r * 0.2f), Size(r * 3.2f, r * 0.85f), CornerRadius(r * 0.42f))
}

/** 큰 우산 일러스트. 색은 상태에 따라 [tone] 으로 바꾼다. */
@Composable
fun UmbrellaHero(tone: UmbrellaTone, modifier: Modifier = Modifier, sparkle: Color = tone.base) {
    Canvas(modifier) {
        val s = size.minDimension
        val cx = size.width / 2
        val top = s * 0.12f
        val rim = s * 0.52f
        val half = s * 0.44f

        // 덮개
        val canopy = Path().apply {
            moveTo(cx - half, rim)
            arcTo(Rect(cx - half, top, cx + half, rim + (rim - top)), 180f, 180f, false)
            val n = 5
            val step = half * 2 / n
            for (i in 0 until n) {
                val x0 = cx + half - step * i
                quadraticTo(x0 - step / 2, rim - s * 0.05f, x0 - step, rim)
            }
            close()
        }
        drawPath(canopy, tone.base)
        // 살 (덮개 접힌 선)
        val rib = tone.handle.copy(alpha = 0.35f)
        for (k in listOf(-0.6f, -0.2f, 0.2f, 0.6f)) {
            val p = Path().apply {
                moveTo(cx, top)
                quadraticTo(cx + half * k * 0.55f, top + (rim - top) * 0.35f, cx + half * k, rim - s * 0.015f)
            }
            drawPath(p, rib, style = Stroke(width = s * 0.008f, cap = StrokeCap.Round))
        }
        // 반사광, 물방울
        drawOval(Color.White.copy(alpha = 0.35f), Offset(cx - half * 0.62f, top + s * 0.1f), Size(half * 0.5f, s * 0.07f))
        listOf(Offset(-0.35f, 0.24f), Offset(0.05f, 0.18f), Offset(0.42f, 0.3f), Offset(-0.1f, 0.33f)).forEach { o ->
            drawOval(Color.White.copy(alpha = 0.55f), Offset(cx + half * o.x, s * o.y), Size(s * 0.022f, s * 0.03f))
        }
        // 꼭지, 대, 손잡이
        drawLine(UgColors.Charcoal, Offset(cx, top), Offset(cx, top - s * 0.05f), s * 0.022f, StrokeCap.Round)
        drawLine(UgColors.Charcoal, Offset(cx, rim - s * 0.01f), Offset(cx, s * 0.84f), s * 0.024f, StrokeCap.Round)
        val hr = s * 0.065f
        drawArc(
            tone.handle, 0f, 180f, false,
            topLeft = Offset(cx - hr * 2, s * 0.84f - hr), size = Size(hr * 2, hr * 2),
            style = Stroke(width = s * 0.04f, cap = StrokeCap.Round),
        )
        // 반짝임
        val sp = sparkle.copy(alpha = 0.8f)
        val sx = cx + half * 0.72f
        val sy = top - s * 0.01f
        drawLine(sp, Offset(sx, sy), Offset(sx + s * 0.03f, sy - s * 0.07f), s * 0.014f, StrokeCap.Round)
        drawLine(sp, Offset(sx + s * 0.05f, sy + s * 0.03f), Offset(sx + s * 0.11f, sy - s * 0.02f), s * 0.014f, StrokeCap.Round)
        drawLine(sp, Offset(sx + s * 0.07f, sy + s * 0.08f), Offset(sx + s * 0.14f, sy + s * 0.065f), s * 0.014f, StrokeCap.Round)
    }
}

/** QR 모양 아이콘 */
@Composable
fun QrGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val u = size.minDimension / 7
        val st = Stroke(width = u * 0.9f)
        fun finder(x: Float, y: Float) =
            drawRoundRect(color, Offset(x + u * 0.45f, y + u * 0.45f), Size(u * 2.1f, u * 2.1f), CornerRadius(u * 0.4f), style = st)
        finder(0f, 0f); finder(u * 4, 0f); finder(0f, u * 4)
        listOf(4f to 4f, 6f to 4f, 5f to 5f, 4f to 6f, 6f to 6f).forEach { (x, y) ->
            drawRect(color, Offset(u * x, u * y), Size(u, u))
        }
    }
}

/** 신호 모양 아이콘 (( • )) */
@Composable
fun SignalGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val c = center
        val r = size.minDimension / 2
        drawCircle(color, r * 0.18f, c)
        val st = Stroke(width = r * 0.13f, cap = StrokeCap.Round)
        for (k in listOf(0.5f, 0.85f)) {
            val tl = Offset(c.x - r * k, c.y - r * k)
            val sz = Size(r * k * 2, r * k * 2)
            drawArc(color, 140f, 80f, false, tl, sz, style = st)
            drawArc(color, -40f, 80f, false, tl, sz, style = st)
        }
    }
}

/** 아이콘 타일 + 라벨/값 카드 (레퍼런스의 연결 방식 / 센서 상태 카드) */
@Composable
fun InfoCard(
    label: String,
    value: String,
    tint: Color,
    modifier: Modifier = Modifier,
    icon: @Composable (Color) -> Unit,
) {
    Row(
        modifier.shadow(6.dp, RoundedCornerShape(22.dp), spotColor = UgColors.Blue.copy(alpha = 0.3f))
            .clip(RoundedCornerShape(22.dp)).background(Color.White)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(14.dp)).background(tint.copy(alpha = 0.13f)),
            contentAlignment = Alignment.Center,
        ) { icon(tint) }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.width(1.dp).height(30.dp).background(UgColors.GrayLight))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(label, color = UgColors.TextGray, fontSize = 12.sp)
            Text(value, color = UgColors.Charcoal, fontSize = 16.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
    }
}

/** 그라데이션 알약 버튼 */
@Composable
fun PillButton(
    label: String,
    colors: List<Color>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    leading: (@Composable () -> Unit)? = null,
    chevron: Boolean = true,
) {
    val fill = if (enabled || loading) colors else listOf(UgColors.GrayLight, UgColors.Gray)
    Box(
        modifier.fillMaxWidth().height(64.dp)
            .shadow(if (enabled) 10.dp else 0.dp, RoundedCornerShape(50), spotColor = fill.last())
            .clip(RoundedCornerShape(50))
            .background(fill.last())
            .clickable(enabled = enabled && !loading, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (loading) {
                CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(12.dp))
            } else if (leading != null) {
                leading()
                Spacer(Modifier.width(12.dp))
            }
            Text(label, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold)
            if (chevron && !loading) {
                Spacer(Modifier.width(6.dp))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = Color.White, modifier = Modifier.size(26.dp))
            }
        }
    }
}

/** 강조 밑줄이 있는 큰 문구 */
@Composable
fun Headline(text: String, accent: Color, modifier: Modifier = Modifier) {
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(text, color = UgColors.Charcoal, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.width(110.dp).height(4.dp).clip(RoundedCornerShape(50))
            .background(accent))
    }
}
