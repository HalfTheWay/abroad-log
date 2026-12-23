package app.abroadlog

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
   - Glass is owner-directed. Here it is a translucent panel with a hairline edge, no blur at all, so nothing is expensive to draw (R-10 satisfied).
   - Backdrop blobs are radial gradients whose hue encodes the player state (home green, flying teal/blue, abroad amber). Owner asked for moving color.
     Motion has a pause button and stops under the system "remove animations" setting.
   - System sans-serif (Roboto): zero load time, readable at small sizes.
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
            surface = Bg, onSurface = Tx, onSurfaceVariant = Mu, error = Er, outline = Mu, outlineVariant = Edge
        ),
        content = content
    )
}

@Composable
fun Root(vm: Vm) {
    val u by vm.ui.collectAsState()
    val ctx = LocalContext.current
    val reduce = remember {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }
    val sn = u.snap
    val mode = if (sn?.trip != null) "flying" else if (sn?.state == "Abroad") "abroad" else "home"
    Box(Modifier.fillMaxSize().background(Bg)) {
        Blobs(mode, u.motion && !reduce)
        Surface(Modifier.fillMaxSize(), color = Color.Transparent, contentColor = Tx) {
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (u.setup) Setup(vm, u) else Main(vm, u)
            }
        }
    }
}

@Composable
fun Blobs(mode: String, motion: Boolean) {
    val cs = when (mode) {
        "flying" -> listOf(0xFF1F6A52, 0xFF2A4A8A, 0xFF2F5A22)
        "abroad" -> listOf(0xFF8A5A14, 0xFF6A2F2F, 0xFF2F5A22)
        else -> listOf(0xFF2F5A22, 0xFF4A3A1C, 0xFF1D4A4A)
    }
    val c1 = animateColorAsState(Color(cs[0]), tween(2500), label = "c1").value
    val c2 = animateColorAsState(Color(cs[1]), tween(2500), label = "c2").value
    val c3 = animateColorAsState(Color(cs[2]), tween(2500), label = "c3").value
    if (motion) {
        val t = rememberInfiniteTransition(label = "bg")
        val a = t.animateFloat(0f, 1f, infiniteRepeatable(tween(32000, easing = LinearEasing), RepeatMode.Reverse), label = "a")
        val b = t.animateFloat(0f, 1f, infiniteRepeatable(tween(41000, easing = LinearEasing), RepeatMode.Reverse), label = "b")
        val d = t.animateFloat(0f, 1f, infiniteRepeatable(tween(47000, easing = LinearEasing), RepeatMode.Reverse), label = "d")
        Canvas(Modifier.fillMaxSize()) { paintBlobs(c1, c2, c3, a.value, b.value, d.value) }
    } else {
        Canvas(Modifier.fillMaxSize()) { paintBlobs(c1, c2, c3, 0.5f, 0.5f, 0.5f) }
    }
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
    Text(t, color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp).semantics { heading() })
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
fun Note(t: String, err: Boolean = false) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0x4D000000)).padding(12.dp)) {
        Text(t, color = if (err) Er else Mu)
    }
}

@Composable
fun Btn(t: String, primary: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val m = Modifier.heightIn(min = 48.dp)
    if (primary) Button(onClick, m, enabled = enabled, shape = RoundedCornerShape(6.dp)) { Text(t, fontWeight = FontWeight.Bold) }
    else OutlinedButton(onClick, m, enabled = enabled, shape = RoundedCornerShape(6.dp)) { Text(t) }
}

@Composable
fun CheckRow(t: String, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .toggleable(value = on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = on, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(10.dp))
        Text(t, Modifier.weight(1f))
    }
}

