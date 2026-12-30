package app.abroadlog

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.Instant

fun parseItem(s: String): ItemInfo? {
    val p = s.split("|")
    if (p.size != 3) return null
    return ItemInfo(p[0], p[1].toLongOrNull() ?: 0L, p[2].toLongOrNull() ?: 0L)
}

/** What the History and Summary tabs display for the current filter, computed off the main thread. */
class FView(val rows: List<LogRow>, val blocks: List<Block>, val sum: Sum)

/** Torn's area numbers, matched against flight times and country-only items in a full travel log. */
private val AREA_NAMES = mapOf(
    2 to "Mexico", 3 to "Hawaii", 4 to "South Africa", 5 to "Japan", 6 to "China", 7 to "Argentina",
    8 to "Switzerland", 9 to "Canada", 10 to "United Kingdom", 11 to "UAE", 12 to "Cayman Islands"
)

data class UI(
    val key: String, val setup: Boolean, val snap: Snap?, val pulling: Boolean, val error: String?,
    val tct: Boolean, val motion: Boolean, val mins: Set<Int>, val notif: Boolean, val sched: Int,
    val live: Boolean, val alarm: Boolean, val bg: Boolean, val tone: String,
    val verifying: Boolean, val setupMsg: String?, val setupErr: Boolean,
    val tab: Int, val filt: Filt, val rows: List<LogRow>, val visits: List<Visit>,
    val items: Map<Int, ItemInfo>, val areas: Map<Int, String>, val view: FView,
    val logOn: Boolean, val logDenied: Boolean, val histBusy: Boolean, val itemsDenied: Boolean,
    val busy: String?, val busyDetail: String?, val hideable: Boolean, val hidden: Boolean, val msg: String?,
    val showFilter: Boolean, val refreshing: Boolean,
    val tags: Map<String, Tag> = emptyMap(),
    /** An error banner. It stays until the person closes it. */
    val alert: String? = null
)

class Vm(app: Application) : AndroidViewModel(app) {
    private val st = Store(app)
    private val hist = History(app)
    private val mu = Mutex()
    private val hmu = Mutex()
    @Volatile private var fails = 0
    private var msgJob: Job? = null
    private var viewJob: Job? = null
    private val k0 = st.key()

    val ui = MutableStateFlow(
        UI(
            key = k0, setup = k0.isEmpty(), snap = null, pulling = false, error = null,
            tct = st.bool("tct", false), motion = st.bool("motion", true), mins = st.mins(),
            notif = Alerts.enabled(app), sched = 0,
            live = Alerts.flag(app, "live", true), alarm = Alerts.flag(app, "alarm", false), tone = Alerts.tone(app), bg = st.bool("bg", true),
            verifying = false, setupMsg = null, setupErr = false,
            tab = 0, filt = Filt(), rows = emptyList(), visits = emptyList(), items = emptyMap(), areas = emptyMap(),
            view = FView(emptyList(), emptyList(), summarize(emptyList())),
            logOn = st.bool("sl", true), logDenied = false, histBusy = false, itemsDenied = false,
            busy = null, busyDetail = null, hideable = false, hidden = false, msg = null,
            showFilter = false, refreshing = false
        )
    )

    init {
        loadCache()
        viewModelScope.launch(Dispatchers.IO) {
            hist.load()
            push()
            loadItems()
        }
    }

    // ---------------------------------------------------------------- feedback
    /** A short message at the bottom of the screen, so every button visibly does something. */
    fun say(m: String) {
        ui.update { it.copy(msg = m) }
        msgJob?.cancel()
        msgJob = viewModelScope.launch {
            delay(3000)
            ui.update { if (it.msg == m) it.copy(msg = null) else it }
        }
    }

    private fun setBusy(m: String, detail: String? = null, hideable: Boolean = false) {
        ui.update { it.copy(busy = m, busyDetail = detail, hideable = hideable, hidden = false) }
    }

    private fun clearBusy() { ui.update { it.copy(busy = null, busyDetail = null, hideable = false, hidden = false) } }
    fun hideBusy() { ui.update { it.copy(hidden = true) } }

