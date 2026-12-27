package mii

/** What an Excel file is called where files are sent. */
const val EXCEL = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"

/** One cell of a [Workbook]. Amounts and times are real numbers there, so that Excel can add them up and sort them. */
sealed interface Cell {
    data class Text(val text: String) : Cell
    data class Bold(val text: String) : Cell
    data class Quiet(val text: String) : Cell
    data class Title(val text: String) : Cell
    data class Head(val text: String, val right: Boolean) : Cell
    data class Count(val n: Int) : Cell
    data class Amount(val sum: Money, val bold: Boolean = false) : Cell

    /** A date as "2026-12-25" and a time as "10:00:00". */
    data class Moment(val date: String, val time: String) : Cell
    data object Empty : Cell
}

/** Writes an Excel file (.xlsx): a zip of a few XML files, here without compression. */
class Workbook {
    class Sheet {
        internal val rows = StringBuilder()
        internal var count = 0
        internal var width = 0

        fun row(vararg cells: Cell) {
            count++
            width = maxOf(width, cells.size)
            rows.append("<row r=\"$count\">")
            cells.forEachIndexed { i, cell -> rows.append(write(cell, "${'A' + i}$count")) }
            rows.append("</row>")
        }

        /** Names of columns. The first is on the left, over names; numbers are on the right. */
        fun head(vararg names: String, right: Set<String> = NUMBERS) = row(*names.map { Cell.Head(it, it in right) }.toTypedArray())

        private fun write(cell: Cell, at: String): String = when (cell) {
            is Cell.Text -> text(at, 0, cell.text)
            is Cell.Bold -> text(at, 1, cell.text)
            is Cell.Quiet -> text(at, 2, cell.text)
            is Cell.Title -> text(at, 3, cell.text)
            is Cell.Head -> text(at, if (cell.right) 5 else 4, cell.text)
            is Cell.Count -> "<c r=\"$at\"><v>${cell.n}</v></c>"
            is Cell.Amount -> "<c r=\"$at\" s=\"${if (cell.bold) 7 else 6}\"><v>${hundredths(cell.sum)}</v></c>"
            is Cell.Moment -> "<c r=\"$at\" s=\"8\"><v>${serial(cell.date, cell.time)}</v></c>"
            Cell.Empty -> ""
        }

        private fun text(at: String, style: Int, text: String) = "<c r=\"$at\" s=\"$style\" t=\"inlineStr\"><is><t xml:space=\"preserve\">${escape(text)}</t></is></c>"
    }

    private class Ready(val name: String, val xml: String)

    private val sheets = mutableListOf<Ready>()

    /** Adds a sheet with columns of these [widths]. A [table] keeps its first row in sight and can be filtered. */
    fun sheet(name: String, widths: List<Int>, table: Boolean = false, build: Sheet.() -> Unit) {
        val sheet = Sheet().apply(build)
        sheets += Ready(name, buildString {
            append("$XML<worksheet xmlns=\"$MAIN\"><sheetViews><sheetView showGridLines=\"${if (table) 1 else 0}\" workbookViewId=\"0\">")
            if (table) append("<pane ySplit=\"1\" topLeftCell=\"A2\" activePane=\"bottomLeft\" state=\"frozen\"/>")
            append("</sheetView></sheetViews><cols>")
            widths.forEachIndexed { i, w -> append("<col min=\"${i + 1}\" max=\"${i + 1}\" width=\"$w\" customWidth=\"1\"/>") }
            append("</cols><sheetData>${sheet.rows}</sheetData>")
            if (table) append("<autoFilter ref=\"A1:${'A' + sheet.width - 1}${sheet.count}\"/>")
            append("</worksheet>")
        })
    }

    fun bytes(): ByteArray {
        val files = mutableListOf(
            "[Content_Types].xml" to "$XML<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                "<Override PartName=\"/xl/workbook.xml\" ContentType=\"$TYPE.sheet.main+xml\"/><Override PartName=\"/xl/styles.xml\" ContentType=\"$TYPE.styles+xml\"/>" +
                sheets.indices.joinToString("") { "<Override PartName=\"/xl/worksheets/sheet${it + 1}.xml\" ContentType=\"$TYPE.worksheet+xml\"/>" } + "</Types>",
            "_rels/.rels" to "$XML<Relationships xmlns=\"$RELS\"><Relationship Id=\"rId1\" Type=\"$OFFICE/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>",
            "xl/workbook.xml" to "$XML<workbook xmlns=\"$MAIN\" xmlns:r=\"$OFFICE\"><sheets>" +
                sheets.mapIndexed { i, s -> "<sheet name=\"${escape(s.name)}\" sheetId=\"${i + 1}\" r:id=\"rId${i + 1}\"/>" }.joinToString("") + "</sheets></workbook>",
            "xl/_rels/workbook.xml.rels" to "$XML<Relationships xmlns=\"$RELS\">" +
                sheets.indices.joinToString("") { "<Relationship Id=\"rId${it + 1}\" Type=\"$OFFICE/worksheet\" Target=\"worksheets/sheet${it + 1}.xml\"/>" } +
                "<Relationship Id=\"rId${sheets.size + 1}\" Type=\"$OFFICE/styles\" Target=\"styles.xml\"/></Relationships>",
            "xl/styles.xml" to STYLES,
        )
        sheets.forEachIndexed { i, s -> files += "xl/worksheets/sheet${i + 1}.xml" to s.xml }
        return zip(files.map { (name, text) -> name to text.encodeToByteArray() })
    }

