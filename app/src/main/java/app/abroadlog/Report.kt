package app.abroadlog

import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val CT = """<?xml version="1.0" encoding="UTF-8"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>"""
private const val RELS = """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"""
private const val BOOK = """<?xml version="1.0" encoding="UTF-8"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Travel report" sheetId="1" r:id="rId1"/></sheets></workbook>"""
private const val BOOKRELS = """<?xml version="1.0" encoding="UTF-8"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"""

// Styles: 1 block title, 2 label, 3 text, 4 blue number, 5 blue money, 6 orange money, 7 green money, 8 column header, 9 blue text.
private const val STYLES = """<?xml version="1.0" encoding="UTF-8"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><numFmts count="1"><numFmt numFmtId="164" formatCode="&quot;$&quot;#,##0"/></numFmts><fonts count="7"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="14"/><name val="Calibri"/></font><font><sz val="9"/><color rgb="FF777777"/><name val="Calibri"/></font><font><b/><sz val="12"/><color rgb="FF1F7A8C"/><name val="Calibri"/></font><font><b/><sz val="12"/><color rgb="FFC8741A"/><name val="Calibri"/></font><font><b/><sz val="12"/><color rgb="FF3A7D34"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FFE8EEF0"/><bgColor indexed="64"/></patternFill></fill></fills><borders count="2"><border/><border><bottom style="thin"><color rgb="FF9BB8C0"/></bottom></border></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="10"><xf/><xf fontId="1" fillId="2" borderId="1" applyFont="1" applyFill="1" applyBorder="1"/><xf fontId="2" applyFont="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf applyAlignment="1"><alignment horizontal="left"/></xf><xf fontId="3" numFmtId="3" applyFont="1" applyNumberFormat="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf fontId="3" numFmtId="164" applyFont="1" applyNumberFormat="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf fontId="4" numFmtId="164" applyFont="1" applyNumberFormat="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf fontId="5" numFmtId="164" applyFont="1" applyNumberFormat="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf fontId="6" borderId="1" applyFont="1" applyBorder="1" applyAlignment="1"><alignment horizontal="center"/></xf><xf fontId="3" applyFont="1" applyAlignment="1"><alignment horizontal="center"/></xf></cellXfs></styleSheet>"""

private class Cell(val v: Any?, val style: Int)

private class Sheet {
    private val rows = StringBuilder()
    private val merges = ArrayList<String>()
    private var n = 0

    fun row(vararg cells: Cell) {
        n++
        rows.append("<row r=\"$n\">")
        cells.forEachIndexed { i, c ->
            val ref = "${'A' + i}$n"
            when (val v = c.v) {
                null -> rows.append("<c r=\"$ref\" s=\"${c.style}\"/>")
                is Number -> rows.append("<c r=\"$ref\" s=\"${c.style}\"><v>$v</v></c>")
                else -> rows.append("<c r=\"$ref\" s=\"${c.style}\" t=\"inlineStr\"><is><t>${esc(v.toString())}</t></is></c>")
            }
        }
        rows.append("</row>")
    }

    fun title(t: String) {
        row(Cell(t, 1), Cell(null, 1), Cell(null, 1), Cell(null, 1), Cell(null, 1))
        merges.add("A$n:E$n")
    }

    fun gap() { row() }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

    fun xml(): String =
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">" +
            "<cols><col min=\"1\" max=\"1\" width=\"28\" customWidth=\"1\"/><col min=\"2\" max=\"4\" width=\"20\" customWidth=\"1\"/>" +
            "<col min=\"5\" max=\"5\" width=\"16\" customWidth=\"1\"/></cols><sheetData>" + rows + "</sheetData>" +
            (if (merges.isEmpty()) "" else "<mergeCells count=\"${merges.size}\">" +
                merges.joinToString("") { "<mergeCell ref=\"$it\"/>" } + "</mergeCells>") + "</worksheet>"
}

private fun span(sec: Long): String {
    val d = sec / 86400
    val h = sec % 86400 / 3600
    val m = sec % 3600 / 60
    return (if (d > 0) "${d}d, " else "") + "${h}h, ${m}m"
}

private fun per(a: Long, b: Long): Long = if (b > 0) a / b else 0L

private val ALL_COUNTRIES = listOf(
    "Mexico", "Cayman Islands", "Canada", "Hawaii", "United Kingdom", "Argentina",
    "Switzerland", "Japan", "China", "UAE", "South Africa"
)

private class Flight(val country: String, val day: String, val seconds: Long, val plane: String)
private class Line { var qty = 0L; var cost = 0L }

