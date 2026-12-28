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
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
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
import kotlinx.coroutines.launch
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
fun Radar(t: Trip, moving: Boolean, color: Color, frameMs: Long, modifier: Modifier, behindAod: Boolean = false) {
    val secs = produceState(0f, moving) {
        val start = System.currentTimeMillis()
        while (moving) {
            if (behindAod && Aod.on) { delay(500); continue }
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
    // Only the Live tab has a flight box to grow from. Elsewhere the screen opens from the middle.
    if (t != null) AodScreen(t, u.tab == 0) { shown = null }
}

private fun Modifier.blurFade(a: Float) = this.alpha(a).blur(((1f - a) * 14f).dp, BlurredEdgeTreatment.Unbounded)

@Composable
private fun AodScreen(t: Trip, onLive: Boolean, onClosed: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val window = (ctx as? Activity)?.window
    val grow = remember { onLive && Aod.card.width > 0f }
    val p = remember { Animatable(0f) }      // the black screen
    val words = remember { Animatable(0f) }  // follows the screen, so the two never overlap
    val hint = remember { Animatable(0f) }
    val rings = remember { Animatable(1f) }
    val swap = remember { Animatable(1f) }
    val flash = remember { Animatable(0f) }
    var arrived by remember { mutableStateOf(false) }
    val now by rememberNow()

    LaunchedEffect(Aod.on) {
        if (Aod.on) {
            launch { p.animateTo(1f, tween(800, easing = FastOutSlowInEasing)) }
            delay(420)
            words.animateTo(1f, tween(700, easing = FastOutSlowInEasing))
        } else {
            words.animateTo(0f, tween(300))
            p.animateTo(0f, tween(600, easing = FastOutSlowInEasing))
            onClosed()
        }
    }
    LaunchedEffect(Unit) {
        delay(900)
        hint.animateTo(1f, tween(600))
        delay(5000)
        hint.animateTo(0f, tween(700))
    }
    // Landing: "Landed" appears with a soft green blink while the rings fade, and the screen closes 5 seconds later.
    val landed = t.arrMs <= now
    LaunchedEffect(landed) {
        if (landed) {
            swap.animateTo(0f, tween(350))
            arrived = true
            launch { rings.animateTo(0f, tween(1400)) }
            launch {
                flash.animateTo(1f, tween(500))
                flash.animateTo(0f, tween(700))
            }
            swap.animateTo(1f, tween(700))
            delay(5000)
            Aod.on = false
        }
    }
    DisposableEffect(Aod.on) {
        view.keepScreenOn = Aod.on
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
        val from = if (grow) Aod.card else Rect(w / 2 - 1f, h / 2 - 1f, w / 2 + 1f, h / 2 + 1f)
        val r = lerp(from, Rect(0f, 0f, w, h), p.value)
        Box(Modifier.fillMaxSize().background(Color(0xFF3E8E2A).copy(alpha = 0.22f * flash.value)))
        Box(
            Modifier.offset { IntOffset(r.left.roundToInt(), r.top.roundToInt()) }
                .size(with(d) { r.width.toDp() }, with(d) { r.height.toDp() })
                .clip(RoundedCornerShape((14f * (1f - p.value)).dp))
        ) {
            Radar(
                t, Aod.on, Ac.copy(alpha = 0.3f), 80L,
                Modifier.fillMaxSize().graphicsLayer { alpha = rings.value * (if (grow) 1f else p.value) }
            )
        }
        // Shifts a little every minute so the same pixels are not lit for hours.
        val minute = (now / 60000).toInt()
        val zoom = if (grow) 0.92f + 0.08f * words.value else 0.5f + 0.5f * words.value
        Column(
            Modifier.align(Alignment.Center).offset(((minute % 5) - 2).times(8).dp, ((minute / 5 % 5) - 2).times(14).dp)
                .graphicsLayer { scaleX = zoom; scaleY = zoom }
                .blurFade(words.value),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(if (t.dest == "Torn") "Torn City" else t.dest, color = Color(0xFF8F9789), fontSize = 20.sp)
            Text(
                if (arrived) "Landed" else dur(((t.arrMs - now) / 1000).coerceAtLeast(0)), color = Color(0xFFC9D0C2),
                fontSize = 64.sp, fontWeight = FontWeight.Light, style = NUM, modifier = Modifier.blurFade(swap.value)
            )
        }
        Text(
            "Double-tap to exit", color = Color(0xFF6F776A), fontSize = 13.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 48.dp).blurFade(hint.value)
        )
    }
}