    private companion object {
        const val XML = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
        const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        const val RELS = "http://schemas.openxmlformats.org/package/2006/relationships"
        const val OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        const val TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        val NUMBERS = setOf("Number", "Amount", "Paid", "Unpaid", "Total", "Quantity", "Price", "Difference")

        /** In the order that [Sheet.write] counts them. */
        const val STYLES = "$XML<styleSheet xmlns=\"$MAIN\"><numFmts count=\"1\"><numFmt numFmtId=\"164\" formatCode=\"yyyy\\-mm\\-dd hh:mm\"/></numFmts>" +
            "<fonts count=\"4\"><font><sz val=\"11\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"11\"/><name val=\"Calibri\"/></font>" +
            "<font><sz val=\"11\"/><color rgb=\"FF5A6656\"/><name val=\"Calibri\"/></font><font><b/><sz val=\"16\"/><name val=\"Calibri\"/></font></fonts>" +
            "<fills count=\"3\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill>" +
            "<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FFF1F6EC\"/></patternFill></fill></fills>" +
            "<borders count=\"1\"><border/></borders><cellStyleXfs count=\"1\"><xf/></cellStyleXfs><cellXfs count=\"9\">" +
            "<xf xfId=\"0\"/><xf fontId=\"1\" applyFont=\"1\" xfId=\"0\"/><xf fontId=\"2\" applyFont=\"1\" xfId=\"0\"/><xf fontId=\"3\" applyFont=\"1\" xfId=\"0\"/>" +
            "<xf fontId=\"1\" fillId=\"2\" applyFont=\"1\" applyFill=\"1\" xfId=\"0\"/>" +
            "<xf fontId=\"1\" fillId=\"2\" applyFont=\"1\" applyFill=\"1\" applyAlignment=\"1\" xfId=\"0\"><alignment horizontal=\"right\"/></xf>" +
            "<xf numFmtId=\"4\" applyNumberFormat=\"1\" xfId=\"0\"/><xf numFmtId=\"4\" fontId=\"1\" applyNumberFormat=\"1\" applyFont=\"1\" xfId=\"0\"/>" +
            "<xf numFmtId=\"164\" applyNumberFormat=\"1\" applyAlignment=\"1\" xfId=\"0\"><alignment horizontal=\"left\"/></xf></cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>"

        /** Characters that XML does not allow at all are left out. */
        fun escape(text: String) = buildString {
            for (c in text) when {
                c == '&' -> append("&amp;")
                c == '<' -> append("&lt;")
                c == '>' -> append("&gt;")
                c == '"' -> append("&quot;")
                c < ' ' || c == '\uFFFE' || c == '\uFFFF' -> append(' ')
                else -> append(c)
            }
        }

        fun hundredths(sum: Money): String = (if (sum < 0) "-" else "") + (if (sum < 0) -sum else sum).let { "${it / 100}.${(it % 100).toString().padStart(2, '0')}" }

        /** Excel counts days from 30 December 1899, with the time as a fraction. */
        fun serial(date: String, time: String): String {
            val (h, m, s) = time.split(":").map { it.toInt() }
            return (dayNumber(date) + 25_569 + (h * 3600 + m * 60 + s) / 86_400.0).toString()
        }
    }
}

private val crcTable = IntArray(256) { n -> (0..<8).fold(n) { c, _ -> if (c and 1 != 0) (c ushr 1) xor 0xEDB88320.toInt() else c ushr 1 } }

private fun crc(bytes: ByteArray) = bytes.fold(-1) { c, b -> crcTable[(c xor b.toInt()) and 255] xor (c ushr 8) }.inv()

/** A zip file whose files are stored as they are. */
private fun zip(files: List<Pair<String, ByteArray>>): ByteArray {
    val out = Bytes()
    val index = Bytes()
    for ((name, content) in files) {
        val at = out.size
        val path = name.encodeToByteArray()
        // Version, flags (names are UTF-8), stored, midnight on 1 January 1980, checksum, sizes, length of the name, nothing extra.
        fun Bytes.about() { short(20); short(0x800); short(0); short(0); short(0x21); int(crc(content)); int(content.size); int(content.size); short(path.size); short(0) }
        out.int(0x04034b50); out.about(); out.add(path); out.add(content)
        index.int(0x02014b50); index.short(20); index.about(); index.short(0); index.short(0); index.short(0); index.int(0); index.int(at); index.add(path)
    }
    val start = out.size
    val length = index.size
    out.add(index.take())
    out.int(0x06054b50); out.short(0); out.short(0); out.short(files.size); out.short(files.size); out.int(length); out.int(start); out.short(0)
    return out.take()
}

/** Bytes one after another, with the lowest byte of a number first. */
private class Bytes {
    private var all = ByteArray(4096)
    var size = 0
        private set

    fun add(more: ByteArray) {
        if (size + more.size > all.size) all = all.copyOf(maxOf(all.size * 2, size + more.size))
        more.copyInto(all, size)
        size += more.size
    }

    fun short(n: Int) = add(byteArrayOf(n.toByte(), (n shr 8).toByte()))
    fun int(n: Int) { short(n); short(n ushr 16) }
    fun take() = all.copyOf(size)
}
