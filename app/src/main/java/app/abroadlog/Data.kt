package app.abroadlog

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The API key is encrypted with a key that never leaves the Android Keystore. */
object Secret {
    private const val ALIAS = "abl_key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore")
        ks.load(null)
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val g = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        g.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return g.generateKey()
    }

    fun enc(s: String): String {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key())
        val ct = c.doFinal(s.toByteArray())
        return Base64.encodeToString(c.iv + ct, Base64.NO_WRAP)
    }

    fun dec(s: String): String? = try {
        val b = Base64.decode(s, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12))
        String(c.doFinal(b, 12, b.size - 12))
    } catch (e: Exception) {
        null
    }
}

class Store(c: Context) {
    private val p = c.getSharedPreferences("abroad", Context.MODE_PRIVATE)
    fun str(k: String, d: String): String = p.getString(k, d) ?: d
    fun bool(k: String, d: Boolean): Boolean = p.getBoolean(k, d)
    fun lng(k: String, d: Long): Long = p.getLong(k, d)
    fun remove(k: String) { p.edit().remove(k).apply() }

    fun put(k: String, v: Any) {
        val e = p.edit()
        when (v) {
            is String -> e.putString(k, v)
            is Boolean -> e.putBoolean(k, v)
            is Long -> e.putLong(k, v)
            is Int -> e.putLong(k, v.toLong())
            else -> {}
        }
        e.apply()
    }

    /** Reads the key, moving an old plain-text key into encrypted storage the first time. */
    fun key(): String {
        val e = str("key_enc", "")
        if (e.isNotEmpty()) {
            val d = Secret.dec(e)
            if (d != null) return d
        }
        val old = str("key", "")
        if (old.isNotEmpty()) {
            setKey(old)
            return old
        }
        return ""
    }

    fun setKey(k: String) {
        try {
            put("key_enc", Secret.enc(k))
            remove("key")
        } catch (e: Exception) {
            put("key", k)   // devices with a broken Keystore keep working, unencrypted
        }
    }

    fun mins(): Set<Int> = str("mins", "10,1,0").split(",").mapNotNull { it.toIntOrNull() }.toSet()
    fun setMins(s: Set<Int>) { put("mins", s.sorted().joinToString(",")) }
}

/** Pauses automatic requests after Torn rejects the key, so the IP does not get blocked for repeated key errors. */
object Halt {
    private val SECS = mapOf(
        2 to 31_536_000L, 8 to 600L, 9 to 300L, 13 to 600L, 14 to 3600L, 16 to 3600L, 18 to 60L, 24 to 300L
    )

    fun set(st: Store, code: Int) {
        val s = SECS[code] ?: return
        st.put("halt_code", code.toLong())
        st.put("halt_until", System.currentTimeMillis() + s * 1000)
    }

    /** Lifts a pause that may be over by now. A wrong key (2) and an IP block (8) stay. */
    fun wake(st: Store) {
        val c = st.lng("halt_code", 0).toInt()
        if (c != 2 && c != 8) clear(st)
    }

    fun clear(st: Store) { st.remove("halt_until"); st.remove("halt_code") }
    fun active(st: Store): Boolean = st.lng("halt_until", 0) > System.currentTimeMillis()

    fun text(st: Store): String = when (val c = st.lng("halt_code", 0).toInt()) {
        2 -> "Torn rejected the API key, so auto-refresh is paused. Change the key in Settings."
        18 -> "The API key is paused in Torn. Unpause it and the app picks it up within a minute."
        16 -> "The key does not have enough access, so auto-refresh is paused. Make a new key."
        else -> "Torn is refusing requests for now (code $c), so auto-refresh is paused. It resumes by itself later."
    }
}

/** One stay abroad: from landing (departure + duration) until the next departure. */
data class Visit(val key: Long, val start: Long, val end: Long, val dest: Int)

fun tripAt(v: List<Visit>, t: Long): Visit? {
    var lo = 0
    var hi = v.size - 1
    var f = -1
    while (lo <= hi) {
        val mid = (lo + hi) ushr 1
        if (v[mid].start - 2 <= t) { f = mid; lo = mid + 1 } else hi = mid - 1
    }
    if (f < 0) return null
    return if (t <= v[f].end) v[f] else null
}

