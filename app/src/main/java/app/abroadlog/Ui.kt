package app.abroadlog

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/* Design Read: personal game companion for one Torn player, glass panels over a dark Torn-like field, ENERGY 1 / RHYTHM 2 / MOTION 2.
   Reasons (R-31):
   - Single fixed dark theme by owner request, no light/dark toggle.
   - Glass is owner-directed: a translucent panel with a hairline edge and no blur, so nothing is expensive to draw (R-10 satisfied).
     The only blur is the background while a long task runs, because the owner asked for it and it lasts seconds.
   - Backdrop blobs are radial gradients whose hue encodes the player state (home green, flying teal/blue, abroad amber).
     Motion can be switched off and stops under the system "remove animations" setting.
   - System sans-serif (Roboto): zero load time, readable at small sizes.
   - One centered column (max 840dp) holds the header, tabs and content, so every edge lines up on the tablet.
   - Choices are made in one place: a single filter sheet with an Apply button, no stacked menus and no live re-filtering while typing.
   - Every button answers with a short message, so nothing looks dead.
   - Focal point: the flight countdown. One accent: green. */
val Bg = Color(0xFF161A14)
val Tx = Color(0xFFEEF1EA)
val Mu = Color(0xFFB4BCAE)
val Ac = Color(0xFF8CCF3C)
val Wa = Color(0xFFF0A53A)
val Er = Color(0xFFFF7B6B)
val GlassC = Color(0x9E22281F)
val Edge = Color(0x1FFFFFFF)
val NUM = TextStyle(fontFeatureSettings = "tnum")

@Composable
fun AbroadTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ac, onPrimary = Color(0xFF10200A), background = Bg, onBackground = Tx,
            surface = Bg, onSurface = Tx, onSurfaceVariant = Mu,
            secondaryContainer = Color(0xFF34501F), onSecondaryContainer = Color(0xFFE4F6CF), error = Er, outline = Mu, outlineVariant = Edge
        ),
        content = content
    )
}

/** Remembers the last text shown, so a message can finish its fade-out after the state has already cleared. */
private class Keep(
    var msg: String = "", var busy: String = "", var detail: String? = null, var hide: Boolean = false,
    var pick: PickRequest? = null
)

@Composable
fun Root(vm: Vm) {
    Box(Modifier.fillMaxSize()) {
        AppScreens(vm)
        AodHost(vm)
        if (Splash.show) SplashScreen { Splash.show = false }
    }
}

/** "In a Japanese hospital ..." is abroad. "In hospital ..." without a nationality is Torn City. */
private val ABROAD_HOSPITAL = Regex("^\\s*in\\s+an?\\s+(?!torn\\b)(?!city\\b)[a-z][a-z .'-]*?\\s+hospital\\b", RegexOption.IGNORE_CASE)

