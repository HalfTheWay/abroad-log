package app.abroadlog

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.ZoneOffset
import kotlin.math.abs

sealed class Block(val key: String) {
    class Day(val k: String, val label: String, val lines: List<Pair<String, String>>) : Block("d$k")
    class Flight(val v: Visit, val rows: List<LogRow>) : Block("f${rows.first().id}")
    class One(val r: LogRow) : Block("r${r.id}")
}

/** Day headers, with two or more purchases from the same flight folded into one expandable block. */
fun blocks(rows: List<LogRow>, visits: List<Visit>, tct: Boolean): List<Block> {
    val out = ArrayList<Block>()
    val byDay = rows.groupBy { dayKey(it.ts, tct) }
    var lastDay = ""
    var i = 0
    while (i < rows.size) {
        val r = rows[i]
        val day = dayKey(r.ts, tct)
        if (day != lastDay) {
            val s = summarize(byDay[day] ?: emptyList())
            val parts = ArrayList<Pair<String, String>>()
            if (s.bTx > 0) parts.add("Bought ${s.bq}" to money(s.spent))
            if (s.sTx > 0) parts.add("Sold ${s.sq}" to "+" + money(s.sold))
            out.add(Block.Day(day, dayLabel(r.ts, tct), parts))
            lastDay = day
        }
        val v = tripAt(visits, r.ts)
        var j = i + 1
        if (v != null) {
            while (j < rows.size && dayKey(rows[j].ts, tct) == day && tripAt(visits, rows[j].ts) === v) j++
        }
        if (v != null && j - i > 1) {
            out.add(Block.Flight(v, rows.subList(i, j).toList()))
        } else {
            for (q in i until j) out.add(Block.One(rows[q]))
        }
        i = j
    }
    return out
}

// ---------------------------------------------------------------------- filter: one line, one sheet, one Apply button

@Composable
fun FilterLine(vm: Vm, u: UI) {
    Glass(gap = 8.dp) {
        Btn("Change filter", true, modifier = Modifier.fillMaxWidth()) { vm.openFilter() }
        Text(
            filtText(u.filt, u.items), fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
        )
        Text(
            "${u.view.rows.size} entries", color = Mu, fontSize = 12.sp,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Reset and Apply (or Back and Use) stay fixed at the bottom while the choices above scroll. */
@Composable
fun PanelFooter(content: @Composable RowScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Color(0xFF1C2319))) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Edge))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), content = content
        )
    }
}

