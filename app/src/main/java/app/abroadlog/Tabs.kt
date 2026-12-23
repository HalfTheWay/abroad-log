package app.abroadlog

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

/** Rows that pass the period, kind and item filters. Shared by History and Summary. */
fun filterRows(u: UI): List<LogRow> {
    val b = bounds(u.period, u.from, u.to, u.tct, System.currentTimeMillis() / 1000)
    return u.rows.filter { r ->
        r.ts >= b.first && r.ts < b.second &&
            (u.kind == 'a' || r.kind == u.kind) &&
            (u.itemF == 0 || r.items.any { it.id == u.itemF })
    }
}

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
            if (s.bTx > 0) parts.add("${s.bq} items · ${money(s.spent)}")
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterBar(vm: Vm, u: UI) {
    Glass(gap = 8.dp) {
        H2("Filters")
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("today" to "Today", "yest" to "Yesterday", "7" to "7 days", "30" to "30 days", "all" to "All", "custom" to "Custom")
                .forEach { (k, l) -> FilterChip(selected = u.period == k, onClick = { vm.setPeriod(k) }, label = { Text(l) }) }
        }
        if (u.period == "custom") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(u.from, { vm.setFrom(it) }, Modifier.weight(1f), label = { Text("From") }, placeholder = { Text("YYYY-MM-DD") }, singleLine = true)
                OutlinedTextField(u.to, { vm.setTo(it) }, Modifier.weight(1f), label = { Text("To") }, placeholder = { Text("YYYY-MM-DD") }, singleLine = true)
            }
            Text("Leave one empty for an open range. Dates follow " + (if (u.tct) "TCT." else "your local time."), color = Mu, fontSize = 12.sp)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf('a' to "All", 'b' to "Buy", 's' to "Sell")
                .forEach { (k, l) -> FilterChip(selected = u.kind == k, onClick = { vm.setKind(k) }, label = { Text(l) }) }
        }
        var open by remember { mutableStateOf(false) }
        val ids = remember(u.rows) { u.rows.flatMap { it.items }.map { it.id }.filter { it > 0 }.toSet() }
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(if (u.itemF == 0) "All items" else (u.items[u.itemF]?.name ?: "Item #${u.itemF}"))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(text = { Text("All items") }, onClick = { vm.setItem(0); open = false })
                ids.sortedBy { u.items[it]?.name ?: "" }.forEach { id ->
                    DropdownMenuItem(text = { Text(u.items[id]?.name ?: "Item #$id") }, onClick = { vm.setItem(id); open = false })
                }
            }
        }
    }
}