@Composable
private fun AppScreens(vm: Vm) {
    val u by vm.ui.collectAsState()
    val ctx = LocalContext.current
    val reduce = remember {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val sn = u.snap
    val mode = when {
        sn?.trip != null -> "flying"
        sn?.state == "Hospital" && ABROAD_HOSPITAL.containsMatchIn(sn.desc) -> "hospital"
        sn?.state == "Abroad" -> "landed"
        else -> "torn"
    }
    // The busy card only appears if the task lasts more than a moment, so quick actions do not flash it.
    val working = u.busy != null && !u.hidden
    var show by remember { mutableStateOf(false) }
    LaunchedEffect(working) {
        if (!working) show = false else { delay(250); show = true }
    }
    val keyed = u.key.isNotEmpty()
    val pick = PickMenu.now
    val dim = show || (u.setup && keyed) || pick != null
    val blurR by animateDpAsState(if (dim) 16.dp else 0.dp, tween(250), label = "blur")
    val keep = remember { Keep() }
    val m = u.msg
    if (m != null) keep.msg = m
    val b = u.busy
    if (b != null) { keep.busy = b; keep.detail = u.busyDetail; keep.hide = u.hideable }
    // Motion follows the system "remove animations" setting.
    val enterUp: EnterTransition =
        if (reduce) EnterTransition.None else slideInVertically(animationSpec = tween(250), initialOffsetY = { it / 3 }) + fadeIn(tween(250))
    val exitDown: ExitTransition =
        if (reduce) ExitTransition.None else slideOutVertically(animationSpec = tween(200), targetOffsetY = { it / 3 }) + fadeOut(tween(200))
    // Text outside a Surface would default to black, so the text color is set once for the whole window.
    CompositionLocalProvider(LocalContentColor provides Tx) {
    Box(Modifier.fillMaxSize().background(Bg)) {
        Blobs(mode, u.motion && !reduce)
        Box(Modifier.fillMaxSize().then(if (blurR > 0.dp) Modifier.blur(blurR) else Modifier)) {
            Box(
                Modifier.fillMaxSize()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
                contentAlignment = Alignment.TopCenter
            ) {
                if (keyed) Main(vm, u, reduce)
                AnimatedVisibility(visible = u.showFilter && !u.setup, enter = enterUp, exit = exitDown) {
                    Box(Modifier.widthIn(max = 840.dp).fillMaxSize().navigationBarsPadding().padding(bottom = windowHandle())) { FilterPanel(vm, u) }
                }
            }
        }
        AnimatedVisibility(
            visible = u.setup,
            enter = if (reduce) EnterTransition.None else fadeIn(tween(250)),
            exit = if (reduce) ExitTransition.None else fadeOut(tween(250))
        ) {
            KeyOverlay(vm, u, reduce)
        }
        ErrorBanner(u.alert, reduce, Modifier.align(Alignment.TopCenter), onRetry = { vm.retry() }) { vm.closeAlert() }
        if (pick != null) keep.pick = pick
        AnimatedVisibility(
            visible = pick != null,
            enter = if (reduce) EnterTransition.None else fadeIn(tween(250)),
            exit = if (reduce) ExitTransition.None else fadeOut(tween(250))
        ) {
            keep.pick?.let { PickOverlay(it, reduce) }
        }
        AnimatedVisibility(
            visible = show && u.busy != null,
            enter = if (reduce) EnterTransition.None else fadeIn(tween(200)),
            exit = if (reduce) ExitTransition.None else fadeOut(tween(200))
        ) {
            BusyOverlay(keep.busy, keep.detail, if (keep.hide) ({ vm.hideBusy() }) else null)
        }
        Box(Modifier.fillMaxSize().safeDrawingPadding().padding(bottom = if (u.setup) 24.dp else 120.dp), contentAlignment = Alignment.BottomCenter) {
            AnimatedVisibility(visible = m != null, enter = enterUp, exit = exitDown) {
                Text(
                    keep.msg, color = Tx,
                    modifier = Modifier.clip(RoundedCornerShape(24.dp)).background(Color(0xFF222B1F))
                        .border(1.dp, Edge, RoundedCornerShape(24.dp)).padding(horizontal = 18.dp, vertical = 12.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
    }
}

/** Shown over a blurred screen while something takes time. Long tasks can be sent to the background. */
@Composable
fun BusyOverlay(msg: String, detail: String?, onHide: (() -> Unit)?) {
    Box(
        Modifier.fillMaxSize().background(Color(0x66000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
        contentAlignment = Alignment.Center
    ) {
        Glass(Modifier.widthIn(max = 360.dp).padding(24.dp), gap = 14.dp) {
            Text(msg, fontWeight = FontWeight.Bold, fontSize = 18.sp, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Ac, trackColor = Color(0x33FFFFFF))
            if (detail != null) Text(detail, color = Mu, fontSize = 13.sp)
            if (onHide != null) Btn("Continue in background", modifier = Modifier.fillMaxWidth()) { onHide() }
        }
    }
}

@Composable
fun Blobs(mode: String, motion: Boolean) {
    val cs = when (mode) {
        "flying" -> listOf(0xFF1F4E8A, 0xFF2A3F9A, 0xFF17607A)
        "hospital" -> listOf(0xFF8A1F1F, 0xFF6A2222, 0xFF5A1A2E)
        "landed" -> listOf(0xFF2F6A22, 0xFF1F5A3A, 0xFF4A5A1A)
        else -> listOf(0xFF474C52, 0xFF34383D, 0xFF535960)
    }
    val c1 = animateColorAsState(Color(cs[0]), tween(2500), label = "c1").value
    val c2 = animateColorAsState(Color(cs[1]), tween(2500), label = "c2").value
    val c3 = animateColorAsState(Color(cs[2]), tween(2500), label = "c3").value
    // The drift is very slow, so 20 redraws a second look the same as 120 and leave room for scrolling.
    // The frame clock stops while the app is not on screen.
    val secs = produceState(0f, motion) {
        val start = System.currentTimeMillis()
        while (motion) {
            if (Aod.on) { delay(500); continue }
            withInfiniteAnimationFrameMillis { value = (System.currentTimeMillis() - start) / 1000f }
            delay(50)
        }
    }
    // graphicsLayer keeps the background redraw from repainting the whole screen.
    Canvas(Modifier.fillMaxSize().graphicsLayer()) {
        val s = secs.value
        if (motion) paintBlobs(c1, c2, c3, wave(s, 32f), wave(s, 41f), wave(s, 47f))
        else paintBlobs(c1, c2, c3, 0.5f, 0.5f, 0.5f)
    }
}

/** Goes 0 to 1 and back, one way every [period] seconds. */
private fun wave(t: Float, period: Float): Float {
    val x = (t / period) % 2f
    return if (x <= 1f) x else 2f - x
}

private fun DrawScope.paintBlobs(c1: Color, c2: Color, c3: Color, a: Float, b: Float, d: Float) {
    blob(c1, size.width * (0.05f + 0.7f * a), size.height * (0.05f + 0.35f * a))
    blob(c2, size.width * (0.95f - 0.7f * b), size.height * (0.25f + 0.3f * b))
    blob(c3, size.width * (0.2f + 0.5f * d), size.height * (0.95f - 0.35f * d))
}

private fun DrawScope.blob(c: Color, x: Float, y: Float) {
    val r = size.maxDimension * 0.55f
    val o = Offset(x, y)
    drawCircle(Brush.radialGradient(listOf(c.copy(alpha = 0.6f), Color.Transparent), center = o, radius = r), radius = r, center = o)
}

@Composable
fun rememberNow(): State<Long> = produceState(System.currentTimeMillis()) {
    while (true) {
        value = System.currentTimeMillis()
        delay(1000)
    }
}

@Composable
fun Glass(modifier: Modifier = Modifier, gap: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    val s = RoundedCornerShape(10.dp)
    Column(
        modifier.fillMaxWidth().clip(s).background(GlassC).border(1.dp, Edge, s).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
        content = content
    )
}

@Composable
fun H2(t: String) {
    Text(t, color = Tx, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 4.dp).semantics { heading() })
}

@Composable
fun KV(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(k, color = Mu)
        Spacer(Modifier.width(14.dp))
        Text(v, Modifier.weight(1f), textAlign = TextAlign.End)
    }
}

@Composable
fun Note(t: String, err: Boolean = false, center: Boolean = false) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0x4D000000)).padding(12.dp)) {
        Text(
            t, color = if (err) Er else Mu,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
            modifier = if (center) Modifier.fillMaxWidth() else Modifier
        )
    }
}

@Composable
fun Btn(
    t: String, primary: Boolean = false, enabled: Boolean = true, modifier: Modifier = Modifier,
    danger: Boolean = false, onClick: () -> Unit
) {
    val m = modifier.heightIn(min = 48.dp)
    val shape = RoundedCornerShape(6.dp)
    if (primary) {
        Button(onClick, m, enabled = enabled, shape = shape) { Text(t, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center) }
    } else {
        OutlinedButton(
            onClick, m, enabled = enabled, shape = shape,
            colors = if (danger) ButtonDefaults.outlinedButtonColors(contentColor = Er) else ButtonDefaults.outlinedButtonColors()
        ) { Text(t, textAlign = TextAlign.Center) }
    }
}

/** A switch with a plain-language explanation, used for every on/off setting. */
@Composable
fun ToggleRow(title: String, desc: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .toggleable(value = on, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(desc, color = Mu, fontSize = 12.sp)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Main(vm: Vm, u: UI, reduce: Boolean) {
    val handle = windowHandle()
    val barHeight = 64.dp + handle + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.align(Alignment.TopCenter).widthIn(max = 840.dp).fillMaxSize().padding(bottom = barHeight - BarCurve)) {
            Header(vm, u)
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                Box(Modifier.fillMaxSize()) {
                    AnimatedContent(
                        targetState = u.tab,
                        transitionSpec = {
                            val dir = if (targetState > initialState) 1 else -1
                            if (reduce) EnterTransition.None togetherWith ExitTransition.None
                            else (slideInHorizontally(tween(280)) { dir * it / 5 } + fadeIn(tween(280))) togetherWith
                                (slideOutHorizontally(tween(200)) { -dir * it / 5 } + fadeOut(tween(150)))
                        },
                        label = "tab"
                    ) { tab ->
                        when (tab) {
                            0 -> LiveTab(vm, u)
                            1 -> HistoryTab(vm, u)
                            2 -> SummaryTab(vm, u)
                            else -> SettingsTab(vm, u)
                        }
                    }
                }
                UpdatedPill(u.snap?.at ?: 0L, u.tct, reduce, Modifier.align(Alignment.BottomCenter).padding(bottom = BarCurve))
            }
        }
        BottomBar(u.tab, reduce, handle, Modifier.align(Alignment.BottomCenter)) { vm.setTab(it) }
    }
}

@Composable
fun ClockText(tct: Boolean) {
    val now by rememberNow()
    Text(clock(now, tct), color = Mu, style = NUM, fontSize = 13.sp)
}

@Composable
fun Header(vm: Vm, u: UI) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Abroad Log", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
        ClockText(u.tct)
        val now by rememberNow()
        val t = u.snap?.trip
        if (t != null && t.arrMs > now) {
            Spacer(Modifier.width(12.dp))
            MoonButton { Aod.on = true }
        }
    }
}