    // ---------------------------------------------------------------- helpers
    private fun msgOf(e: Exception): String = when (e) {
        is ApiError -> e.message ?: "Torn error."
        is IOException -> "No connection to Torn. Check your internet."
        else -> e.message ?: "Could not reach Torn."
    }

    /** Waits longer between automatic refreshes after network failures. */
    fun nextDelay(): Long = if (fails > 0) minOf(300_000L, 30_000L shl fails) else 30_000L

    private fun loadCache() {
        val js = st.str("snap_json", "")
        if (js.isEmpty()) return
        try {
            var s = Torn.parse(JSONObject(js), st.lng("snap_at", 0))
            val tr = s.trip
            if (tr != null && tr.arrMs <= System.currentTimeMillis()) s = s.copy(trip = null)
            ui.update { it.copy(snap = s) }
        } catch (e: Exception) {
            // Ignore a damaged cache.
        }
    }

    /** Area numbers are Torn-internal. 5 = Japan was confirmed by the owner; the rest are learned from flights (see learn). */
    private fun areaMap(): Map<Int, String> {
        if (st.str("area_5", "").isEmpty()) st.put("area_5", "Japan")
        val ids = HashSet<Int>()
        for (r in hist.rows) if (r.area > 0) ids.add(r.area)
        for (v in hist.visits) ids.add(v.dest)
        val out = HashMap(AREA_NAMES)
        for (a in ids - AREA_NAMES.keys) {
            val n = st.str("area_$a", "")
            if (n.isNotEmpty()) out[a] = n
        }
        return out
    }

    private fun push() {
        val a = areaMap()
        ui.update { it.copy(rows = hist.rows, visits = hist.visits, areas = a) }
        recompute()
    }

    /** Applies the filter to the stored history on a background thread. */
    private suspend fun computeView() {
        val v = ui.value
        val (tags, fv) = withContext(Dispatchers.Default) {
            val tags = tagRows(v.rows, v.visits, v.areas)
            val rows = filterRows(v.rows, v.filt, v.tct, tags)
            tags to FView(rows, blocks(rows, v.visits, v.tct), summarize(rows))
        }
        ui.update { it.copy(view = fv, tags = tags) }
    }

    private fun tagRows(rows: List<LogRow>, visits: List<Visit>, areas: Map<Int, String>): Map<String, Tag> {
        val deps = hist.deps.associateBy { it.ts }
        return rows.associate { r ->
            val visit = tripAt(visits, r.ts)
            val country = if (visit != null) areas[visit.dest] ?: "Area ${visit.dest}" else areas[r.area] ?: r.place
            val dep = visit?.let { deps[it.key] }
            r.id to Tag(country, if (dep != null) planeName(dep, country) else "")
        }
    }

    private fun recompute() {
        viewJob?.cancel()
        viewJob = viewModelScope.launch { computeView() }
    }

    private fun perItem(k: String, need: List<Int>, cur: HashMap<Int, ItemInfo>) {
        var calls = 0
        for (id in need) {
            if (calls >= 5) break
            calls++
            try {
                val n = Torn.item(k, id)
                if (n != null) { st.put("item_$id", "${n.name}|${n.market}|${n.at}"); cur[id] = n }
            } catch (x: Exception) {
                // Names are optional, the log shows the item number instead.
            }
        }
    }

    /**
     * Names and market values come from Torn only (an item number alone does not say what the item is).
     * One catalog request when something is missing or older than 6 hours. It needs the "torn > items" permission on the key,
     * so error 16 is remembered and shown to the user instead of failing silently.
     */
    private fun loadItems() {
        val k = ui.value.key
        if (k.isEmpty()) return
        val ids = hist.rows.flatMap { it.items }.map { it.id }.filter { it > 0 }.toSet()
        val now = System.currentTimeMillis()
        val cur = HashMap<Int, ItemInfo>()
        val need = ArrayList<Int>()
        for (id in ids) {
            val info = parseItem(st.str("item_$id", ""))
            if (info != null) cur[id] = info
            if (info == null || now - info.at > 6 * 3600_000L) need.add(id)
        }
        var denied = st.bool("items_denied", false)
        if (need.isNotEmpty() && !Halt.active(st) && now - st.lng("items_try", 0) > 600_000L) {
            denied = false
            st.put("items_try", now)
            try {
                for ((id, inf) in Torn.catalog(k, need.toSet())) {
                    st.put("item_$id", "${inf.name}|${inf.market}|${inf.at}")
                    cur[id] = inf
                }
            } catch (e: ApiError) {
                if (e.code == 16) denied = true else perItem(k, need, cur)
            } catch (e: Exception) {
                perItem(k, need, cur)
            }
            st.put("items_denied", denied)
        }
        val missing = need.any { !cur.containsKey(it) }
        ui.update { it.copy(items = cur, itemsDenied = denied && missing) }
        recompute()
    }

