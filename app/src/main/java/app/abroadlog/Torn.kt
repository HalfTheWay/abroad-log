package app.abroadlog

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

class ApiError(val code: Int, message: String) : Exception(message)

/** arr = Torn server timestamp (s). arrMs = arrival on the device clock, counted from when the data was fetched. */
data class Trip(val dest: String, val method: String?, val dep: Long, val arr: Long, val arrMs: Long)
data class LItem(val id: Int, val qty: Long, val each: Long, val total: Long)
data class LogRow(
    val id: String, val kind: Char, val ts: Long, val items: List<LItem>, val total: Long,
    val area: Int, val place: String, val extra: String
)
data class Dep(val ts: Long, val origin: Int, val dest: Int, val dur: Long, val method: String = "")
data class ItemInfo(val name: String, val market: Long, val at: Long)
class Parsed(val rows: List<LogRow>, val deps: List<Dep>)
data class Snap(
    val name: String, val id: Long, val level: Int, val state: String, val desc: String,
    val trip: Trip?, val life: Pair<Int, Int>?, val at: Long
)

class ItemSum(val id: Int) { var bq = 0L; var bt = 0L; var bn = 0; var sq = 0L; var st = 0L; var sn = 0 }
class Sum(
    val spent: Long, val sold: Long, val bq: Long, val sq: Long, val bTx: Int, val sTx: Int, val items: List<ItemSum>
)

/** What the History and Summary tabs show. "kind" is a (all), b (buys) or s (sells). */
data class Filt(
    val period: String = "7", val from: String = "", val to: String = "", val kind: Char = 'a', val itemF: Int = 0,
    val country: String = "", val plane: String = ""
)

/** Where a transaction happened and which plane flew there. Empty when unknown. */
data class Tag(val country: String, val plane: String)

fun planeName(d: Dep, country: String): String {
    val guess = Torn.plane(Trip(country, null, d.ts, d.ts + d.dur, 0L)).removeSuffix(" (est.)")
    return when (d.method) {
        "standard" -> "Standard"
        "business" -> "Business Class"
        "personal" -> if (guess.startsWith("Airstrip") || guess.startsWith("Private")) guess else "Airstrip or Private"
        else -> if (guess == "Unknown") "" else guess
    }
}

fun filterRows(rows: List<LogRow>, f: Filt, tct: Boolean, tags: Map<String, Tag>): List<LogRow> {
    val b = bounds(f.period, f.from, f.to, tct, System.currentTimeMillis() / 1000)
    return rows.filter { r ->
        r.ts >= b.first && r.ts < b.second &&
            (f.kind == 'a' || r.kind == f.kind) &&
            (f.itemF == 0 || r.items.any { it.id == f.itemF }) &&
            (f.country.isEmpty() || tags[r.id]?.country == f.country) &&
            (f.plane.isEmpty() || tags[r.id]?.plane == f.plane)
    }
}

fun filtText(f: Filt, items: Map<Int, ItemInfo>): String {
    val p = when (f.period) {
        "today" -> "Today"
        "yest" -> "Yesterday"
        "7" -> "Last 7 days"
        "30" -> "Last 30 days"
        "all" -> "All time"
        else -> (if (f.from.isNotBlank()) f.from else "the start") + " to " + (if (f.to.isNotBlank()) f.to else "today")
    }
    val k = when (f.kind) { 'b' -> "Purchases only"; 's' -> "Sales only"; else -> "Buys and sells" }
    val i = if (f.itemF == 0) "all items" else (items[f.itemF]?.name ?: "Item #${f.itemF}")
    // The space before a dot does not break, so a wrapped line never starts with one. Country and plane get their own line.
    val dot = "\u00A0\u00A0·  "
    val trip = listOf(f.country, f.plane).filter { it.isNotEmpty() }.joinToString(dot)
    return "$p$dot$k$dot$i" + (if (trip.isEmpty()) "" else "\n$trip")
}

/** Follows the phone's 12 or 24 hour setting (set from MainActivity). TCT is always 24 hours, as on Torn itself. */
object TimeFmt { @Volatile var h12: Boolean = false }