@Composable
fun LiveTab(vm: Vm, u: UI) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 640.dp
        val sn = u.snap
        val er = u.error
        val scroll = rememberScrollState()
        Column(
            Modifier.fillMaxWidth().topShade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + BarCurve),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (sn == null) {
                if (er == null) Skeleton()
            } else {
                StatusCard(sn, u.tct, u.motion) { vm.kick() }
                if (wide) {
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        PlayerCard(sn, Modifier.weight(1f).fillMaxHeight())
                        LatestCard(vm, u, Modifier.weight(1f).fillMaxHeight())
                    }
                } else {
                    PlayerCard(sn)
                    LatestCard(vm, u)
                }
            }
        }
    }
}

@Composable
fun Countdown(arrMs: Long, onLanded: () -> Unit) {
    val now by rememberNow()
    Text(dur((arrMs - now) / 1000), fontSize = 52.sp, fontWeight = FontWeight.Bold, style = NUM)
    LaunchedEffect(arrMs) {
        val w = arrMs - System.currentTimeMillis()
        if (w > 0) delay(w + 1500)
        onLanded()
    }
}

/** Plain-language answer to "where am I and what do I do now". */
fun plain(sn: Snap): Pair<String, String> = when (sn.state) {
    "Abroad" -> sn.desc.ifBlank { "Abroad" } to "You are abroad. Your purchases show up in History after a short delay."
    "Okay" -> "In Torn City" to "You are not traveling. Flight alerts are set up automatically when you take off."
    else -> sn.state.ifBlank { "Unknown" } to sn.desc
}