@Composable
fun HistoryTab(vm: Vm, u: UI) {
    val rows = remember(u.rows, u.period, u.from, u.to, u.itemF, u.kind, u.tct) { filterRows(u) }
    val all = remember(rows, u.visits, u.tct) { blocks(rows, u.visits, u.tct) }
    var limit by remember { mutableStateOf(60) }
    val shown = all.take(limit)
    val hm = u.histMsg
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            Modifier.widthIn(max = 800.dp).fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "filters") { FilterBar(vm, u) }
            if (hm != null) item(key = "msg") { Glass { Note(hm) } }
            if (all.isEmpty()) {
                item(key = "empty") {
                    Glass {
                        Note(
                            when {
                                !u.logOn -> "The log is off. Change the key and include the log selection."
                                u.logDenied -> "Your key cannot read the log. Use a key with the log selection."
                                u.rows.isEmpty() -> "No transactions yet. Your history is pulled from the Torn log, and the first pull can take a moment."
                                else -> "Nothing under this filter. Try a longer period or All items."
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
                item(key = "more") { Btn("Show more (${all.size - limit} left)") { limit += 60 } }
            }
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
                Text((if (open) "▾ " else "▸ ") + name, fontWeight = FontWeight.Bold)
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

@Composable
fun SummaryTab(vm: Vm, u: UI) {
    val rows = remember(u.rows, u.period, u.from, u.to, u.itemF, u.kind, u.tct) { filterRows(u) }
    val s = remember(rows) { summarize(rows) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 800.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            FilterBar(vm, u)
            if (rows.isEmpty()) {
                Glass { Note(if (u.rows.isEmpty()) "No transactions yet." else "Nothing under this filter. Try a longer period or All items.") }
            } else {
                Glass {
                    H2("Totals")
                    if (s.bTx > 0) KV("Total spent", money(s.spent))
                    if (s.sTx > 0) KV("Total sold", money(s.sold))
                    if (s.bTx > 0) KV("Items bought", s.bq.toString())
                    if (s.sTx > 0) KV("Items sold", s.sq.toString())
                    KV("Transactions", (s.bTx + s.sTx).toString())
                    if (s.bq > 0) KV("Average per item", money(s.spent / s.bq))
                }
                Glass(gap = 6.dp) {
                    H2("By item")
                    s.items.forEach { ItemSumRow(it, u.items) }
                }
                Text(
                    "Market value is Torn's market value, not the actual selling price, and it is before selling fees.",
                    color = Mu, fontSize = 12.sp
                )
            }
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
            val d = if (diff != null) " (" + (if (diff >= 0) "+" else "-") + money(abs(diff)) + "/pcs)" else ""
            Text("${a.bq} pcs · avg ${money(avg)} · bought ${a.bn}x$market$d", color = Mu, fontSize = 12.sp)
        }
        if (a.sn > 0) {
            val avgS = if (a.sq > 0) a.st / a.sq else 0L
            Text("Sold ${a.sq} pcs · avg ${money(avgS)} · ${a.sn}x · total ${money(a.st)}", color = Mu, fontSize = 12.sp)
        }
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
        CheckRow("Countdown in the notification shade while flying", u.live) { vm.toggleLive() }
        CheckRow("Alarm sound on landing", u.alarm) { vm.toggleAlarm() }
        CheckRow("Check for flights while the app is closed", u.bg) { vm.toggleBg() }
        Text(
            "While closed, the check runs about every 15 minutes (the Android minimum), so a flight shorter than that can be missed. Open the app after takeoff to be sure.",
            color = Mu, fontSize = 12.sp
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Allow notifications") { askPermission() }
            Btn("Send test in 5 s") { vm.test() }
        }
        val s = if (u.sched > 0) "${u.sched} alert" + (if (u.sched > 1) "s" else "") + " scheduled for this flight." else "No alerts scheduled."
        Note("Notifications: " + (if (u.notif) "allowed" else "not allowed yet") + ". " + s)
    }
}

@Composable
fun SettingsTab(vm: Vm, u: UI) {
    val ctx = LocalContext.current
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        vm.onNotif()
        if (!ok && Build.VERSION.SDK_INT >= 33) {
            ctx.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            )
        }
    }
    val csv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri -> if (uri != null) vm.exportCsv(uri) }
    val json = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri -> if (uri != null) vm.exportJson(uri) }
    val imp = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.importJson(uri) }
    var confirm by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 800.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Glass(gap = 8.dp) {
                H2("API key")
                Text("The key is saved on this phone, encrypted with the Android Keystore, and is only sent to api.torn.com. A Custom key with basic, travel, profile and log is enough.", color = Mu)
                Btn("Change key") { vm.changeKey() }
            }
            AlertsCard(vm, u) {
                if (Build.VERSION.SDK_INT >= 33) perm.launch(Manifest.permission.POST_NOTIFICATIONS) else vm.onNotif()
            }
            Glass(gap = 8.dp) {
                H2("Abroad history")
                Text("${u.rows.size} entries stored on this phone. They are pulled from the Torn log, so a new phone only needs the same key.", color = Mu)
                val t = u.toast
                if (t != null) Note(t)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Export CSV") { csv.launch("abroad-log.csv") }
                    Btn("Export JSON") { json.launch("abroad-log.json") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Import JSON") { imp.launch(arrayOf("application/json", "text/plain", "*/*")) }
                    Btn("Full re-sync", enabled = !u.histBusy) { vm.fullResync() }
                }
                Btn("Delete local history") { confirm = true }
            }
            Glass(gap = 4.dp) {
                H2("Areas")
                Text("Torn only stores an area number for each purchase. Names are learned when you fly out of Torn.", color = Mu)
                if (u.areas.isEmpty()) Text("None learned yet.", color = Mu)
                u.areas.entries.sortedBy { it.key }.forEach { KV("Area ${it.key}", it.value) }
            }
            Text("Abroad Log 2.1", color = Mu, fontSize = 12.sp, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Delete local history?") },
            text = { Text("Your data on Torn is not affected. The history is pulled again from the Torn log right away.") },
            confirmButton = { TextButton(onClick = { confirm = false; vm.wipe() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
        )
    }
}