private val FULL24 = DateTimeFormatter.ofPattern("dd MMM HH:mm", Locale.US)
private val FULL12 = DateTimeFormatter.ofPattern("dd MMM h:mm a", Locale.US)
private val CLOCK24 = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)
private val CLOCK12 = DateTimeFormatter.ofPattern("h:mm:ss a", Locale.US)
private val DAYF = DateTimeFormatter.ofPattern("EEE, dd MMM yyyy", Locale.US)

private fun zone(tct: Boolean): ZoneId = if (tct) ZoneOffset.UTC else ZoneId.systemDefault()

fun fmt(ts: Long, tct: Boolean): String {
    val f = if (!tct && TimeFmt.h12) FULL12 else FULL24
    return Instant.ofEpochSecond(ts).atZone(zone(tct)).format(f) + (if (tct) " TCT" else "")
}

/** 24 hours: "13:36:53 local". 12 hours: "1:36:53 PM" (AM/PM already says it is local time, so the word is dropped). */
fun clock(ms: Long, tct: Boolean): String {
    val at = Instant.ofEpochMilli(ms).atZone(zone(tct))
    return if (tct) at.format(CLOCK24) + " TCT"
    else if (TimeFmt.h12) at.format(CLOCK12)
    else at.format(CLOCK24) + " local"
}

fun dayKey(ts: Long, tct: Boolean): String = Instant.ofEpochSecond(ts).atZone(zone(tct)).toLocalDate().toString()
fun dayLabel(ts: Long, tct: Boolean): String = Instant.ofEpochSecond(ts).atZone(zone(tct)).format(DAYF)

fun money(n: Long): String = "\$" + String.format(Locale.US, "%,d", n)

fun dur(sec: Long): String {
    val s = sec.coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    val x = s % 60
    return (if (h > 0) "$h:" else "") + m.toString().padStart(2, '0') + ":" + x.toString().padStart(2, '0')
}

/** Period filter as [min, max) in epoch seconds. Days follow TCT or the device zone. */
fun bounds(p: String, from: String, to: String, tct: Boolean, now: Long): Pair<Long, Long> {
    val z = zone(tct)
    val today = Instant.ofEpochSecond(now).atZone(z).toLocalDate()
    fun s(d: LocalDate): Long = d.atStartOfDay(z).toEpochSecond()
    return when (p) {
        "today" -> s(today) to Long.MAX_VALUE
        "yest" -> s(today.minusDays(1)) to s(today)
        "7" -> s(today.minusDays(6)) to Long.MAX_VALUE
        "30" -> s(today.minusDays(29)) to Long.MAX_VALUE
        "custom" -> {
            var a: LocalDate? = try { LocalDate.parse(from.trim()) } catch (e: Exception) { null }
            var b: LocalDate? = try { LocalDate.parse(to.trim()) } catch (e: Exception) { null }
            if (a != null && b != null && a.isAfter(b)) { val t = a; a = b; b = t }
            val lo = if (a != null) s(a) else 0L
            val hi = if (b != null) s(b.plusDays(1)) else Long.MAX_VALUE
            lo to hi
        }
        else -> 0L to Long.MAX_VALUE
    }
}