/** A travel report laid out like torn.report, for the period and items chosen in the filter. Profit uses today's market value. */
fun writeReport(out: OutputStream, v: UI, deps: List<Dep>) {
    val range = bounds(v.filt.period, v.filt.from, v.filt.to, v.tct, System.currentTimeMillis() / 1000)
    fun areaName(a: Int) = v.areas[a] ?: "Area $a"
    val flights = ArrayList<Flight>()
    deps.forEachIndexed { i, d ->
        if (d.origin == 1 && d.dest > 1 && d.dur > 0 && d.ts >= range.first && d.ts < range.second) {
            val back = deps.getOrNull(i + 1)?.takeIf { it.origin == d.dest }?.dur ?: 0L
            val name = areaName(d.dest)
            val guess = Torn.plane(Trip(name, null, d.ts, d.ts + d.dur, 0L))
            val plane = when (d.method) {
                "standard" -> "Standard"
                "business" -> "Business Class"
                "personal" -> if (guess.startsWith("Airstrip") || guess.startsWith("Private")) guess else "Airstrip or Private"
                else -> guess
            }
            flights.add(Flight(name, dayKey(d.ts, v.tct), d.dur + back, plane))
        }
    }
    val buys = LinkedHashMap<String, LinkedHashMap<Int, Line>>()
    val sales = HashMap<String, Long>()
    for (r in v.view.rows) {
        val visit = tripAt(v.visits, r.ts)
        val name = if (visit != null) areaName(visit.dest) else if (r.area > 0) areaName(r.area) else r.place.ifBlank { "Unknown" }
        if (r.kind == 's') { sales[name] = (sales[name] ?: 0L) + r.total; continue }
        val byItem = buys.getOrPut(name) { LinkedHashMap() }
        for (x in r.items) {
            val l = byItem.getOrPut(x.id) { Line() }
            l.qty += x.qty
            l.cost += x.total
        }
    }
    // Profit is what the goods are worth on the market minus what they cost. Items without a market value count as zero profit.
    fun profit(id: Int, l: Line): Long {
        val m = v.items[id]?.market ?: 0L
        return if (m > 0) m * l.qty - l.cost else 0L
    }

    val s = Sheet()
    fun stats(fl: List<Flight>, lines: List<Pair<Int, Line>>) {
        val spent = lines.sumOf { it.second.cost }
        val gain = lines.sumOf { profit(it.first, it.second) }
        val qty = lines.sumOf { it.second.qty }
        val secs = fl.sumOf { it.seconds }
        s.row(Cell(fl.size, 4), Cell(span(secs), 9))
        s.row(Cell("Trips", 2), Cell("Total flight time", 2))
        s.row(Cell(per(gain, fl.size.toLong()), 5), Cell(spent, 6), Cell(per(gain, secs / 60), 5))
        s.row(Cell("/ trip", 2), Cell("Spent", 2), Cell("/ minute", 2))
        s.row(Cell(qty, 4), Cell(gain, 7), Cell(per(gain, qty), 5))
        s.row(Cell("Items", 2), Cell("Profit", 2), Cell("/ item", 2))
    }

    val everything = buys.values.flatMap { m -> m.entries.map { it.key to it.value } }
    s.title("Travel Overall")
    s.row(Cell(filtText(v.filt, v.items), 3))
    stats(flights, everything)
    val days = flights.map { it.day }.distinct().size
    s.row(Cell(days, 4), Cell(per(everything.sumOf { profit(it.first, it.second) }, days.toLong()), 5))
    s.row(Cell("Days flown", 2), Cell("/ day flown", 2))
    s.gap()

    s.title("Trips by flight type")
    s.row(Cell("Flight type", 8), Cell("Country", 8), Cell("Trips", 8))
    flights.groupBy { it.plane to it.country }.toList().sortedByDescending { it.second.size }.forEach { (k, list) ->
        s.row(Cell(k.first, 3), Cell(k.second, 3), Cell(list.size, 4))
    }
    s.gap()

    val names = (flights.map { it.country } + buys.keys + sales.keys).distinct()
    for (name in names) {
        val lines = buys[name]?.entries?.map { it.key to it.value } ?: emptyList()
        s.title(name)
        stats(flights.filter { it.country == name }, lines)
        if (lines.isNotEmpty()) {
            s.row(Cell("Item", 8), Cell("Qty", 8), Cell("Cost", 8), Cell("Profit", 8), Cell("Profit / unit", 8))
            for ((id, l) in lines.sortedByDescending { it.second.cost }) {
                val g = profit(id, l)
                s.row(
                    Cell(v.items[id]?.name ?: "Item #$id", 3), Cell(l.qty, 4), Cell(l.cost, 6),
                    Cell(g, 7), Cell(per(g, l.qty), 7)
                )
            }
        }
        sales[name]?.let { s.row(Cell("Sold abroad", 3), Cell(it, 7)) }
        s.gap()
    }
    ALL_COUNTRIES.filter { it !in names && !(it == "UAE" && "United Arab Emirates" in names) }
        .forEach { s.row(Cell("No $it flights", 3)) }

    ZipOutputStream(out).use { z ->
        listOf(
            "[Content_Types].xml" to CT, "_rels/.rels" to RELS, "xl/workbook.xml" to BOOK,
            "xl/_rels/workbook.xml.rels" to BOOKRELS, "xl/styles.xml" to STYLES, "xl/worksheets/sheet1.xml" to s.xml()
        ).forEach { (name, text) ->
            z.putNextEntry(ZipEntry(name))
            z.write(text.toByteArray())
            z.closeEntry()
        }
    }
}
