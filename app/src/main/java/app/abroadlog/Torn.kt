package app.abroadlog

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

class ApiError(val code: Int, message: String) : Exception(message)

/** arr = Torn server timestamp (s). arrMs = arrival on the device clock, counted from when the data was fetched. */
data class Trip(val dest: String, val method: String?, val dep: Long, val arr: Long, val arrMs: Long)
/** One line of an abroad buy/sell entry. Missing numbers are 0. */
data class LItem(val id: Int, val qty: Long, val each: Long, val total: Long)
data class LogRow(
    val title: String, val ts: Long, val items: List<LItem>, val total: Long,
    val area: Int, val place: String, val extra: String
)
data class Snap(
    val name: String, val id: Long, val level: Int, val state: String, val desc: String,
    val trip: Trip?, val life: Pair<Int, Int>?, val log: List<LogRow>?, val logDenied: Boolean, val at: Long,
    val names: Map<Int, String> = emptyMap(), val areas: Map<Int, String> = emptyMap()
)

private val FULL = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.UK)
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.UK)

fun fmt(ts: Long, tct: Boolean): String {
    val z: ZoneId = if (tct) ZoneOffset.UTC else ZoneId.systemDefault()
    return Instant.ofEpochSecond(ts).atZone(z).format(FULL) + (if (tct) " TCT" else "")
}

fun clock(ms: Long, tct: Boolean): String {
    val z: ZoneId = if (tct) ZoneOffset.UTC else ZoneId.systemDefault()
    return Instant.ofEpochMilli(ms).atZone(z).format(CLOCK) + (if (tct) " TCT" else " local")
}

fun money(n: Long): String = "\$" + String.format(Locale.US, "%,d", n)

fun dur(sec: Long): String {
    val s = sec.coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val x = s % 60
    return (if (h > 0) "$h:" else "") + m.toString().padStart(2, '0') + ":" + x.toString().padStart(2, '0')
}

object Torn {
    private val ERR = mapOf(
        2 to "Incorrect key.", 5 to "Too many requests. Wait a minute.",
        8 to "IP temporarily blocked by Torn.", 9 to "The Torn API is disabled right now.",
        16 to "Key access level is too low for this data.", 17 to "Torn backend error. Try again shortly."
    )

    /** One-way minutes on a Standard ticket. Torn lowered these by 30%, and the old values are kept too, so the estimate matches either. */
    private val BASE_NOW = mapOf(
        "Mexico" to 18, "Cayman Islands" to 25, "Canada" to 29, "Hawaii" to 94, "United Kingdom" to 111,
        "Argentina" to 117, "Switzerland" to 123, "Japan" to 158, "China" to 169, "UAE" to 190, "South Africa" to 208
    )
    private val BASE_OLD = mapOf(
        "Mexico" to 26, "Cayman Islands" to 35, "Canada" to 41, "Hawaii" to 134, "United Kingdom" to 159,
        "Argentina" to 167, "Switzerland" to 175, "Japan" to 225, "China" to 242, "UAE" to 271, "South Africa" to 297
    )
    private val PLANES = listOf("Standard" to 1.0, "Airstrip" to 0.7, "Private" to 0.5, "Business Class" to 0.3)
    private val ABROAD = Regex("abroad", RegexOption.IGNORE_CASE)

    fun call(key: String, base: String, sel: String, extra: String = ""): JSONObject {
        val c = URL("https://api.torn.com/$base/?selections=$sel$extra&key=${URLEncoder.encode(key, "UTF-8")}")
            .openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 15000
        val txt = try {
            val s = if (c.responseCode < 400) c.inputStream else c.errorStream
            (s ?: throw IOException("Empty reply from Torn.")).bufferedReader().readText()
        } finally {
            c.disconnect()
        }
        val j = try { JSONObject(txt) } catch (e: Exception) { throw ApiError(0, "Unexpected reply from Torn. Try again shortly.") }
        val er = j.optJSONObject("error")
        if (er != null) throw ApiError(er.optInt("code"), ERR[er.optInt("code")] ?: er.optString("error"))
        return j
    }

    /** Plane type: the API value when present, otherwise the closest match for the route (within 8%), marked as an estimate. */
    fun plane(t: Trip): String {
        t.method?.let { return it }
        val d = (t.arr - t.dep).toDouble()
        var best: String? = null
        var bestErr = 1.0
        for (tbl in listOf(BASE_NOW, BASE_OLD)) {
            val b = tbl[t.dest] ?: continue
            for ((name, mul) in PLANES) {
                val exp = b * 60 * mul
                val err = abs(d - exp) / exp
                if (err < bestErr) { bestErr = err; best = name }
            }
        }
        return if (best != null && bestErr < 0.08) "$best (est.)" else "Unknown"
    }

    private val K_ID = listOf("id", "item_id", "itemid", "item")
    private val K_QTY = listOf("qty", "quantity", "amount", "count")
    private val K_EACH = listOf("cost_each", "cost_per_item", "price_each", "unit_cost", "value_each", "cost_per", "each", "price")
    private val K_TOTAL = listOf("cost_total", "total_cost", "total_price", "total_value", "total", "cost", "spent")
    private val K_COUNTRY = listOf("country", "destination", "location", "country_name")
    private val K_AREA = listOf("area", "area_id")
    private val K_ITEMS = listOf("items", "item", "item_id", "itemid")
    private val KNOWN = (K_ID + K_QTY + K_EACH + K_TOTAL + K_COUNTRY + K_AREA + K_ITEMS).toSet()
    private val NUMCLEAN = Regex("[\\$,\\s]")