/**
 * The filter is a panel inside the app window (not a separate window), so the status bar keeps its normal look
 * and the buttons can be pinned. Nothing changes in the lists until Apply is tapped.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterPanel(vm: Vm, u: UI) {
    var d by remember { mutableStateOf(u.filt) }
    var step by remember { mutableStateOf(0) }
    var which by remember { mutableStateOf(1) }
    if (step != 0) which = step
    val soft by animateDpAsState(if (step != 0) 18.dp else 0.dp, tween(260), label = "calBlur")
    BackHandler { if (step != 0) step = 0 else vm.closeFilter() }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().then(if (soft > 0.dp) Modifier.blur(soft) else Modifier).background(Color(0xFF1C2319))) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Filter your history", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                Text("Choose what you want to see, then tap Apply.", color = Mu, fontSize = 13.sp)
            }
            Btn("Close") { vm.closeFilter() }
        }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text("Period", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("today" to "Today", "yest" to "Yesterday", "7" to "7 days", "30" to "30 days", "all" to "All time", "custom" to "Pick dates")
                        .forEach { (k, l) ->
                            FilterChip(selected = d.period == k, onClick = { d = d.copy(period = k) }, label = { Text(l) })
                        }
                }
                if (d.period == "custom") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Btn("From: " + d.from.ifBlank { "any" }, modifier = Modifier.weight(1f)) { step = 1 }
                        Btn("To: " + d.to.ifBlank { "today" }, modifier = Modifier.weight(1f)) { step = 2 }
                    }
                }

                Divide()
                Text("Type", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf('a' to "All", 'b' to "Bought", 's' to "Sold").forEach { (k, l) ->
                        FilterChip(
                            selected = d.kind == k, onClick = { d = d.copy(kind = k) }, modifier = Modifier.weight(1f),
                            label = { Text(l, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                        )
                    }
                }

                fun itemsIn(country: String) = u.rows.filter { country.isEmpty() || u.tags[it.id]?.country == country }
                    .flatMap { it.items }.map { it.id }.filter { it > 0 }.toSet()

                Divide()
                Text("Plane type", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                val planes = u.tags.values.map { it.plane }.filter { it.isNotEmpty() }.distinct().sorted()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = d.plane.isEmpty(), onClick = { d = d.copy(plane = "") }, label = { Text("All planes") })
                    planes.forEach { p -> FilterChip(selected = d.plane == p, onClick = { d = d.copy(plane = p) }, label = { Text(p) }) }
                }

                Divide()
                Text("Trip country", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                val countries = u.tags.values.map { it.country }.filter { it.isNotEmpty() }.distinct().sorted()
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = d.country.isEmpty(), onClick = { d = d.copy(country = "") }, label = { Text("All countries") })
                    countries.forEach { c ->
                        FilterChip(
                            selected = d.country == c, label = { Text(c) },
                            // An item that this country never traded is dropped, so the result cannot come out empty by mistake.
                            onClick = { d = d.copy(country = c, itemF = if (d.itemF in itemsIn(c)) d.itemF else 0) }
                        )
                    }
                }

                Divide()
                Text("Item", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                val ids = itemsIn(d.country).sortedBy { u.items[it]?.name ?: "~" }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = d.itemF == 0, onClick = { d = d.copy(itemF = 0) }, label = { Text("All items") })
                    ids.forEach { id ->
                        FilterChip(selected = d.itemF == id, onClick = { d = d.copy(itemF = id) }, label = { Text(u.items[id]?.name ?: "Item #$id") })
                    }
                }
            }
            PanelFooter {
                Btn("Reset", modifier = Modifier.weight(1f)) { d = Filt() }
                Btn("Apply", true, modifier = Modifier.weight(1f)) { vm.applyFilter(d) }
            }
    }
    AnimatedVisibility(visible = step != 0, enter = fadeIn(tween(260)), exit = fadeOut(tween(200))) {
        key(which) {
            DatePick(
                if (which == 1) "FROM :" else "TO :",
                runCatching { LocalDate.parse(if (which == 1) d.from else d.to) }.getOrNull(),
                onDone = { day -> d = if (which == 1) d.copy(from = day.toString()) else d.copy(to = day.toString()); step = 0 },
                onBack = { step = 0 }
            )
        }
    }
    }
}

/** The white line between two groups of choices. */
@Composable
private fun Divide() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.35f)))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DatePick(word: String, initial: LocalDate?, onDone: (LocalDate) -> Unit, onBack: () -> Unit) {
    val ps = rememberDatePickerState(
        initialSelectedDateMillis = (initial ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    )
    Box(
        Modifier.fillMaxSize().background(Color(0x99000000))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { },
        contentAlignment = Alignment.Center
    ) {
        Column(Modifier.widthIn(max = 400.dp).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp)) {
            Text(
                word, fontSize = 44.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp).semantics { heading() }
            )
            DatePicker(
                state = ps, showModeToggle = false, title = null,
                headline = {
                    val day = ps.selectedDateMillis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    Text(
                        day?.let { "${it.dayOfMonth} ${it.month.name.lowercase().replaceFirstChar { c -> c.uppercase() }} ${it.year}" } ?: "Pick a day",
                        fontSize = 28.sp, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 14.dp)
                    )
                },
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)),
                colors = DatePickerDefaults.colors(containerColor = Color(0xFF222B1F))
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Back", modifier = Modifier.weight(1f)) { onBack() }
                Btn("Use this date", true, modifier = Modifier.weight(1f)) {
                    val ms = ps.selectedDateMillis
                    if (ms != null) onDone(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) else onBack()
                }
            }
        }
    }
}

// ---------------------------------------------------------------------- history

