package app.abroadlog

import android.app.Activity
import android.provider.Settings
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/** The always-on screen. [card] is where the flight box sits, so the screen can grow out of it. */
object Aod {
    var on by mutableStateOf(false)
    var card: Rect = Rect.Zero
}

/** Share of the flight already flown, 0 to 1. */
private fun flown(t: Trip, now: Long): Float {
    val total = (t.arr - t.dep) * 1000f
    return if (total <= 0f) 0f else (1f - (t.arrMs - now) / total).coerceIn(0f, 1f)
}

/** Ripples like a drop on a pond. The drop travels along the top edge with the flight: rightward going out, leftward coming home. */
@Composable
fun Radar(t: Trip, moving: Boolean, color: Color, frameMs: Long, modifier: Modifier) {
    val secs = produceState(0f, moving) {
        val start = System.currentTimeMillis()
        while (moving) {
            withInfiniteAnimationFrameMillis { value = (System.currentTimeMillis() - start) / 1000f }
            delay(frameMs)
        }
    }
    val now by rememberNow()
    Canvas(modifier.graphicsLayer(clip = true)) {
        val p = flown(t, now)
        val along = if (t.dest == "Torn") 1f - p else p
        val edge = 16.dp.toPx()
        val at = Offset(edge + (size.width - 2 * edge) * along, edge)
        val reach = hypot(size.width, size.height)
        val s = secs.value
        for (i in 0 until 5) {
            val phase = if (moving) (s / 5f + i / 5f) % 1f else (i + 0.5f) / 5f
            drawCircle(color.copy(alpha = color.alpha * (1f - phase)), reach * phase + 1f, at, style = Stroke(1.5.dp.toPx()))
        }
        drawCircle(color, 3.dp.toPx(), at)
    }
}

@Composable
fun MoonButton(onClick: () -> Unit) {
    OutlinedButton(
        onClick = onClick, shape = RoundedCornerShape(6.dp), contentPadding = PaddingValues(0.dp),
        modifier = Modifier.size(48.dp).semantics { contentDescription = "Always-on screen" }
    ) {
        Canvas(Modifier.size(22.dp)) {
            val moon = Path().apply { addOval(Rect(0f, 0f, size.width, size.height)) }
            val bite = Path().apply { addOval(Rect(size.width * 0.32f, -size.height * 0.14f, size.width * 1.24f, size.height * 0.78f)) }
            drawPath(Path.combine(PathOperation.Difference, moon, bite), Ac)
        }
    }
}

private fun setBrightness(w: Window, v: Float) {
    val a = w.attributes
    a.screenBrightness = v
    w.attributes = a
}

@Composable
fun AodHost(vm: Vm) {
    val u by vm.ui.collectAsState()
    val trip = u.snap?.trip
    var shown by remember { mutableStateOf<Trip?>(null) }
    if (Aod.on && trip != null && shown != trip) shown = trip
    val t = shown
    if (t != null) AodScreen(t) { shown = null }
}

@Composable
private fun AodScreen(t: Trip, onClosed: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val window = (ctx as? Activity)?.window
    val p = remember { Animatable(0f) }
    LaunchedEffect(Aod.on) {
        p.animateTo(if (Aod.on) 1f else 0f, tween(800, easing = FastOutSlowInEasing))
        if (!Aod.on) onClosed()
    }
    val now by rememberNow()
    val left = (t.arrMs - now) / 1000
    // The screen may sleep again a few minutes after landing.
    val awake = Aod.on && left > -180
    DisposableEffect(awake) {
        view.keepScreenOn = awake
        onDispose { view.keepScreenOn = false }
    }
    DisposableEffect(Unit) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        bars?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars?.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars?.show(WindowInsetsCompat.Type.systemBars())
            window?.let { setBrightness(it, -1f) }
        }
    }
    LaunchedEffect(Unit) {
        val from = (Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f).coerceIn(0.05f, 1f)
        val to = min(from, 0.06f)
        snapshotFlow { p.value }.collect { v -> window?.let { setBrightness(it, from + (to - from) * v) } }
    }
    BackHandler { Aod.on = false }
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = p.value))
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { Aod.on = false }) }
    ) {
        val d = LocalDensity.current
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        val from = if (Aod.card.width > 0f) Aod.card else Rect(w * 0.1f, h * 0.3f, w * 0.9f, h * 0.6f)
        val r = lerp(from, Rect(0f, 0f, w, h), p.value)
        Box(
            Modifier.offset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                .size(with(d) { r.width.toDp() }, with(d) { r.height.toDp() })
                .clip(RoundedCornerShape((14f * (1f - p.value)).dp))
        ) {
            Radar(t, Aod.on, Ac.copy(alpha = 0.3f), 80L, Modifier.fillMaxSize())
            // Shifts a little every minute so the same pixels are not lit for hours.
            val minute = (now / 60000).toInt()
            Column(
                Modifier.align(Alignment.Center).offset(((minute % 5) - 2).times(8).dp, ((minute / 5 % 5) - 2).times(14).dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(if (t.dest == "Torn") "Torn City" else t.dest, color = Color(0xFF8F9789), fontSize = 20.sp)
                Text(
                    if (left > 0) dur(left) else "Landed", color = Color(0xFFC9D0C2),
                    fontSize = 64.sp, fontWeight = FontWeight.Light, style = NUM
                )
            }
        }
        Text(
            "Double-tap to exit", color = Color(0xFF6F776A), fontSize = 13.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp)
        )
    }
}
