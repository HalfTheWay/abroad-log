package app.abroadlog

import android.app.Activity
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val NAV = listOf(
    "Live" to R.drawable.ic_nav_live, "History" to R.drawable.ic_nav_history,
    "Summary" to R.drawable.ic_nav_summary, "Settings" to R.drawable.ic_nav_settings
)

/** Matte black menu. The green marker slides to the chosen item, so the move shows where you went. */
@Composable
fun BottomBar(tab: Int, reduce: Boolean, handle: Dp, modifier: Modifier, onTab: (Int) -> Unit) {
    val shape = RoundedCornerShape(topStart = BarCurve, topEnd = BarCurve)
    Column(
        modifier.fillMaxWidth().clip(shape).background(Matte).padding(bottom = handle),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        BoxWithConstraints(Modifier.widthIn(max = 840.dp).fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars)) {
            val w = maxWidth / NAV.size
            val x by animateDpAsState(
                w * tab, if (reduce) snap() else spring(dampingRatio = 0.8f, stiffness = 400f), label = "nav"
            )
            Box(Modifier.offset(x = x).width(w).height(64.dp), contentAlignment = Alignment.TopCenter) {
                Box(Modifier.padding(top = 8.dp).size(60.dp, 30.dp).clip(RoundedCornerShape(10.dp)).background(Ac.copy(alpha = 0.18f)))
            }
            Row(Modifier.fillMaxWidth()) {
                NAV.forEachIndexed { i, item ->
                    val on = tab == i
                    val col = if (on) Ac else Mu
                    val s by animateFloatAsState(if (on) 1.12f else 1f, label = "icon")
                    Column(
                        Modifier.weight(1f).height(64.dp)
                            // No ripple: the sliding marker is the feedback.
                            .selectable(
                                selected = on, interactionSource = remember { MutableInteractionSource() },
                                indication = null, role = Role.Tab, onClick = { onTab(i) }
                            )
                            .padding(top = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(Modifier.height(30.dp), contentAlignment = Alignment.Center) {
                            Icon(
                                painterResource(item.second), null,
                                Modifier.size(20.dp).graphicsLayer { scaleX = s; scaleY = s }, tint = col
                            )
                        }
                        Text(item.first, color = col, fontSize = 12.sp)
                    }
                }
            }
        }
    }
}

/** Rises from the menu bar after each update, then leaves. */
@Composable
fun UpdatedPill(at: Long, tct: Boolean, reduce: Boolean, modifier: Modifier = Modifier) {
    var vis by remember { mutableStateOf(false) }
    LaunchedEffect(at) {
        if (at > 0 && System.currentTimeMillis() - at < 15_000) { vis = true; delay(3000) }
        vis = false
    }
    AnimatedVisibility(
        visible = vis, modifier = modifier,
        enter = if (reduce) EnterTransition.None else slideInVertically(tween(380)) { it } + fadeIn(tween(380)),
        exit = if (reduce) ExitTransition.None else slideOutVertically(tween(300)) { it } + fadeOut(tween(300))
    ) {
        val s = RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp)
        Text(
            "Updated " + clock(at, tct), color = Mu, fontSize = 12.sp, style = NUM.copy(fontSize = 12.sp),
            modifier = Modifier.clip(s).background(Color(0xFF0B0B0B)).border(1.dp, Edge, s)
                .padding(horizontal = 16.dp, vertical = 8.dp)
        )
    }
}

/** A soft shadow under the top bar, shown only once something has scrolled beneath it. */
@Composable
fun Modifier.topShade(s: ScrollableState): Modifier {
    val a by animateFloatAsState(if (s.canScrollBackward) 1f else 0f, tween(200), label = "shade")
    return this.drawWithContent {
        drawContent()
        val h = 28.dp.toPx()
        if (a > 0f) drawRect(
            Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f * a), Color.Transparent), endY = h),
            size = Size(size.width, h)
        )
    }
}