@Composable
fun HistoryTab(vm: Vm, u: UI) {
    var limit by remember(u.filt) { mutableStateOf(60) }
    val all = u.view.blocks
    val shown = all.take(limit)
    val list = rememberLazyListState()
    LazyColumn(
        Modifier.fillMaxSize().topShade(list),
        state = list,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + BarCurve),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "filter") { FilterLine(vm, u) }
        if (u.itemsDenied) item(key = "names") {
            Glass(gap = 8.dp) {
                Note("Item names cannot be shown because this key does not allow reading item names. Create a new key with the button below (it already includes that permission), then paste it.", true)
                Btn("Create a key with item names", true, modifier = Modifier.fillMaxWidth()) { KeyOrigin.y = -1f; vm.changeKey() }
            }
        }
        if (u.histBusy) item(key = "sync") { Text("Updating from Torn...", color = Mu, fontSize = 12.sp) }
        if (all.isEmpty()) {
            item(key = "empty") {
                Glass {
                    Note(
                        when {
                            !u.logOn -> "The log is off. Change the key to one with the log permission."
                            u.logDenied -> "This key cannot read the log. Use a key with the log permission."
                            u.rows.isEmpty() -> "No transactions yet. Your history is pulled from Torn, and the first pull can take a moment."
                            else -> "Nothing matches this filter. Tap Change filter and pick a longer period."
                        },
                        u.logDenied
                    )
                }
            }
        }
        items(shown, key = { it.key }) { b ->
            when (b) {
                is Block.Day -> Column(Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 10.dp)) {
                    Text(b.label, fontWeight = FontWeight.Bold)
                    b.lines.forEach { (k, v) ->
                        Row {
                            Text(k, color = Mu, fontSize = 13.sp, modifier = Modifier.weight(1f))
                            Text(v, color = Mu, fontSize = 13.sp, style = NUM.copy(fontSize = 13.sp))
                        }
                    }
                }
                is Block.Flight -> FlightBlock(b, u)
                is Block.One -> LogItem(b.r, u.tct, u.items, u.areas)
            }
        }
        if (all.size > limit) {
            item(key = "more") { Btn("Show more (${all.size - limit} left)", modifier = Modifier.fillMaxWidth()) { limit += 60 } }
        }
    }
}

@Composable
fun FlightBlock(b: Block.Flight, u: UI) {
    var open by rememberSaveable { mutableStateOf(false) }
    val turn by animateFloatAsState(if (open) 90f else 0f, tween(300), label = "chevron")
    val name = u.areas[b.v.dest] ?: b.rows.map { it.place }.firstOrNull { it.isNotEmpty() } ?: "Area ${b.v.dest}"
    val s = summarize(b.rows)
    fun names(kind: Char): String = b.rows.filter { it.kind == kind }.flatMap { it.items }.groupBy { it.id }
        .entries.joinToString(", ") { (id, list) -> (u.items[id]?.name ?: "Item #$id") + " x${list.sumOf { it.qty }}" }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0x47000000))) {
        Column(Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 48.dp).padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("▸", modifier = Modifier.padding(end = 8.dp).rotate(turn))
                Text("$name trip", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                Text("${b.rows.size} transactions", color = Mu, fontSize = 13.sp)
            }
            if (s.bTx > 0) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(names('b'), color = Mu, fontSize = 13.sp, modifier = Modifier.weight(1f).alignByBaseline())
                Text(money(s.spent), fontWeight = FontWeight.Bold, style = NUM, modifier = Modifier.alignByBaseline())
            }
            if (s.sTx > 0) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Sold " + names('s'), color = Mu, fontSize = 13.sp, modifier = Modifier.weight(1f).alignByBaseline())
                Text("+" + money(s.sold), color = Ac, fontWeight = FontWeight.Bold, style = NUM, modifier = Modifier.alignByBaseline())
            }
        }
        AnimatedVisibility(
            visible = open,
            enter = expandVertically(tween(350), expandFrom = Alignment.Top) + fadeIn(tween(450)),
            exit = shrinkVertically(tween(280), shrinkTowards = Alignment.Top) + fadeOut(tween(200))
        ) {
            Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                b.rows.forEach { LogItem(it, u.tct, u.items, u.areas, false) }
            }
        }
    }
}

// ---------------------------------------------------------------------- summary

