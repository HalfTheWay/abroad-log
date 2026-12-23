package app.abroadlog

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

class Store(c: Context) {
    private val p = c.getSharedPreferences("abroad", Context.MODE_PRIVATE)
    fun str(k: String, d: String): String = p.getString(k, d) ?: d
    fun bool(k: String, d: Boolean): Boolean = p.getBoolean(k, d)
    fun put(k: String, v: Any) {
        val e = p.edit()
        when (v) {
            is String -> e.putString(k, v)
            is Boolean -> e.putBoolean(k, v)
            else -> {}
        }
        e.apply()
    }
}

data class UI(
    val key: String, val setup: Boolean, val snap: Snap?, val pulling: Boolean, val error: String?,
    val tct: Boolean, val motion: Boolean, val mins: Set<Int>, val notif: Boolean, val sched: Int,
    val verifying: Boolean, val setupMsg: String?, val setupErr: Boolean
)

class Vm(app: Application) : AndroidViewModel(app) {
    private val st = Store(app)
    private val mu = Mutex()

    private fun readMins(): Set<Int> =
        st.str("mins", "10,1,0").split(",").mapNotNull { it.toIntOrNull() }.toSet()

    val ui = MutableStateFlow(
        UI(
            key = st.str("key", ""), setup = st.str("key", "").isEmpty(), snap = null, pulling = false, error = null,
            tct = st.bool("tct", false), motion = st.bool("motion", true), mins = readMins(),
            notif = Alerts.enabled(app), sched = 0, verifying = false, setupMsg = null, setupErr = false
        )
    )

    private fun msgOf(e: Exception): String = when (e) {
        is ApiError -> e.message ?: "Torn error."
        is IOException -> "No connection to Torn. Check your internet."
        else -> e.message ?: "Could not reach Torn."
    }

    /** Only abroad buy (4201) and abroad sell (4211) entries, so other activity cannot push them out of the latest 100. */
    private fun logCall(k: String): JSONObject =
        try {
            Torn.call(k, "user", "log", "&log=4201,4211&limit=100")
        } catch (e: ApiError) {
            if (e.code == 16) throw e
            Torn.call(k, "user", "log", "&limit=100")
        }

    /** Item names, looked up one id at a time and cached, so the log shows "Xanax" instead of 206. */
    private fun names(k: String, rows: List<LogRow>?): Map<Int, String> {
        val out = HashMap<Int, String>()
        if (rows == null) return out
        var calls = 0
        for (id in rows.flatMap { it.items }.map { it.id }.filter { it > 0 }.toSet()) {
            val cached = st.str("item_$id", "")
            if (cached.isNotEmpty()) { out[id] = cached; continue }
            if (calls >= 8) continue
            calls++
            try {
                val j = Torn.call(k, "torn/$id", "items")
                val n = j.optJSONObject("items")?.optJSONObject(id.toString())?.optString("name") ?: ""
                if (n.isNotEmpty()) { st.put("item_$id", n); out[id] = n }
            } catch (e: Exception) {
                // The log still works without names, it shows the item number instead.
            }
        }
        return out
    }

    /** Area numbers are Torn-internal. 5 = Japan was confirmed by the owner; the rest are learned from flights (see learn). */
    private fun areas(rows: List<LogRow>?): Map<Int, String> {
        if (st.str("area_5", "").isEmpty()) st.put("area_5", "Japan")
        val out = HashMap<Int, String>()
        if (rows == null) return out
        for (a in rows.map { it.area }.filter { it > 0 }.toSet()) {
            val n = st.str("area_$a", "")
            if (n.isNotEmpty()) out[a] = n
        }
        return out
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

    private fun fetch(k: String, t0: Long): Snap {
        val sel = if (st.bool("sp", true)) "basic,travel,profile" else "basic,travel"
        val j = Torn.call(k, "user", sel)
        var lr: JSONObject? = null
        var denied = false
        if (st.bool("sl", true)) {
            try {
                lr = logCall(k)
            } catch (e: ApiError) {
                if (e.code == 16) denied = true else throw e
            }
        }
        val s = Torn.parse(j, lr, denied, t0)
        val tr = s.trip
        if (tr != null) {
            try { learn(k, tr) } catch (e: Exception) { }
        }
        return s.copy(names = names(k, s.log), areas = areas(s.log))
    }

    suspend fun refresh() {
        val k = ui.value.key
        if (k.isEmpty() || ui.value.setup) return
        if (!mu.tryLock()) return
        try {
            val t0 = System.currentTimeMillis()
            val snap = withContext(Dispatchers.IO) { fetch(k, t0) }
            val a = getApplication<Application>()
            val n = Alerts.plan(a, snap.trip, snap.trip?.let { Torn.plane(it) } ?: "", ui.value.mins)
            ui.update { it.copy(snap = snap, error = null, notif = Alerts.enabled(a), sched = n) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ui.update { it.copy(error = msgOf(e)) }
        } finally {
            mu.unlock()
        }
    }

    /** User-initiated refresh (pull down or the Refresh button). */
    fun kick() {
        viewModelScope.launch {
            ui.update { it.copy(pulling = true) }
            refresh()
            ui.update { it.copy(pulling = false) }
        }
    }

    fun verify(k: String, sp: Boolean, sl: Boolean) {
        if (!Regex("[A-Za-z0-9]{16}").matches(k)) {
            ui.update { it.copy(setupMsg = "A Torn key has 16 letters and digits.", setupErr = true) }
            return
        }
        viewModelScope.launch {
            ui.update { it.copy(verifying = true, setupMsg = null) }
            try {
                withContext(Dispatchers.IO) { Torn.call(k, "key", "info") }
                val old = st.str("key", "")
                st.put("key", k)
                st.put("sp", sp)
                st.put("sl", sl)
                ui.update {
                    it.copy(key = k, setup = false, verifying = false, snap = if (old == k) it.snap else null, error = null, setupMsg = null)
                }
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.update { it.copy(verifying = false, setupMsg = msgOf(e), setupErr = true) }
            }
        }
    }

    fun changeKey() = ui.update { it.copy(setup = true, setupMsg = null) }
    fun cancelSetup() { if (ui.value.key.isNotEmpty()) ui.update { it.copy(setup = false) } }

    fun toggleTct() { val v = !ui.value.tct; st.put("tct", v); ui.update { it.copy(tct = v) } }
    fun toggleMotion() { val v = !ui.value.motion; st.put("motion", v); ui.update { it.copy(motion = v) } }

    fun setMin(m: Int, on: Boolean) {
        val s = if (on) ui.value.mins + m else ui.value.mins - m
        st.put("mins", s.sorted().joinToString(","))
        ui.update { it.copy(mins = s) }
        replan()
    }

    /** Called after the notification permission result, and after the alert choices change. */
    fun onNotif() = replan()

    private fun replan() {
        val a = getApplication<Application>()
        val t = ui.value.snap?.trip
        val n = Alerts.plan(a, t, t?.let { Torn.plane(it) } ?: "", ui.value.mins)
        ui.update { it.copy(notif = Alerts.enabled(a), sched = n) }
    }

    fun test() = Alerts.test(getApplication<Application>())
}
