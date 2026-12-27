package com.krish.subextractor

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.krish.subextractor.ui.theme.Nunito
import kotlinx.coroutines.delay

/** Three-second start screen. */
@Composable
fun SplashScreen(onDone: () -> Unit) {
    val time = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        time.animateTo(1f, tween(3000, easing = LinearEasing))
    }
    // A timer of its own, so it still lasts three seconds with animations switched off.
    LaunchedEffect(Unit) {
        delay(3000)
        onDone()
    }
    Box(
        Modifier.fillMaxSize().background(Color(0xFF000000))
            .pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painterResource(R.drawable.ic_launcher_foreground), null,
                Modifier.size(220.dp).graphicsLayer {
                    val grow = (time.value * 4f).coerceAtMost(1f)
                    scaleX = 0.7f + 0.3f * grow
                    scaleY = 0.7f + 0.3f * grow
                    alpha = grow
                },
            )
            Text("Muxen", color = Color.White, fontSize = 40.sp, fontWeight = FontWeight.Bold, fontFamily = Nunito)
            Spacer(Modifier.height(28.dp))
            LinearProgressIndicator(
                progress = { time.value },
                modifier = Modifier.width(160.dp),
                color = Color(0xFFFFB68F),
                trackColor = Color(0xFF232120),
            )
        }
    }
}