@Composable
fun StatusCard(sn: Snap, tct: Boolean, motion: Boolean, onLanded: () -> Unit) {
    val trip = sn.trip
    Box(Modifier.fillMaxWidth().onGloballyPositioned { if (trip != null) Aod.card = it.boundsInRoot() }) {
        FlightText(sn, tct, onLanded)
        if (trip != null) Radar(trip, motion, Ac.copy(alpha = 0.4f), 33L, Modifier.matchParentSize().clip(RoundedCornerShape(12.dp)), behindAod = true)
    }
}

@Composable
private fun FlightText(sn: Snap, tct: Boolean, onLanded: () -> Unit) {
    Glass {
        val t = sn.trip
        if (t != null) {
            Text(if (t.dest == "Torn") "Flying back to Torn" else "Flying to ${t.dest}", fontSize = 20.sp)
            Countdown(t.arrMs, onLanded)
            Text("until landing", color = Mu)
            Spacer(Modifier.height(10.dp))
            KV("Lands at", fmt(t.arr, tct))
            KV("Plane", Torn.plane(t))
        } else {
            val (head, hint) = plain(sn)
            Text(head, fontSize = 20.sp)
            Spacer(Modifier.height(10.dp))
            if (hint.isNotBlank()) Note(hint)
        }
    }
}

@Composable
fun PlayerCard(sn: Snap, modifier: Modifier = Modifier) {
    Glass(modifier) {
        H2("Player")
        KV("Name", "${sn.name} [${sn.id}]")
        KV("Level", sn.level.toString())
        KV("Status", sn.state.ifBlank { "-" })
        val life = sn.life
        if (life != null) {
            KV("Life", "${life.first} / ${life.second}")
            val f = if (life.second > 0) (life.first.toFloat() / life.second).coerceIn(0f, 1f) else 0f
            Box(
                Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Color(0x66000000))
                    .semantics { contentDescription = "Life ${(f * 100).toInt()} percent" }
            ) {
                Box(Modifier.fillMaxWidth(f).fillMaxHeight().background(Ac))
            }
        }
    }
}