    /** While flying out of Torn, the live status names the destination and the "Travel depart" log carries its number. Pair them once. */
    private fun learn(k: String, t: Trip) {
        if (t.dest == "Torn" || t.dest.isEmpty() || st.str("learn_${t.dep}", "") == "1") return
        val lg = Torn.call(k, "user", "log", "&log=6000&limit=3").optJSONObject("log") ?: return
        val e = lg.keys().asSequence().mapNotNull { lg.optJSONObject(it) }.maxByOrNull { it.optLong("timestamp") } ?: return
        val d = e.optJSONObject("data") ?: return
        if (d.optInt("origin") == 1 && d.optInt("destination") > 1 && e.optLong("timestamp") >= t.dep - 120) {
            st.put("area_${d.optInt("destination")}", t.dest)
        }
        st.put("learn_${t.dep}", "1")
    }

    // ---------------------------------------------------------------- status refresh
    private fun fetchStatus(k: String, t0: Long): Snap {
        val sel = if (st.bool("sp", true)) "basic,travel,profile" else "basic,travel"
        val j = Torn.call(k, "user", sel)
        st.put("snap_json", j.toString())
        st.put("snap_at", t0)
        val s = Torn.parse(j, t0)
        val tr = s.trip
        if (tr != null) {
            try { learn(k, tr) } catch (e: Exception) { }
        }
        return s
    }

    private var dismissed: String? = null

    /** A closed banner does not come back for the same problem until a refresh has worked again. */
    private fun raise(problem: String) {
        if (problem == dismissed) return
        val sn = ui.value.snap
        val since = if (sn != null) " Showing data from ${fmt(sn.at / 1000, ui.value.tct)}." else ""
        ui.update { it.copy(alert = problem + since) }
    }

    fun closeAlert() {
        dismissed = ui.value.error
        ui.update { it.copy(alert = null) }
    }

    fun wake() {
        Halt.wake(st)
        fails = 0
    }

    /** The "Try again" button: one request now, whatever the pause says. */
    fun retry() {
        dismissed = null
        fails = 0
        Halt.clear(st)
        ui.update { it.copy(alert = null) }
        kick()
    }