val BarCurve = 22.dp
private val Matte = Color(0xFF0B0B0B)

/** In a floating window the system draws its handle over the bottom edge. This is the room to leave for it. */
@Composable
fun windowHandle(): Dp {
    val activity = LocalContext.current as? Activity
    val config = LocalConfiguration.current
    return remember(config) { if (activity?.isInMultiWindowMode == true) 18.dp else 0.dp }
}

/** A choice list waiting to be shown. [y] is where the tapped box sits on screen. */
class PickRequest(val options: List<String>, val selected: Int, val y: Float, val onPick: (Int) -> Unit)

object PickMenu { var now by mutableStateOf<PickRequest?>(null) }

/** A box that shows the current choice in the middle and opens the list. */
@Composable
fun PickBox(label: String, options: List<String>, selected: Int, onPick: (Int) -> Unit) {
    var y by remember { mutableStateOf(-1f) }
    OutlinedButton(
        onClick = { PickMenu.now = PickRequest(options, selected, y, onPick) },
        shape = RoundedCornerShape(6.dp),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).onGloballyPositioned { y = it.boundsInRoot().center.y }
    ) { Text(label, Modifier.fillMaxWidth(), textAlign = TextAlign.Center, fontSize = 16.sp) }
}

/** Same motion as the key box: the black box grows out of the tapped spot, then the choices slide out of it. */
@Composable
fun PickOverlay(req: PickRequest, reduce: Boolean) {
    val box = remember(req) { Animatable(0f) }
    val rest = remember(req) { Animatable(0f) }
    var midY by remember { mutableStateOf(0f) }
    LaunchedEffect(req) {
        if (reduce) {
            box.snapTo(1f); rest.snapTo(1f)
        } else {
            launch { box.animateTo(1f, tween(450, easing = FastOutSlowInEasing)) }
            delay(330)
            rest.animateTo(1f, tween(360, easing = FastOutSlowInEasing))
        }
    }
    BackHandler { PickMenu.now = null }
    Box(
        Modifier.fillMaxSize().background(Color(0xB8000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { PickMenu.now = null }
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 32.dp, vertical = 24.dp)
        ) {
            Box(Modifier.fillMaxWidth().onGloballyPositioned { midY = it.boundsInRoot().center.y }) {
                Box(
                    Modifier.fillMaxWidth().graphicsLayer {
                        translationY = if (req.y >= 0f && midY > 0f) (req.y - midY) * (1f - box.value) else 0f
                        val s = 0.94f + 0.06f * box.value
                        scaleX = s
                    }
                ) {
                    val shape = RoundedCornerShape(16.dp)
                    Box(
                        Modifier.matchParentSize().graphicsLayer {
                            val start = if (size.height > 0f) (52.dp.toPx() / size.height).coerceAtMost(1f) else 1f
                            scaleY = start + (1f - start) * box.value
                        }.clip(shape).background(Matte).border(1.dp, Edge, shape)
                    )
                    Text(
                        req.options.getOrElse(req.selected) { "" }, color = Ac, fontSize = 16.sp,
                        modifier = Modifier.align(Alignment.Center).graphicsLayer { alpha = 1f - box.value }
                    )
                    Column(Modifier.fillMaxWidth().padding(8.dp)) {
                        val mid = (req.options.size - 1) / 2f
                        req.options.forEachIndexed { i, l ->
                            val on = i == req.selected
                            Box(
                                Modifier.fillMaxWidth().height(48.dp)
                                    .graphicsLayer {
                                        translationY = (mid - i) * 24.dp.toPx() * (1f - rest.value)
                                        alpha = rest.value
                                        scaleX = 0.86f + 0.14f * rest.value
                                    }
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (on) Ac.copy(alpha = 0.18f) else Color.Transparent)
                                    .selectable(
                                        selected = on, interactionSource = remember { MutableInteractionSource() },
                                        indication = null, role = Role.RadioButton,
                                        onClick = { PickMenu.now = null; req.onPick(i) }
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    l, color = if (on) Ac else Tx, fontSize = 16.sp,
                                    fontWeight = if (on) FontWeight.Bold else FontWeight.Normal
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Where the "Change key" button sits, so the key box can grow out of it. -1 = no origin. */
object KeyOrigin { var y = -1f }

/** Only what is needed: make a key, paste it, verify or cancel. */
@Composable
fun KeyOverlay(vm: Vm, u: UI, reduce: Boolean) {
    val ctx = LocalContext.current
    var k by remember { mutableStateOf("") }
    val keyed = remember { u.key.isNotEmpty() }
    val from = remember { if (keyed) KeyOrigin.y else -1f }
    val box = remember { Animatable(0f) }
    val rest = remember { Animatable(0f) }
    var fieldY by remember { mutableStateOf(0f) }
    LaunchedEffect(Unit) {
        if (reduce) {
            box.snapTo(1f); rest.snapTo(1f)
        } else {
            launch { box.animateTo(1f, tween(450, easing = FastOutSlowInEasing)) }
            delay(330)
            rest.animateTo(1f, tween(360, easing = FastOutSlowInEasing))
        }
    }
    BackHandler(enabled = keyed) { vm.cancelSetup() }
    Box(
        Modifier.fillMaxSize().background(if (keyed) Color(0xB8000000) else Color.Transparent)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { }
            .safeDrawingPadding(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            Modifier.widthIn(max = 440.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Btn(
                "Open the Torn key page", true,
                // Both button groups start behind the key box and slide out of it.
                modifier = Modifier.fillMaxWidth().graphicsLayer {
                    translationY = (1f - rest.value) * 62.dp.toPx(); alpha = rest.value
                    scaleX = 0.86f + 0.14f * rest.value
                }
            ) {
                val url = "https://www.torn.com/preferences.php#tab=api?&step=addNewKey&title=" +
                    Uri.encode("Abroad Log") + "&user=basic,travel,profile,log&torn=items"
                ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            }
            Box(Modifier.fillMaxWidth().zIndex(1f).onGloballyPositioned { fieldY = it.boundsInRoot().center.y }) {
                Box(
                    Modifier.fillMaxWidth().graphicsLayer {
                        translationY = if (from >= 0f && fieldY > 0f) (from - fieldY) * (1f - box.value) else 0f
                        val s = 0.94f + 0.06f * box.value
                        scaleX = s; scaleY = s
                    }
                ) {
                    OutlinedTextField(
                        k, { k = it }, Modifier.fillMaxWidth().graphicsLayer { alpha = box.value },
                        label = { Text("Your API key") }, singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        colors = OutlinedTextFieldDefaults.colors(focusedContainerColor = Bg, unfocusedContainerColor = Bg)
                    )
                    if (from >= 0f && box.value < 1f) {
                        val s = RoundedCornerShape(6.dp)
                        Box(
                            Modifier.matchParentSize().padding(top = 8.dp).graphicsLayer { alpha = 1f - box.value }
                                .clip(s).background(Bg).border(1.dp, Mu, s),
                            contentAlignment = Alignment.Center
                        ) { Text("Change key", color = Ac) }
                    }
                }
            }
            Column(
                Modifier.graphicsLayer {
                    translationY = -(1f - rest.value) * 62.dp.toPx(); alpha = rest.value
                    scaleX = 0.86f + 0.14f * rest.value
                },
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(if (u.verifying) "Checking..." else "Verify and save", true, !u.verifying, Modifier.weight(1f)) { vm.verify(k.trim()) }
                    if (keyed) Btn("Cancel", modifier = Modifier.weight(1f)) { vm.cancelSetup() }
                }
                val m = u.setupMsg
                if (m != null) Note(m, u.setupErr)
            }
        }
    }
}
