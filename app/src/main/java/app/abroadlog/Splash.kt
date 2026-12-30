package app.abroadlog

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object Splash {
    var show by mutableStateOf(false)
}

/**
 * "Takeoff", in milliseconds: icon 0 to 300, two ripples until 1750, the line sharpens until 2850,
 * a short rest until 3500, then everything fades into the app by 3900. It cannot be tapped away.
 */
@Composable
fun SplashScreen(onDone: () -> Unit) {
    val clock = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        clock.animateTo(3900f, tween(3900, easing = LinearEasing))
        onDone()
    }
    val t = clock.value
    fun span(from: Float, to: Float) = FastOutSlowInEasing.transform(((t - from) / (to - from)).coerceIn(0f, 1f))
    val words = span(1750f, 2850f)
    val leave = span(3500f, 3900f)
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = 1f - leave }.background(Color(0xFF161A14))
            // Touches stop here, so nothing underneath is pressed by accident.
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.fillMaxSize()) {
            for (start in listOf(300f, 750f)) {
                val p = ((t - start) / 1000f).coerceIn(0f, 1f)
                if (p > 0f && p < 1f)
                    drawCircle(Ac.copy(alpha = (1f - p) * 0.45f), (70 + 170 * p).dp.toPx(), style = Stroke(1.5.dp.toPx()))
            }
        }
        // Same drawable and size as the system splash, so the icon does not jump.
        Image(painterResource(R.drawable.ic_launcher_fg), null, Modifier.size(288.dp).offset(y = (-24f * leave).dp))
        Text(
            "An app for TORN travellers", color = Mu, fontSize = 15.sp,
            modifier = Modifier.offset(y = 112.dp).alpha(words).blur(((1f - words) * 12f).dp, BlurredEdgeTreatment.Unbounded)
        )
    }
}