@Composable
fun LatestCard(vm: Vm, u: UI, modifier: Modifier = Modifier) {
    Glass(modifier, gap = 8.dp) {
        H2("Latest abroad activity")
        when {
            !u.logOn -> Note("The log is off. Change the key to one with the log permission to see purchases and sales.")
            u.logDenied -> Note("This key cannot read the log. Use a key with the log permission.", true)
            u.rows.isEmpty() -> Note(if (u.histBusy) "Reading your history from Torn..." else "Nothing yet. Buy or sell something abroad and it appears here.")
            else -> {
                u.rows.take(3).forEach { LogItem(it, u.tct, u.items, u.areas) }
                Btn("See all history", modifier = Modifier.fillMaxWidth()) { vm.setTab(1) }
            }
        }
    }
}

@Composable
fun LogItem(r: LogRow, tct: Boolean, items: Map<Int, ItemInfo>, areas: Map<Int, String>, showPlace: Boolean = true) {
    val col = if (r.kind == 's') Wa else Ac
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0x47000000)).padding(10.dp)) {
        Row {
            Text(if (r.kind == 's') "Sold abroad" else "Bought abroad", color = col, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(fmt(r.ts, tct))
        }
        r.items.forEach { x ->
            val what = if (x.id > 0) (items[x.id]?.name ?: "Item #${x.id}") else "Item"
            val q = if (x.qty > 0) " x${x.qty}" else ""
            val price = if (x.each > 0) " @ " + money(x.each) else ""
            Text("$what$q$price", fontWeight = FontWeight.Medium)
        }
        val where = if (!showPlace) "" else if (r.area > 0) (areas[r.area] ?: "Area ${r.area}") else r.place
        if (where.isNotEmpty() || r.total > 0) Row {
            Text(where, color = Mu, fontSize = 13.sp, modifier = Modifier.weight(1f))
            if (r.total > 0) Text((if (r.kind == 's') "+" else "") + money(r.total), style = NUM, fontWeight = FontWeight.Bold)
        }
        if (r.extra.isNotEmpty()) Text(r.extra, color = Mu, fontSize = 13.sp)
    }
}

@Composable
fun Skeleton() {
    val a = rememberInfiniteTransition(label = "sk").animateFloat(0.35f, 0.7f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "a")
    Glass(gap = 10.dp) {
        listOf(1f, 0.6f, 0.8f).forEach { w ->
            Box(
                Modifier.fillMaxWidth(w).height(16.dp).clip(RoundedCornerShape(4.dp))
                    .background(Color.White.copy(alpha = 0.14f)).graphicsLayer { alpha = a.value }
            )
        }
    }
}

/** Looks like a push notification at the top of the screen. The cross or a working refresh removes it. */
@Composable
fun ErrorBanner(text: String?, reduce: Boolean, modifier: Modifier, onRetry: () -> Unit, onClose: () -> Unit) {
    var last by remember { mutableStateOf("") }
    if (text != null) last = text
    AnimatedVisibility(
        visible = text != null, modifier = modifier,
        enter = if (reduce) EnterTransition.None else slideInVertically(tween(320)) { -it } + fadeIn(tween(320)),
        exit = if (reduce) ExitTransition.None else slideOutVertically(tween(240)) { -it } + fadeOut(tween(240))
    ) {
        val shape = RoundedCornerShape(16.dp)
        Row(
            Modifier.statusBarsPadding().padding(10.dp).widthIn(max = 600.dp).fillMaxWidth()
                .clip(shape).background(Color(0xFF0B0B0B)).border(1.dp, Er.copy(alpha = 0.6f), shape)
                .padding(start = 14.dp, top = 6.dp, bottom = 12.dp, end = 4.dp)
        ) {
            Column(Modifier.weight(1f).padding(top = 6.dp)) {
                Text("Refresh failed", color = Er, fontWeight = FontWeight.Bold)
                Text(last, color = Tx, fontSize = 13.sp)
                Box(
                    Modifier.heightIn(min = 44.dp).clickable(onClick = onRetry),
                    contentAlignment = Alignment.CenterStart
                ) { Text("Try again", color = Ac, fontWeight = FontWeight.Bold) }
            }
            Box(
                Modifier.size(44.dp).clickable(onClickLabel = "Close", onClick = onClose),
                contentAlignment = Alignment.Center
            ) { Text("✕", color = Mu, fontSize = 18.sp) }
        }
    }
}
