package app.abroadlog

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import java.time.ZoneOffset
import kotlin.math.abs

sealed class Block(val key: String) {
    class Day(val k: String, val label: String, val sum: String) : Block("d$k")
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
            val parts = ArrayList<String>()
            if (s.bTx > 0) parts.add("bought ${s.bq} · ${money(s.spent)}")
            if (s.sTx > 0) parts.add("sold ${s.sq} · ${money(s.sold)}")
            out.add(Block.Day(day, dayLabel(r.ts, tct), parts.joinToString("  ·  ")))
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
    Glass {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Showing", color = Mu, fontSize = 12.sp)
                Text(filtText(u.filt, u.items), fontWeight = FontWeight.Medium)
                Text("${u.view.rows.size} entries", color = Mu, fontSize = 12.sp)
            }
            Spacer(Modifier.width(12.dp))
            Btn("Change filter", true) { vm.openFilter() }
        }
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
    BackHandler { if (step != 0) step = 0 else vm.closeFilter() }
    Column(Modifier.fillMaxSize().background(Color(0xFF1C2319))) {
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
        if (step == 0) {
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

                Text("Type", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf('a' to "All", 'b' to "Bought", 's' to "Sold").forEach { (k, l) ->
                        FilterChip(
                            selected = d.kind == k, onClick = { d = d.copy(kind = k) }, modifier = Modifier.weight(1f),
                            label = { Text(l, Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
                        )
                    }
                }

                Text("Item", color = Mu, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                val ids = u.rows.flatMap { it.items }.map { it.id }.filter { it > 0 }.toSet().sortedBy { u.items[it]?.name ?: "~" }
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
        } else {
            val which = if (step == 1) "From" else "To"
            DatePick(
                "$which which day?", runCatching { LocalDate.parse(if (step == 1) d.from else d.to) }.getOrNull(),
                onDone = { day -> d = if (step == 1) d.copy(from = day.toString()) else d.copy(to = day.toString()); step = 0 },
                onBack = { step = 0 }
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ColumnScope.DatePick(title: String, initial: LocalDate?, onDone: (LocalDate) -> Unit, onBack: () -> Unit) {
    val ps = rememberDatePickerState(
        initialSelectedDateMillis = (initial ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
    )
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
        DatePicker(state = ps, showModeToggle = false)
    }
    PanelFooter {
        Btn("Back", modifier = Modifier.weight(1f)) { onBack() }
        Btn("Use this date", true, modifier = Modifier.weight(1f)) {
            val ms = ps.selectedDateMillis
            if (ms != null) onDone(Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate()) else onBack()
        }
    }
}

// ---------------------------------------------------------------------- history

@Composable
fun HistoryTab(vm: Vm, u: UI) {
    var limit by remember(u.filt) { mutableStateOf(60) }
    val all = u.view.blocks
    val shown = all.take(limit)
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item(key = "filter") { FilterLine(vm, u) }
        if (u.itemsDenied) item(key = "names") {
            Glass(gap = 8.dp) {
                Note("Item names cannot be shown because this key does not allow reading item names. Create a new key with the button below (it already includes that permission), then paste it.", true)
                Btn("Create a key with item names", true, modifier = Modifier.fillMaxWidth()) { vm.changeKey() }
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
                is Block.Day -> Row(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text(b.label, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(b.sum, color = Mu, fontSize = 12.sp)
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
    var open by remember { mutableStateOf(false) }
    val name = u.areas[b.v.dest] ?: b.rows.map { it.place }.firstOrNull { it.isNotEmpty() } ?: "Area ${b.v.dest}"
    val s = summarize(b.rows)
    val preview = b.rows.flatMap { r -> r.items.map { x -> (if (r.kind == 's') "sold " else "") + (u.items[x.id]?.name ?: "Item #${x.id}") + " x${x.qty}" } }
        .take(3).joinToString(", ")
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(Color(0x47000000))) {
        Row(
            Modifier.fillMaxWidth().clickable { open = !open }.heightIn(min = 48.dp).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text((if (open) "▾ " else "▸ ") + name + " trip", fontWeight = FontWeight.Bold)
                Text("${b.rows.size} transactions · $preview", color = Mu, fontSize = 13.sp)
            }
            Column(horizontalAlignment = Alignment.End) {
                if (s.bTx > 0) Text(money(s.spent), fontWeight = FontWeight.Bold)
                if (s.sTx > 0) Text("+" + money(s.sold), color = Ac, fontSize = 13.sp)
            }
        }
        if (open) {
            Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                b.rows.forEach { LogItem(it, u.tct, u.items, u.areas, false) }
            }
        }
    }
}

// ---------------------------------------------------------------------- summary

@Composable
fun SummaryTab(vm: Vm, u: UI) {
    val s = u.view.sum
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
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
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Row {
            Text(name, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            if (a.bn > 0) Text(money(a.bt)) else Text("+" + money(a.st), color = Ac)
        }
        if (a.bn > 0) {
            val avg = if (a.bq > 0) a.bt / a.bq else 0L
            val mk = info?.market ?: 0L
            val diff: Long? = if (mk > 0 && avg > 0) mk - avg else null
            val market = if (mk > 0) " · market " + money(mk) else ""
            val d = if (diff != null) " (" + (if (diff >= 0) "+" else "-") + money(abs(diff)) + " each)" else ""
            Text("${a.bq} pcs · avg ${money(avg)} · bought ${a.bn}x$market$d", color = Mu, fontSize = 12.sp)
        }
        if (a.sn > 0) {
            val avgS = if (a.sq > 0) a.st / a.sq else 0L
            Text("Sold ${a.sq} pcs · avg ${money(avgS)} · ${a.sn}x · total ${money(a.st)}", color = Mu, fontSize = 12.sp)
        }
    }
}

// ---------------------------------------------------------------------- settings

/** One box, one choice: when to be alerted before landing. */
@Composable
fun AlertPicker(vm: Vm, u: UI) {
    var open by remember { mutableStateOf(false) }
    val opts = listOf(
        -1 to "No alert", 0 to "When I land", 1 to "1 minute before landing", 2 to "2 minutes before landing",
        5 to "5 minutes before landing", 10 to "10 minutes before landing", 15 to "15 minutes before landing",
        30 to "30 minutes before landing"
    )
    val cur = u.mins.maxOrNull() ?: -1
    val label = opts.firstOrNull { it.first == cur }?.second ?: (if (cur < 0) "No alert" else "$cur minutes before landing")
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(
            onClick = { open = true }, shape = RoundedCornerShape(6.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)
        ) {
            Text(label, Modifier.weight(1f))
            Text("▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            opts.forEach { (v, l) ->
                DropdownMenuItem(
                    text = { Text((if (v == cur) "✓  " else "     ") + l) },
                    onClick = { vm.setAlertMin(v); open = false }
                )
            }
        }
    }
}

@Composable
fun SettingsTab(vm: Vm, u: UI) {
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
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Glass(gap = 10.dp) {
            H2("Display")
            Text("Time zone", color = Mu)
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
            if (u.notif) Note("Notifications are on. " + (if (u.sched > 0) "${u.sched} alert" + (if (u.sched > 1) "s are" else " is") + " set for this flight." else "Alerts are set automatically when you take off."))
            else {
                Note("Notifications are off, so no alert can reach you.", true)
                Btn("Allow notifications", true, modifier = Modifier.fillMaxWidth()) { ask() }
            }
            Text("When should I alert you?", color = Mu)
            AlertPicker(vm, u)
            ToggleRow("Countdown while flying", "Shows a live countdown in your notifications until you land.", u.live) { vm.toggleLive() }
            ToggleRow("Alarm sound", "Uses a louder alarm sound for the alert.", u.alarm) { vm.toggleAlarm() }
            ToggleRow(
                "Check while the app is closed",
                "Looks for new flights about every 15 minutes (the Android minimum). A flight shorter than that can be missed, so open the app after takeoff to be sure.",
                u.bg
            ) { vm.toggleBg() }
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
            Text("The key is saved on this phone, encrypted, and is only sent to api.torn.com. It needs these permissions: user (basic, travel, profile, log) and torn (items, for item names).", color = Mu)
            if (u.itemsDenied) Note("This key cannot read item names, so items show as numbers. Use Change key and create a new one.", true)
            Btn("Change key", modifier = Modifier.fillMaxWidth()) { vm.changeKey() }
        }
        Glass(gap = 4.dp) {
            H2("Countries")
            Text("Torn stores a number for each country. Names are learned when you fly out of Torn.", color = Mu)
            if (u.areas.isEmpty()) Text("None learned yet.", color = Mu)
            u.areas.entries.sortedBy { it.key }.forEach { KV("Area ${it.key}", it.value) }
        }
        Text("Abroad Log 2.4", color = Mu, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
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