fun summarize(rows: List<LogRow>): Sum {
    var spent = 0L; var sold = 0L; var bq = 0L; var sq = 0L; var bTx = 0; var sTx = 0
    val by = LinkedHashMap<Int, ItemSum>()
    for (r in rows) {
        val sell = r.kind == 's'
        if (sell) { sTx++; sold += r.total } else { bTx++; spent += r.total }
        for (x in r.items) {
            val a = by.getOrPut(x.id) { ItemSum(x.id) }
            if (sell) { a.sn++; a.sq += x.qty; a.st += x.total; sq += x.qty }
            else { a.bn++; a.bq += x.qty; a.bt += x.total; bq += x.qty }
        }
    }
    return Sum(spent, sold, bq, sq, bTx, sTx, by.values.sortedByDescending { it.bt + it.st })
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

    fun call(key: String, base: String, sel: String, extra: String = ""): JSONObject {
        val c = URL("https://api.torn.com/$base/?selections=$sel$extra&key=${URLEncoder.encode(key, "UTF-8")}")
            .openConnection() as HttpURLConnection
        c.connectTimeout = 15000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AbroadLog/2.1")
        c.setRequestProperty("Accept", "application/json")
        val reply = try {
            val rc = c.responseCode
            val s = if (rc < 400) c.inputStream else c.errorStream
            rc to (s ?: throw IOException("Empty reply from Torn.")).bufferedReader().readText()
        } finally {
            c.disconnect()
        }
        val code = reply.first
        val txt = reply.second
        val body = txt.trim().removePrefix("\uFEFF")
        val j = try {
            JSONObject(body)
        } catch (e: Exception) {
            val head = body.replace(Regex("\\s+"), " ").take(80)
            throw ApiError(0, "Unexpected reply from Torn (HTTP $code): " + (if (head.isEmpty()) "empty reply" else head))
        }
        val er = j.optJSONObject("error")
        if (er != null) throw ApiError(er.optInt("code"), ERR[er.optInt("code")] ?: er.optString("error"))
        return j
    }

    /** Names and market values for many items in one request, which is more reliable than one request per item. */
    fun catalog(k: String, ids: Set<Int>): Map<Int, ItemInfo> {
        val o = call(k, "torn", "items").optJSONObject("items") ?: return emptyMap()
        val out = HashMap<Int, ItemInfo>()
        val now = System.currentTimeMillis()
        for (id in ids) {
            val e = o.optJSONObject(id.toString()) ?: continue
            val n = e.optString("name")
            if (n.isEmpty()) continue
            var m = e.optLong("market_value")
            if (m == 0L) m = e.optJSONObject("value")?.optLong("market_price") ?: 0L
            out[id] = ItemInfo(n, m, now)
        }
        return out
    }

    /** Name and market value of one item. */
    fun item(k: String, id: Int): ItemInfo? {
        val o = call(k, "torn/$id", "items").optJSONObject("items")?.optJSONObject(id.toString()) ?: return null
        val n = o.optString("name")
        if (n.isEmpty()) return null
        var m = o.optLong("market_value")
        if (m == 0L) m = o.optJSONObject("value")?.optLong("market_price") ?: 0L
        return ItemInfo(n, m, System.currentTimeMillis())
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

    private fun row(id: String, e: JSONObject, kind: Char): LogRow {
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
        return LogRow(id, kind, e.optLong("timestamp"), its, total, area, place, extra(d))
    }

    /** Reads a log reply: abroad buy (4201), abroad sell (4211) and Travel depart (6000, used to group purchases per flight). */
    fun logs(lr: JSONObject): Parsed {
        val lg = lr.optJSONObject("log") ?: return Parsed(emptyList(), emptyList())
        val rows = ArrayList<LogRow>()
        val deps = ArrayList<Dep>()
        for (k in lg.keys()) {
            val e = lg.optJSONObject(k) ?: continue
            when (e.optInt("log")) {
                6000 -> {
                    val d = e.optJSONObject("data") ?: continue
                    deps.add(Dep(e.optLong("timestamp"), d.optInt("origin"), d.optInt("destination"), d.optLong("duration"), d.optString("travel_method")))
                }
                4201 -> rows.add(row(k, e, 'b'))
                4211 -> rows.add(row(k, e, 's'))
            }
        }
        return Parsed(rows, deps)
    }

    /** Reads both flat and nested (basic/profile) layouts, so either shape of Torn reply works. */
    fun parse(j: JSONObject, t0: Long): Snap {
        val b = j.optJSONObject("basic") ?: j
        val p = j.optJSONObject("profile") ?: j
        val s = b.optJSONObject("status") ?: j.optJSONObject("status")
        val tr = j.optJSONObject("travel")
        val left = tr?.optLong("time_left") ?: 0L
        val arrAbs = tr?.optLong("timestamp") ?: 0L
        // Torn can answer from a cache, and then time_left is already several seconds old (it jumped back up on every refresh).
        // The landing time itself does not age, so it is used whenever it is present.
        val arrMs = if (arrAbs > 0) arrAbs * 1000 else t0 + left * 1000
        val trip = if (tr != null && (arrAbs > 0 || left > 0) && arrMs > t0)
            Trip(
                tr.optString("destination"), tr.optString("method").takeIf { it.isNotEmpty() },
                tr.optLong("departed"), if (arrAbs > 0) arrAbs else arrMs / 1000, arrMs
            ) else null
        val life = p.optJSONObject("life")?.let { it.optInt("current") to it.optInt("maximum") }
        return Snap(
            b.optString("name"), b.optLong("player_id"), b.optInt("level"),
            s?.optString("state") ?: "", s?.optString("description") ?: "", trip, life, t0
        )
    }
}
