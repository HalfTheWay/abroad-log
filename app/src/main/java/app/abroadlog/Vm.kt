package app.abroadlog

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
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

data class UI(
    val key: String, val setup: Boolean, val snap: Snap?, val pulling: Boolean, val error: String?,
    val tct: Boolean, val motion: Boolean, val mins: Set<Int>, val notif: Boolean, val sched: Int,
    val live: Boolean, val alarm: Boolean, val bg: Boolean,
    val verifying: Boolean, val setupMsg: String?, val setupErr: Boolean,
    val tab: Int, val period: String, val from: String, val to: String, val itemF: Int, val kind: Char,
    val rows: List<LogRow>, val visits: List<Visit>, val items: Map<Int, ItemInfo>, val areas: Map<Int, String>,
    val logOn: Boolean, val logDenied: Boolean, val histBusy: Boolean, val histMsg: String?, val toast: String?
)

class Vm(app: Application) : AndroidViewModel(app) {
    private val st = Store(app)
    private val hist = History(app)
    private val mu = Mutex()
    private val hmu = Mutex()
    @Volatile private var fails = 0
    private val k0 = st.key()

    val ui = MutableStateFlow(
        UI(
            key = k0, setup = k0.isEmpty(), snap = null, pulling = false, error = null,
            tct = st.bool("tct", false), motion = st.bool("motion", true), mins = st.mins(),
            notif = Alerts.enabled(app), sched = 0,
            live = Alerts.flag(app, "live", true), alarm = Alerts.flag(app, "alarm", false), bg = st.bool("bg", true),
            verifying = false, setupMsg = null, setupErr = false,
            tab = 0, period = "7", from = "", to = "", itemF = 0, kind = 'a',
            rows = emptyList(), visits = emptyList(), items = emptyMap(), areas = emptyMap(),
            logOn = st.bool("sl", true), logDenied = false, histBusy = false, histMsg = null, toast = null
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
        val out = HashMap<Int, String>()
        for (a in ids) {
            val n = st.str("area_$a", "")
            if (n.isNotEmpty()) out[a] = n
        }
        return out
    }

    private fun push() {
        val a = areaMap()
        ui.update { it.copy(rows = hist.rows, visits = hist.visits, areas = a) }
    }

    /** Names and market values, one id at a time, cached for 6 hours, at most 8 requests per cycle. */
    private fun loadItems() {
        val k = ui.value.key
        if (k.isEmpty()) return
        val ids = hist.rows.flatMap { it.items }.map { it.id }.filter { it > 0 }.toSet()
        val now = System.currentTimeMillis()
        val out = HashMap<Int, ItemInfo>()
        var calls = 0
        for (id in ids) {
            var info = parseItem(st.str("item_$id", ""))
            val stale = info == null || now - (info?.at ?: 0L) > 6 * 3600_000L
            if (stale && calls < 8 && !Halt.active(st)) {
                calls++
                try {
                    val n = Torn.item(k, id)
                    if (n != null) { st.put("item_$id", "${n.name}|${n.market}|${n.at}"); info = n }
                } catch (e: Exception) {
                    // Names are optional, the log shows the item number instead.
                }
            }
            val fin = info
            if (fin != null) out[id] = fin
        }
        ui.update { it.copy(items = out) }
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
        val j = Torn.call(k, "user", "$sel")
        st.put("snap_json", j.toString())
        st.put("snap_at", t0)
        val s = Torn.parse(j, t0)
        val tr = s.trip
        if (tr != null) {
            try { learn(k, tr) } catch (e: Exception) { }
        }
        return s
    }

    suspend fun refresh(auto: Boolean = true) {
        val k = ui.value.key
        if (k.isEmpty() || ui.value.setup) return
        if (auto && Halt.active(st)) {
            ui.update { it.copy(error = Halt.text(st)) }
            return
        }
        if (!mu.tryLock()) return
        try {
            val t0 = System.currentTimeMillis()
            val snap = withContext(Dispatchers.IO) { fetchStatus(k, t0) }
            Halt.clear(st)
            fails = 0
            val a = getApplication<Application>()
            val n = Alerts.plan(a, snap.trip, snap.trip?.let { Torn.plane(it) } ?: "", ui.value.mins)
            val am = areaMap()
            ui.update { it.copy(snap = snap, error = null, notif = Alerts.enabled(a), sched = n, areas = am) }
            startHistory(false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiError) Halt.set(st, e.code) else fails = minOf(5, fails + 1)
            ui.update { it.copy(error = msgOf(e)) }
        } finally {
            mu.unlock()
        }
    }

    /** User-initiated refresh (pull down or the Refresh button). It ignores a pause caused by an earlier error. */
    fun kick() {
        viewModelScope.launch {
            ui.update { it.copy(pulling = true) }
            refresh(false)
            ui.update { it.copy(pulling = false) }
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

    private fun pull(k: String, from: Long): Int {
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
            if (from == 0L) ui.update { it.copy(histMsg = "Pulling history... page $pages, ${hist.rows.size} entries") }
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
        if (full) ui.update { it.copy(histBusy = true, histMsg = "Pulling history...") }
        try {
            withContext(Dispatchers.IO) { pull(k, from) }
            st.put("hist_last", now)
            if (deep || full) st.put("hist_deep", now)
            if (full) st.put("hist_full", true)
            ui.update { it.copy(logDenied = false) }
            push()
            withContext(Dispatchers.IO) { loadItems() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiError) {
            if (e.code == 16) ui.update { it.copy(logDenied = true) }
            else { Halt.set(st, e.code); ui.update { it.copy(error = msgOf(e)) } }
        } catch (e: Exception) {
            // Keep what is stored; the next cycle tries again.
        } finally {
            ui.update { it.copy(histBusy = false, histMsg = null) }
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
    fun verify(k: String, sp: Boolean, sl: Boolean) {
        if (!Regex("[A-Za-z0-9]{16}").matches(k)) {
            ui.update { it.copy(setupMsg = "A Torn key has 16 letters and digits.", setupErr = true) }
            return
        }
        viewModelScope.launch {
            ui.update { it.copy(verifying = true, setupMsg = null) }
            try {
                withContext(Dispatchers.IO) { Torn.call(k, "key", "info") }
                val old = st.key()
                st.setKey(k)
                st.put("sp", sp)
                st.put("sl", sl)
                Halt.clear(st)
                fails = 0
                if (old != k) {
                    hist.clear()
                    for (n in listOf("hist_full", "hist_last", "hist_deep", "snap_json")) st.remove(n)
                }
                ui.update {
                    it.copy(
                        key = k, setup = false, verifying = false, snap = if (old == k) it.snap else null,
                        error = null, setupMsg = null, logOn = sl, logDenied = false,
                        rows = if (old == k) it.rows else emptyList(), visits = if (old == k) it.visits else emptyList()
                    )
                }
                refresh(false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(verifying = false, setupMsg = msgOf(e), setupErr = true) }
            }
        }
    }

    fun changeKey() { ui.update { it.copy(setup = true, setupMsg = null) } }
    fun cancelSetup() { if (ui.value.key.isNotEmpty()) ui.update { it.copy(setup = false) } }

    // ---------------------------------------------------------------- display and filters
    fun setTab(t: Int) { ui.update { it.copy(tab = t) } }
    fun setPeriod(p: String) {
        ui.update {
            if (p == "custom" && it.from.isEmpty() && it.to.isEmpty()) {
                val today = Instant.now().toString().substring(0, 10)
                it.copy(period = p, to = today, from = Instant.now().minusSeconds(6 * 86400L).toString().substring(0, 10))
            } else it.copy(period = p)
        }
    }
    fun setFrom(v: String) { ui.update { it.copy(from = v) } }
    fun setTo(v: String) { ui.update { it.copy(to = v) } }
    fun setItem(i: Int) { ui.update { it.copy(itemF = i) } }
    fun setKind(c: Char) { ui.update { it.copy(kind = c) } }

    fun toggleTct() { val v = !ui.value.tct; st.put("tct", v); ui.update { it.copy(tct = v) } }
    fun toggleMotion() { val v = !ui.value.motion; st.put("motion", v); ui.update { it.copy(motion = v) } }

    // ---------------------------------------------------------------- alerts
    private fun replan() {
        val a = getApplication<Application>()
        val t = ui.value.snap?.trip
        val n = Alerts.plan(a, t, t?.let { Torn.plane(it) } ?: "", ui.value.mins)
        ui.update { it.copy(notif = Alerts.enabled(a), sched = n) }
    }

    fun setMin(m: Int, on: Boolean) {
        val s = if (on) ui.value.mins + m else ui.value.mins - m
        st.setMins(s)
        ui.update { it.copy(mins = s) }
        replan()
    }

    fun onNotif() = replan()

    fun toggleLive() {
        val v = !ui.value.live
        Alerts.setFlag(getApplication<Application>(), "live", v)
        ui.update { it.copy(live = v) }
        replan()
    }

    fun toggleAlarm() {
        val v = !ui.value.alarm
        Alerts.setFlag(getApplication<Application>(), "alarm", v)
        ui.update { it.copy(alarm = v) }
        replan()
    }

    fun toggleBg() {
        val v = !ui.value.bg
        st.put("bg", v)
        ui.update { it.copy(bg = v) }
        PollWorker.schedule(getApplication<Application>(), v)
    }

    fun test() = Alerts.test(getApplication<Application>())

    // ---------------------------------------------------------------- data tools
    fun fullResync() {
        if (!st.bool("sl", true)) return
        startHistory(true)
    }

    fun wipe() {
        hist.clear()
        for (n in listOf("hist_full", "hist_last", "hist_deep")) st.remove(n)
        push()
        ui.update { it.copy(toast = "Local history deleted. It will be pulled again from the Torn log.") }
        startHistory(true)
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

    private fun toast(m: String) { ui.update { it.copy(toast = m) } }

    fun exportCsv(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            toast(try { write(uri, csv()); "CSV saved." } catch (e: Exception) { "Could not save the file." })
        }
    }

    fun exportJson(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            toast(try { write(uri, json()); "Backup saved." } catch (e: Exception) { "Could not save the file." })
        }
    }

    fun importJson(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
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
                toast("Import done: $added new entries.")
            } catch (e: Exception) {
                toast("That file is not a valid backup.")
            }
        }
    }
}