@Composable
fun SummaryTab(vm: Vm, u: UI) {
    val scroll = rememberScrollState()
    val xlsx = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    ) { uri -> if (uri != null) vm.exportXlsx(uri) }
    val s = u.view.sum
    Column(
        Modifier.fillMaxSize().topShade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + BarCurve),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        FilterLine(vm, u)
        if (u.view.rows.isEmpty()) {
            Glass { Note(if (u.rows.isEmpty()) "No transactions yet." else "Nothing matches this filter. Tap Change filter and pick a longer period.") }
        } else {
            Glass {
                H2("Totals")
                if (s.bTx > 0) KV("Total spent", money(s.spent))
                if (s.sTx > 0) KV("Total sold", money(s.sold))
                if (s.bTx > 0) KV("Items bought", s.bq.toString())
                if (s.sTx > 0) KV("Items sold", s.sq.toString())
                KV("Transactions", (s.bTx + s.sTx).toString())
                if (s.bq > 0) KV("Average price per item bought", money(s.spent / s.bq))
                Btn("Export Excel", true, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) { 
                    // The name carries when the report was made, so older exports are not overwritten.
                    xlsx.launch("torn-travel-report-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmm")) + ".xlsx")
                 }
            }
            Glass(gap = 6.dp) {
                H2("By item")
                s.items.forEach { ItemSumRow(it, u.items) }
            }
            Text(
                "Market value is Torn's market value, not the real selling price, and it is before selling fees.",
                color = Mu, fontSize = 12.sp
            )
        }
    }
}

@Composable
fun ItemSumRow(a: ItemSum, items: Map<Int, ItemInfo>) {
    val info = items[a.id]
    val name = if (a.id > 0) (info?.name ?: "Item #${a.id}") else "Unknown item"
    Column(Modifier.fillMaxWidth().padding(top = 6.dp)) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Edge))
        Spacer(Modifier.height(8.dp))
        SumLine(name, if (a.bn > 0) money(a.bt) else "+" + money(a.st), true, if (a.bn > 0) Tx else Ac)
        if (a.bn > 0) {
            val avg = if (a.bq > 0) a.bt / a.bq else 0L
            val mk = info?.market ?: 0L
            Text("${a.bq} pcs · avg ${money(avg)} · bought ${a.bn}x", color = Mu, fontSize = 12.sp)
            if (mk > 0) {
                val diff = mk - avg
                val d = if (avg > 0) (if (diff >= 0) "+" else "-") + money(abs(diff)) + " each" else ""
                SumLine("Market " + money(mk), d, false, if (diff >= 0) Ac else Er)
            }
        }
        if (a.sn > 0) {
            val avgS = if (a.sq > 0) a.st / a.sq else 0L
            SumLine("Sold ${a.sq} pcs · avg ${money(avgS)} · ${a.sn}x", if (a.bn > 0) "+" + money(a.st) else "", false, Ac)
        }
    }
}

/** Label on the left, amount on one shared right edge. */
@Composable
fun SumLine(left: String, right: String, head: Boolean, rightColor: Color) {
    val size = if (head) 14.sp else 12.sp
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            left, color = if (head) Tx else Mu, fontSize = size, fontWeight = if (head) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.weight(1f).alignByBaseline()
        )
        Text(right, color = rightColor, style = NUM.copy(fontSize = size), modifier = Modifier.alignByBaseline())
    }
}

// ---------------------------------------------------------------------- settings

/** One box, one choice: when to be alerted before landing. */
@Composable
fun AlertPicker(vm: Vm, u: UI) {
    val opts = listOf(
        -1 to "No alert", 0 to "When I land", 1 to "1 minute before landing", 2 to "2 minutes before landing",
        5 to "5 minutes before landing", 10 to "10 minutes before landing", 15 to "15 minutes before landing",
        30 to "30 minutes before landing"
    )
    val cur = u.mins.maxOrNull() ?: -1
    val label = opts.firstOrNull { it.first == cur }?.second ?: (if (cur < 0) "No alert" else "$cur minutes before landing")
    PickBox(label, opts.map { it.second }, opts.indexOfFirst { it.first == cur }) { vm.setAlertMin(opts[it].first) }
}

/** Picking a tone also plays it. */
@Composable
fun TonePicker(vm: Vm, u: UI) {
    val i = Alerts.TONES.indexOfFirst { it.first == u.tone }.coerceAtLeast(0)
    PickBox(Alerts.TONES[i].second, Alerts.TONES.map { it.second }, i) { vm.setTone(Alerts.TONES[it].first) }
}

