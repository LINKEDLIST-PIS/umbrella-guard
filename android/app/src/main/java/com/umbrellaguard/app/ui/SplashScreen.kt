package com.umbrellaguard.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.umbrellaguard.app.R

/** 시작 화면: 메인 컬러 바탕 + 로고. MainActivity 가 1초 미만으로 띄운다. */
@Composable
fun SplashScreen(modifier: Modifier = Modifier) {
    val pop = remember { Animatable(0.85f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, tween(380)) }
    Box(
        modifier.fillMaxSize().background(UgColors.Blue),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value; alpha = (pop.value - 0.85f) / 0.15f },
        ) {
            AppLogo(104.dp, inverted = true)
            Spacer(Modifier.height(22.dp))
            Text(stringResource(R.string.app_name), color = Color.White, fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
            Spacer(Modifier.height(6.dp))
            Text(stringResource(R.string.home_subtitle), color = Color.White.copy(alpha = 0.85f), fontSize = 16.sp)
        }
    }
}