    private fun num(v: Any?): Long? = when (v) {
        is Number -> v.toLong()
        is String -> v.replace(NUMCLEAN, "").toDoubleOrNull()?.toLong()
        else -> null
    }

    private fun first(o: JSONObject?, keys: List<String>): Any? {
        if (o == null) return null
        for (k in keys) {
            if (o.has(k) && !o.isNull(k)) {
                val v = o.opt(k)
                if (v != "") return v
            }
        }
        return null
    }

    private class Tmp(val id: Long?, val q: Long?, val e: Long?, val t: Long?)

    /** Port of the userscript's tolerant item parser: items[] / item, qty / quantity, cost_each / cost_total. */
    private fun items(d: JSONObject?): List<LItem> {
        if (d == null) return emptyList()
        val raw = first(d, K_ITEMS)
        val topQ = num(first(d, K_QTY))
        val topE = num(first(d, K_EACH))
        val topT = num(first(d, K_TOTAL))
        val out = ArrayList<Tmp>()
        fun obj(o: JSONObject, hint: Long?) {
            out.add(Tmp(num(first(o, K_ID)) ?: hint, num(first(o, K_QTY)), num(first(o, K_EACH)), num(first(o, K_TOTAL))))
        }
        when (raw) {
            is JSONArray -> for (i in 0 until raw.length()) {
                val x = raw.opt(i)
                if (x is JSONObject) obj(x, null) else out.add(Tmp(num(x), null, null, null))
            }
            is JSONObject -> {
                if (first(raw, listOf("id", "item_id", "itemid")) != null) {
                    obj(raw, null)
                } else {
                    raw.keys().forEach { k ->
                        val v = raw.opt(k)
                        if (v is JSONObject) obj(v, num(k)) else out.add(Tmp(num(k), num(v), null, null))
                    }
                }
            }
            null -> {}
            else -> out.add(Tmp(num(raw), null, null, null))
        }
        val single = out.size == 1
        return out.map { x ->
            var q = x.q
            var e = x.e
            var t = x.t
            if (q == null) {
                if (single && topQ != null) q = topQ
                else if (single && topT != null && topE != null && topE != 0L) q = Math.round(topT.toDouble() / topE.toDouble())
            }
            if (e == null) {
                if (single && topE != null) e = topE
                else if (t != null && q != null && q != 0L) e = t / q
                else if (single && topT != null && q != null && q != 0L) e = topT / q
            }
            if (t == null) {
                if (single && topT != null) t = topT
                else if (e != null && q != null) t = e * q
            }
            LItem((x.id ?: 0L).toInt(), q ?: 0L, e ?: 0L, t ?: 0L)
        }
    }

    /** Fields the row does not show in its own columns, so nothing from Torn is silently dropped. */
    private fun extra(d: JSONObject?): String {
        if (d == null) return ""
        return d.keys().asSequence().filter { it !in KNOWN }.take(3).joinToString("  ") { k -> "$k: ${d.opt(k)}" }
    }

    private fun row(e: JSONObject): LogRow {
        val d = e.optJSONObject("data")
        val its = items(d)
        val total = num(first(d, K_TOTAL)) ?: its.sumOf { it.total }
        val aRaw = first(d, K_AREA)
        val area: Int = when (aRaw) {
            is Number -> aRaw.toInt()
            is String -> aRaw.trim().toIntOrNull() ?: 0
            else -> 0
        }
        val cRaw = first(d, K_COUNTRY)
        var place = ""
        if (cRaw is String && cRaw.trim().toDoubleOrNull() == null) place = cRaw.trim()
        else if (aRaw is String && aRaw.trim().toDoubleOrNull() == null)
            place = aRaw.replace(Regex("^\\s*in\\s+(the\\s+)?", RegexOption.IGNORE_CASE), "").trim()
        return LogRow(e.optString("title"), e.optLong("timestamp"), its, total, area, place, extra(d))
    }

    /** Reads both flat and nested (basic/profile) layouts, so either shape of Torn reply works. */
    fun parse(j: JSONObject, lr: JSONObject?, denied: Boolean, t0: Long): Snap {
        val b = j.optJSONObject("basic") ?: j
        val p = j.optJSONObject("profile") ?: j
        val s = b.optJSONObject("status") ?: j.optJSONObject("status")
        val tr = j.optJSONObject("travel")
        val left = tr?.optLong("time_left") ?: 0L
        val trip = if (tr != null && left > 0 && tr.optLong("timestamp") > 0)
            Trip(
                tr.optString("destination"), tr.optString("method").takeIf { it.isNotEmpty() },
                tr.optLong("departed"), tr.optLong("timestamp"), t0 + left * 1000
            ) else null
        val rows: List<LogRow>? = if (lr == null) null else {
            val lg = lr.optJSONObject("log")
            if (lg == null) emptyList() else lg.keys().asSequence()
                .mapNotNull { lg.optJSONObject(it) }
                .filter { ABROAD.containsMatchIn(it.optString("title")) }
                .sortedByDescending { it.optLong("timestamp") }
                .take(40)
                .map { row(it) }
                .toList()
        }
        val life = p.optJSONObject("life")?.let { it.optInt("current") to it.optInt("maximum") }
        return Snap(
            b.optString("name"), b.optLong("player_id"), b.optInt("level"),
            s?.optString("state") ?: "", s?.optString("description") ?: "",
            trip, life, if (denied) null else rows, denied, t0
        )
    }
}