@Composable
fun SettingsTab(vm: Vm, u: UI) {
    val scroll = rememberScrollState()
    val ctx = LocalContext.current
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.onNotif(ok)
        if (!ok && Build.VERSION.SDK_INT >= 33) {
            ctx.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            )
        }
    }
    val ask = { if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.onNotif(true) }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> if (uri != null) vm.exportCsv(uri) }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) vm.exportJson(uri) }
    val imp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importJson(uri) }
    var confirm by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().topShade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 12.dp + BarCurve),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Glass(gap = 10.dp) {
            H2("Display")
            Text("Time zone", color = Mu, fontSize = 13.sp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = !u.tct, onClick = { vm.setTct(false) }, modifier = Modifier.weight(1f),
                    label = { Text("My phone's time", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                )
                FilterChip(
                    selected = u.tct, onClick = { vm.setTct(true) }, modifier = Modifier.weight(1f),
                    label = { Text("Torn time (TCT)", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                )
            }
            ToggleRow("Moving background", "A slow color drift behind the screen. Turn it off to save battery.", u.motion) { vm.toggleMotion() }
        }
        Glass(gap = 10.dp) {
            H2("Arrival alerts")
            if (u.notif) {
                val before = u.mins.maxOrNull() ?: -1
                val plan = when {
                    u.sched <= 0 || before < 0 -> ""
                    before == 0 -> "\nYou'll be alerted when you land."
                    before == 1 -> "\nYou'll be alerted 1 minute before landing."
                    else -> "\nYou'll be alerted $before minutes before landing."
                }
                Note("Notifications are on.$plan", center = true)
            }
            else {
                Note("Notifications are off, so no alert can reach you.", true)
                Btn("Allow notifications", true, modifier = Modifier.fillMaxWidth()) { ask() }
            }
            Text("When should I alert you?", color = Mu, fontSize = 13.sp)
            AlertPicker(vm, u)
            ToggleRow("Countdown while flying", "Live countdown until you land. It also keeps the app awake so alerts ring on time, so leave it on.", u.live) { vm.toggleLive() }
            ToggleRow("Alarm sound", "A longer landing tone on the alarm volume.", u.alarm) { vm.toggleAlarm() }
            if (u.alarm) TonePicker(vm, u)
            ToggleRow(
                "Check while the app is closed",
                "Looks for new flights about every 15 minutes (the Android minimum). A flight shorter than that can be missed, so open the app after takeoff to be sure.",
                u.bg
            ) { vm.toggleBg() }
            Btn("Allow Autostart (needed on Xiaomi)", modifier = Modifier.fillMaxWidth()) { openAutostart(ctx) }
            Btn("Change alert sound", modifier = Modifier.fillMaxWidth()) { openSoundSettings(ctx) }
            Btn("Send a test alert", modifier = Modifier.fillMaxWidth()) { vm.test() }
        }
        Glass(gap = 8.dp) {
            H2("History and data")
            Text("${u.rows.size} entries are stored on this phone. They come from your Torn log, so a new phone only needs the same key.", color = Mu)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Export CSV (spreadsheet)", modifier = Modifier.weight(1f)) { csv.launch("abroad-log.csv") }
                Btn("Save backup (JSON)", modifier = Modifier.weight(1f)) { json.launch("abroad-log.json") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn("Restore backup", modifier = Modifier.weight(1f)) { imp.launch(arrayOf("application/json", "text/plain", "*/*")) }
                Btn("Pull history again", enabled = !u.histBusy, modifier = Modifier.weight(1f)) { vm.fullResync() }
            }
            Btn("Delete history on this phone", danger = true, modifier = Modifier.fillMaxWidth()) { confirm = true }
        }
        Glass(gap = 8.dp) {
            H2("API key")
            if (u.itemsDenied) Note("This key cannot read item names, so items show as numbers. Use Change key and create a new one.", true)
            var keyY by remember { mutableStateOf(-1f) }
            Btn("Change key", modifier = Modifier.fillMaxWidth().onGloballyPositioned { keyY = it.boundsInRoot().center.y }) {
                KeyOrigin.y = keyY
                vm.changeKey()
            }
        }
        Text("Abroad Log 3.5", color = Mu, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete history on this phone?") },
            text = { Text("Your data on Torn is not affected. The history is pulled again from the Torn log right away.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.wipe() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}
