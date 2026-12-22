package app.abroadlog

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
data class LogRow(
    val title: String, val ts: Long, val item: Int, val qty: Long, val each: Long, val total: Long,
    val area: Int, val extra: String
)
data class Snap(
    val name: String, val id: Long, val level: Int, val state: String, val desc: String,
    val trip: Trip?, val life: Pair<Int, Int>?, val log: List<LogRow>?, val logDenied: Boolean, val at: Long,
    val names: Map<Int, String> = emptyMap()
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

    /** One-way minutes on a Standard ticket (current Torn times, 30% below the old ones). */
    private val BASE = mapOf(
        "Mexico" to 18, "Cayman Islands" to 25, "Canada" to 29, "Hawaii" to 94, "United Kingdom" to 111,
        "Argentina" to 117, "Switzerland" to 123, "Japan" to 158, "China" to 169, "UAE" to 190, "South Africa" to 208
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

    /** Plane type: the API value when present, otherwise the closest match for the route, marked as an estimate. */
    fun plane(t: Trip): String {
        t.method?.let { return it }
        val d = t.arr - t.dep
        val b = BASE[t.dest] ?: return "Unknown"
        val best = PLANES.minByOrNull { abs(d - b * 60 * it.second) } ?: return "Unknown"
        return if (abs(d - b * 60 * best.second) < 90) best.first + " (est.)" else "Unknown"
    }

    private val KNOWN = setOf("item", "quantity", "cost_each", "cost_total", "area")

    /** Fields the log row does not show in its own columns, so nothing from Torn is silently dropped. */
    private fun extra(d: JSONObject?): String {
        if (d == null) return ""
        return d.keys().asSequence().filter { it !in KNOWN }.take(3).joinToString("  ") { k -> "$k: ${d.opt(k)}" }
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
                .map {
                    val d = it.optJSONObject("data")
                    val q = d?.optLong("quantity") ?: 0L
                    val each = d?.optLong("cost_each") ?: 0L
                    val tot = d?.optLong("cost_total") ?: 0L
                    LogRow(
                        it.optString("title"), it.optLong("timestamp"), d?.optInt("item") ?: 0, q, each,
                        if (tot == 0L) each * q else tot, d?.optInt("area") ?: 0, extra(d)
                    )
                }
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