@Composable
fun Setup(vm: Vm, u: UI) {
    val ctx = LocalContext.current
    var title by remember { mutableStateOf("Abroad Log") }
    var sp by remember { mutableStateOf(true) }
    var sl by remember { mutableStateOf(true) }
    var k by remember { mutableStateOf("") }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
            Glass(gap = 12.dp) {
                Text("Connect your Torn API key", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Note("The key stays on this phone and is sent only to api.torn.com. Create a custom key first, then paste it below.")
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Key name") }, singleLine = true)
                Text("Selections to include", color = Mu)
                CheckRow("basic (required)", true, false) {}
                CheckRow("travel (required)", true, false) {}
                CheckRow("profile (life bar)", sp) { sp = it }
                CheckRow("log (abroad buy and sell history, needs Limited Access)", sl) { sl = it }
                Btn("Open Torn key page with these selections", true) {
                    val sel = buildList { add("basic"); add("travel"); if (sp) add("profile"); if (sl) add("log") }.joinToString(",")
                    val url = "https://www.torn.com/preferences.php#tab=api?&step=addNewKey&title=" +
                        Uri.encode(title.ifBlank { "Abroad Log" }) + "&user=" + sel
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
                OutlinedTextField(
                    k, { k = it }, Modifier.fillMaxWidth(), label = { Text("Paste your API key") },
                    singleLine = true, visualTransformation = PasswordVisualTransformation()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn(if (u.verifying) "Verifying..." else "Verify and save", true, !u.verifying) { vm.verify(k.trim(), sp, sl) }
                    if (u.key.isNotEmpty()) Btn("Cancel") { vm.cancelSetup() }
                }
                val m = u.setupMsg
                if (m != null) Note(m, u.setupErr)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Main(vm: Vm, u: UI) {
    val ctx = LocalContext.current
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.onNotif()
        if (!ok && Build.VERSION.SDK_INT >= 33) {
            ctx.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            )
        }
    }
    PullToRefreshBox(isRefreshing = u.pulling, onRefresh = { vm.kick() }, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            val wide = maxWidth >= 720.dp
            val sn = u.snap
            val er = u.error
            Column(
                Modifier.widthIn(max = 1100.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Header(vm, u)
                if (er != null) Glass {
                    Note(if (sn != null) "Refresh failed: $er Showing data from ${fmt(sn.at / 1000, u.tct)}." else er, true)
                }
                if (sn == null) {
                    if (er == null) Skeleton()
                } else {
                    FlightCard(sn, u.tct) { vm.kick() }
                    if (wide) {
                        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            Box(Modifier.weight(1f)) { PlayerCard(sn) }
                            Box(Modifier.weight(1f)) { LogCard(sn, u.tct) }
                        }
                    } else {
                        PlayerCard(sn)
                        LogCard(sn, u.tct)
                    }
                    AlertsCard(vm, u) {
                        if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.onNotif()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Header(vm: Vm, u: UI) {
    Column {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Abroad Log", fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f).semantics { heading() })
            val now by rememberNow()
            Text(clock(now, u.tct), color = Mu, style = NUM)
        }
        FlowRow(
            Modifier.padding(top = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Btn("Time: " + (if (u.tct) "TCT" else "Local")) { vm.toggleTct() }
            Btn("Motion: " + (if (u.motion) "On" else "Off")) { vm.toggleMotion() }
            Btn("Refresh") { vm.kick() }
            Btn("Change key") { vm.changeKey() }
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

@Composable
fun FlightCard(sn: Snap, tct: Boolean, onLanded: () -> Unit) {
    Glass {
        H2("Flight")
        val t = sn.trip
        if (t != null) {
            Text(if (t.dest == "Torn") "Returning to Torn" else "Flying to ${t.dest}", fontSize = 20.sp)
            Countdown(t.arrMs, onLanded)
            Spacer(Modifier.height(10.dp))
            KV("Lands", fmt(t.arr, tct))
            KV("Departed", fmt(t.dep, tct))
            KV("Plane", Torn.plane(t))
            KV("Round trip at this speed", dur(2 * (t.arr - t.dep)))
        } else {
            Text(sn.desc.ifBlank { "Status unknown" }, fontSize = 20.sp)
            Spacer(Modifier.height(10.dp))
            Note("No flight in progress." + (if (sn.state == "Abroad") " You are abroad, so the buy and sell log below is the one to watch." else ""))
        }
    }
}

@Composable
fun PlayerCard(sn: Snap) {
    Glass {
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
fun LogCard(sn: Snap, tct: Boolean) {
    val lg = sn.log
    Glass(gap = 8.dp) {
        H2("Abroad buy and sell log")
        when {
            sn.logDenied -> Note("Your key cannot read the log. Create a Limited Access key.", true)
            lg == null -> Note("Log is off. Change your key and include the log selection to see purchases and sales.")
            lg.isEmpty() -> Note("No abroad purchases or sales in the latest 100 log entries.")
            else -> lg.forEach { LogItem(it, tct, sn.names, sn.areas) }
        }
    }
}

@Composable
fun LogItem(r: LogRow, tct: Boolean, names: Map<Int, String>, areas: Map<Int, String>) {
    val col = if (Regex("sell", RegexOption.IGNORE_CASE).containsMatchIn(r.title)) Wa
    else if (Regex("buy", RegexOption.IGNORE_CASE).containsMatchIn(r.title)) Ac else Tx
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0x47000000)).padding(10.dp)) {
        Row {
            Text(r.title, color = col, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            Text(fmt(r.ts, tct))
        }
        r.items.forEach { x ->
            val what = if (x.id > 0) (names[x.id] ?: "Item #${x.id}") else "Item"
            val q = if (x.qty > 0) " x${x.qty}" else ""
            val price = if (x.each > 0) " @ " + money(x.each) else ""
            Text("$what$q$price", fontWeight = FontWeight.Medium)
        }
        val where = if (r.area > 0) (areas[r.area] ?: "Area ${r.area}") else r.place
        val tail = (if (r.total > 0) "Total " + money(r.total) else "") + (if (where.isNotEmpty()) "  ·  $where" else "")
        if (tail.isNotBlank()) Text(tail.trim(), color = Mu, fontSize = 13.sp)
        if (r.extra.isNotEmpty()) Text(r.extra, color = Mu, fontSize = 13.sp)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertsCard(vm: Vm, u: UI, askPermission: () -> Unit) {
    Glass(gap = 4.dp) {
        H2("Arrival alerts")
        Text("Notify me before landing", color = Mu)
        FlowRow {
            Alerts.IV.forEach { m ->
                Box(Modifier.width(150.dp)) {
                    CheckRow(if (m > 0) "$m min" else "On landing", m in u.mins) { vm.setMin(m, it) }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Allow notifications") { askPermission() }
            Btn("Send test in 5 s") { vm.test() }
        }
        val s = if (u.sched > 0) "${u.sched} alert" + (if (u.sched > 1) "s" else "") + " scheduled for this flight." else "No alerts scheduled."
        Note("Notifications: " + (if (u.notif) "allowed" else "not allowed yet") + ". " + s)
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