/** All abroad buys and sells kept on the phone, newest first, plus the flights used to group them. */
class History(c: Context) {
    private val file = File(c.filesDir, "history.json")
    var rows: List<LogRow> = emptyList(); private set
    var deps: List<Dep> = emptyList(); private set
    var visits: List<Visit> = emptyList(); private set

    companion object {
        fun pack(r: LogRow): JSONObject {
            val it = JSONArray()
            for (x in r.items) it.put(JSONArray().put(x.id).put(x.qty).put(x.each).put(x.total))
            return JSONObject().put("id", r.id).put("k", r.kind.toString()).put("t", r.ts).put("tt", r.total)
                .put("a", r.area).put("p", r.place).put("x", r.extra).put("it", it)
        }

        fun unpack(o: JSONObject?): LogRow? {
            if (o == null) return null
            val id = o.optString("id")
            if (id.isEmpty()) return null
            val a = o.optJSONArray("it")
            val its = ArrayList<LItem>()
            if (a != null) {
                for (i in 0 until a.length()) {
                    val x = a.optJSONArray(i) ?: continue
                    its.add(LItem(x.optInt(0), x.optLong(1), x.optLong(2), x.optLong(3)))
                }
            }
            return LogRow(
                id, if (o.optString("k") == "s") 's' else 'b', o.optLong("t"), its, o.optLong("tt"),
                o.optInt("a"), o.optString("p"), o.optString("x")
            )
        }

        fun packDep(d: Dep): JSONArray = JSONArray().put(d.ts).put(d.origin).put(d.dest).put(d.dur).put(d.method)

        fun unpackDep(a: JSONArray?): Dep? =
            if (a == null || a.length() < 4) null else Dep(a.optLong(0), a.optInt(1), a.optInt(2), a.optLong(3), a.optString(4))
    }

    private fun rebuild() {
        val out = ArrayList<Visit>()
        for (i in deps.indices) {
            val d = deps[i]
            if (d.origin == 1 && d.dest > 1 && d.dur > 0) {
                val end = if (i + 1 < deps.size) deps[i + 1].ts + 5 else Long.MAX_VALUE
                out.add(Visit(d.ts, d.ts + d.dur, end, d.dest))
            }
        }
        visits = out
    }

    @Synchronized
    fun load() {
        try {
            if (!file.exists()) return
            val j = JSONObject(file.readText())
            val ra = j.optJSONArray("rows")
            val da = j.optJSONArray("deps")
            val r = ArrayList<LogRow>()
            if (ra != null) for (i in 0 until ra.length()) unpack(ra.optJSONObject(i))?.let { r.add(it) }
            val d = ArrayList<Dep>()
            if (da != null) for (i in 0 until da.length()) unpackDep(da.optJSONArray(i))?.let { d.add(it) }
            rows = r.sortedByDescending { it.ts }
            deps = d.sortedBy { it.ts }
            rebuild()
        } catch (e: Exception) {
            // A damaged file is ignored; a full sync rebuilds it.
        }
    }

    /** Adds what is new and returns how many log rows were new. */
    @Synchronized
    fun merge(newRows: List<LogRow>, newDeps: List<Dep>): Int {
        val m = LinkedHashMap<String, LogRow>()
        for (r in rows) m[r.id] = r
        var added = 0
        for (r in newRows) { if (!m.containsKey(r.id)) added++; m[r.id] = r }
        rows = m.values.sortedByDescending { it.ts }
        val dm = HashMap<Long, Dep>()
        for (d in deps) dm[d.ts] = d
        var depAdded = 0
        for (d in newDeps) { if (!dm.containsKey(d.ts)) depAdded++; dm[d.ts] = d }
        deps = dm.values.sortedBy { it.ts }
        rebuild()
        if (added > 0 || depAdded > 0) save()
        return added
    }

    @Synchronized
    fun save() {
        val ra = JSONArray()
        for (r in rows) ra.put(pack(r))
        val da = JSONArray()
        for (d in deps) da.put(packDep(d))
        val tmp = File(file.path + ".tmp")
        tmp.writeText(JSONObject().put("v", 1).put("rows", ra).put("deps", da).toString())
        tmp.renameTo(file)
    }

    @Synchronized
    fun clear() {
        rows = emptyList(); deps = emptyList(); visits = emptyList()
        file.delete()
    }
}