    /** Returns true when the status was refreshed. */
    suspend fun refresh(auto: Boolean = true): Boolean {
        val k = ui.value.key
        if (k.isEmpty() || ui.value.setup) return false
        if (auto && Halt.active(st)) {
            ui.update { it.copy(error = Halt.text(st)) }
            raise(Halt.text(st))
            return false
        }
        if (!mu.tryLock()) return false
        try {
            val t0 = System.currentTimeMillis()
            val snap = withContext(Dispatchers.IO) { fetchStatus(k, t0) }
            Halt.clear(st)
            fails = 0
            val a = getApplication<Application>()
            val n = Alerts.plan(a, snap.trip, snap.trip?.let { Torn.plane(it) } ?: "", ui.value.mins)
            val am = areaMap()
            dismissed = null
            ui.update { it.copy(snap = snap, error = null, alert = null, notif = Alerts.enabled(a), sched = n, areas = am) }
            startHistory(false)
            return true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiError) Halt.set(st, e.code) else fails = minOf(5, fails + 1)
            ui.update { it.copy(error = msgOf(e)) }
            raise(msgOf(e))
            return false
        } finally {
            mu.unlock()
        }
    }

    /** User-initiated refresh. It ignores a pause caused by an earlier error. pull = true only for the pull-down gesture. */
    fun kick(pull: Boolean = false) {
        viewModelScope.launch {
            ui.update { it.copy(refreshing = true, pulling = pull) }
            val ok = refresh(false)
            ui.update { it.copy(refreshing = false, pulling = false) }
            // A successful update is shown by the "Updated" pill above the menu.
            if (!ok) say(if (ui.value.error != null) "Could not refresh" else "Already refreshing")
        }
    }

    // ---------------------------------------------------------------- history sync
    private fun logCall(k: String, tail: String): JSONObject =
        try {
            Torn.call(k, "user", "log", "&log=4201,4211,6000$tail")
        } catch (e: ApiError) {
            if (e.code == 16) throw e
            Torn.call(k, "user", "log", tail)
        }

    private fun pull(k: String, from: Long, showProgress: Boolean): Int {
        var to = 0L
        var pages = 0
        var added = 0
        while (pages < 300) {
            val tail = "&limit=100" + (if (from > 0) "&from=$from" else "") + (if (to > 0) "&to=$to" else "")
            val res = logCall(k, tail)
            val p = Torn.logs(res)
            pages++
            added += hist.merge(p.rows, p.deps)
            val n = res.optJSONObject("log")?.length() ?: 0
            if (showProgress) ui.update { it.copy(busyDetail = "Page $pages  ·  ${hist.rows.size} entries so far") }
            if (n < 100) break
            val oldest = (p.rows.map { it.ts } + p.deps.map { it.ts }).minOrNull() ?: break
            if (from > 0 && oldest <= from) break
            to = if (to != 0L && oldest >= to) oldest - 1 else oldest
            Thread.sleep(700)
        }
        return added
    }

    private suspend fun syncHistory(force: Boolean) {
        val k = ui.value.key
        if (k.isEmpty()) return
        val now = System.currentTimeMillis() / 1000
        val full = force || !st.bool("hist_full", false)
        val deep = now - st.lng("hist_deep", 0) > 6 * 3600
        val from = if (full) 0L else maxOf(0L, st.lng("hist_last", 0) - (if (deep) 72 * 3600L else 900L))
        ui.update { it.copy(histBusy = true) }
        if (full) setBusy("Pulling your history from Torn", "This can take a minute. You can keep using the app.", true)
        try {
            withContext(Dispatchers.IO) { pull(k, from, full) }
            st.put("hist_last", now)
            if (deep || full) st.put("hist_deep", now)
            if (full) st.put("hist_full", true)
            ui.update { it.copy(logDenied = false) }
            push()
            withContext(Dispatchers.IO) { loadItems() }
            if (full) say("History is up to date: ${hist.rows.size} entries.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            if (e.code == 16) ui.update { it.copy(logDenied = true) }
            else { Halt.set(st, e.code); ui.update { it.copy(error = msgOf(e)) } }
        } catch (e: Exception) {
            // Keep what is stored; the next cycle tries again.
        } finally {
            ui.update { it.copy(histBusy = false) }
            if (full) clearBusy()
        }
    }

    private fun startHistory(force: Boolean) {
        if (!st.bool("sl", true)) return
        viewModelScope.launch {
            if (!hmu.tryLock()) return@launch
            try { syncHistory(force) } finally { hmu.unlock() }
        }
    }

    // ---------------------------------------------------------------- setup
    fun verify(k: String) {
        if (!Regex("[A-Za-z0-9]{16}").matches(k)) {
            ui.update { it.copy(setupMsg = "A Torn key is 16 letters and numbers. Check that you copied all of it.", setupErr = true) }
            return
        }
        viewModelScope.launch {
            ui.update { it.copy(verifying = true, setupMsg = null) }
            setBusy("Checking your key")
            try {
                withContext(Dispatchers.IO) { Torn.call(k, "key", "info") }
                val old = st.key()
                st.setKey(k)
                st.put("sp", true)
                st.put("sl", true)
                Halt.clear(st)
                fails = 0
                st.remove("items_try")
                st.remove("items_denied")
                if (old != k) {
                    hist.clear()
                    for (n in listOf("hist_full", "hist_last", "hist_deep", "snap_json")) st.remove(n)
                }
                ui.update {
                    it.copy(
                        key = k, setup = false, verifying = false, snap = if (old == k) it.snap else null,
                        error = null, setupMsg = null, logOn = true, logDenied = false,
                        rows = if (old == k) it.rows else emptyList(), visits = if (old == k) it.visits else emptyList()
                    )
                }
                recompute()
                clearBusy()
                say("Key saved")
                refresh(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                clearBusy()
                ui.update { it.copy(verifying = false, setupMsg = msgOf(e), setupErr = true) }
            }
        }
    }

    fun changeKey() { ui.update { it.copy(setup = true, setupMsg = null) } }
    fun cancelSetup() { if (ui.value.key.isNotEmpty()) ui.update { it.copy(setup = false) } }

    // ---------------------------------------------------------------- display and filters
    fun setTab(t: Int) { ui.update { it.copy(tab = t) } }

    fun openFilter() { ui.update { it.copy(showFilter = true) } }
    fun closeFilter() { ui.update { it.copy(showFilter = false) } }

    fun applyFilter(f: Filt) {
        viewModelScope.launch {
            ui.update { it.copy(filt = f, showFilter = false) }
            setBusy("Searching your history")
            computeView()
            clearBusy()
            say("Showing ${ui.value.view.rows.size} entries")
        }
    }

    fun setTct(v: Boolean) {
        st.put("tct", v)
        ui.update { it.copy(tct = v) }
        recompute()
        say(if (v) "Times now follow Torn City Time (TCT)" else "Times now follow your phone")
    }

    fun toggleMotion() {
        val v = !ui.value.motion
        st.put("motion", v)
        ui.update { it.copy(motion = v) }
        say(if (v) "Background motion on" else "Background motion off")
    }

    // ---------------------------------------------------------------- alerts
    private fun replan() {
        val a = getApplication<Application>()
        val t = ui.value.snap?.trip
        val n = Alerts.plan(a, t, t?.let { Torn.plane(it) } ?: "", ui.value.mins)
        ui.update { it.copy(notif = Alerts.enabled(a), sched = n) }
    }

    /** One choice only: -1 = no alert, 0 = when landing, otherwise that many minutes before landing. */
    fun setAlertMin(m: Int) {
        val s: Set<Int> = if (m < 0) emptySet() else setOf(m)
        st.setMins(s)
        ui.update { it.copy(mins = s) }
        replan()
        say(
            if (m < 0) "No landing alert"
            else if (m == 0) "You will be alerted when you land"
            else "You will be alerted $m minute" + (if (m > 1) "s" else "") + " before landing"
        )
    }

    /** Called after the notification permission result. */
    fun onNotif(granted: Boolean) {
        replan()
        say(if (granted) "Notifications are on" else "Notifications are blocked. Opening Android settings.")
    }

    fun toggleLive() {
        val v = !ui.value.live
        Alerts.setFlag(getApplication<Application>(), "live", v)
        ui.update { it.copy(live = v) }
        replan()
        say(if (v) "Countdown shows while flying" else "Countdown notification off")
    }

    fun setTone(v: String) {
        val app = getApplication<Application>()
        Alerts.setTone(app, v)
        ui.update { it.copy(tone = v) }
        Alerts.preview(app, v)
        say("Alarm tone: " + Alerts.TONES.first { it.first == v }.second)
    }

    fun toggleAlarm() {
        val v = !ui.value.alarm
        Alerts.setFlag(getApplication<Application>(), "alarm", v)
        ui.update { it.copy(alarm = v) }
        replan()
        say(if (v) "Alarm sound is on" else "Alarm sound is off")
    }

    fun toggleBg() {
        val v = !ui.value.bg
        st.put("bg", v)
        ui.update { it.copy(bg = v) }
        PollWorker.schedule(getApplication<Application>(), v)
        say(if (v) "Checking for flights while closed" else "Not checking while closed")
    }

    fun test() {
        if (!ui.value.notif) { say("Allow notifications first."); return }
        Alerts.test(getApplication<Application>())
        say("Test alert in 15 seconds. Lock the screen now.")
    }

    // ---------------------------------------------------------------- data tools
    fun fullResync() {
        if (!st.bool("sl", true)) { say("The log is off for this key."); return }
        startHistory(true)
    }

    fun wipe() {
        viewModelScope.launch {
            setBusy("Deleting local history")
            withContext(Dispatchers.IO) {
                hist.clear()
                for (n in listOf("hist_full", "hist_last", "hist_deep")) st.remove(n)
            }
            push()
            clearBusy()
            say("Local history deleted. Pulling it again from Torn.")
            startHistory(true)
        }
    }

    private fun write(uri: Uri, text: String) {
        val s = getApplication<Application>().contentResolver.openOutputStream(uri) ?: throw IOException("no stream")
        s.use { it.write(text.toByteArray()) }
    }

    private fun csv(): String {
        val v = ui.value
        val sb = StringBuilder("log_id,time_utc,item_id,item_name,qty,cost_each,cost_total,place,area_id,area_name,type\n")
        fun q(s: String): String =
            if (s.any { it == ',' || it == '"' || it == '\n' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
        for (r in v.rows) {
            val its = if (r.items.isEmpty()) listOf(LItem(0, 0, 0, 0)) else r.items
            for (x in its) {
                val nm = if (x.id > 0) (v.items[x.id]?.name ?: "") else ""
                val an = if (r.area > 0) (v.areas[r.area] ?: "") else ""
                sb.append(q(r.id)).append(',').append(Instant.ofEpochSecond(r.ts)).append(',')
                    .append(if (x.id > 0) x.id.toString() else "").append(',').append(q(nm)).append(',')
                    .append(x.qty).append(',').append(x.each).append(',').append(x.total).append(',')
                    .append(q(r.place)).append(',').append(if (r.area > 0) r.area.toString() else "").append(',')
                    .append(q(an)).append(',').append(if (r.kind == 's') "sell" else "buy").append('\n')
            }
        }
        return sb.toString()
    }

    private fun json(): String {
        val ra = JSONArray()
        for (r in hist.rows) ra.put(History.pack(r))
        val da = JSONArray()
        for (d in hist.deps) da.put(History.packDep(d))
        return JSONObject().put("app", "abroad-log").put("v", 2)
            .put("exportedAt", Instant.now().toString()).put("rows", ra).put("deps", da).toString()
    }

    private fun save(what: String, uri: Uri, text: () -> String) {
        viewModelScope.launch {
            setBusy("Saving $what")
            val ok = withContext(Dispatchers.IO) { try { write(uri, text()); true } catch (e: Exception) { false } }
            clearBusy()
            say(if (ok) "$what saved" else "Could not save the file")
        }
    }

    fun exportCsv(uri: Uri) = save("CSV file", uri) { csv() }
    fun exportJson(uri: Uri) = save("Backup", uri) { json() }

    fun exportXlsx(uri: Uri) {
        viewModelScope.launch {
            setBusy("Building the Excel report")
            val v = ui.value
            val ok = withContext(Dispatchers.IO) {
                try {
                    val out = getApplication<Application>().contentResolver.openOutputStream(uri) ?: throw IOException("no stream")
                    out.use { writeReport(it, v, hist.deps) }
                    true
                } catch (e: Exception) {
                    false
                }
            }
            clearBusy()
            say(if (ok) "Excel report saved" else "Could not save the file")
        }
    }

    fun importJson(uri: Uri) {
        viewModelScope.launch {
            setBusy("Reading backup")
            val msg = withContext(Dispatchers.IO) {
                try {
                    val text = getApplication<Application>().contentResolver.openInputStream(uri)
                        ?.use { it.readBytes().toString(Charsets.UTF_8) } ?: throw IOException("no stream")
                    val o = JSONObject(text)
                    val ra = o.optJSONArray("rows") ?: throw IOException("bad format")
                    val rows = ArrayList<LogRow>()
                    for (i in 0 until ra.length()) History.unpack(ra.optJSONObject(i))?.let { rows.add(it) }
                    val deps = ArrayList<Dep>()
                    val da = o.optJSONArray("deps")
                    if (da != null) for (i in 0 until da.length()) History.unpackDep(da.optJSONArray(i))?.let { deps.add(it) }
                    val added = hist.merge(rows, deps)
                    push()
                    loadItems()
                    "Import done: $added new entries"
                } catch (e: Exception) {
                    "That file is not a valid backup"
                }
            }
            clearBusy()
            say(msg)
        }
    }
}
