package mii

/**
 * Writes a plain text PDF with pages the size of a phone screen, so it can be read in WhatsApp without zooming.
 * It uses the Helvetica every PDF reader has, which covers Western European letters; others print as "?".
 */
class Pdf {
    private val width = 340
    private val height = 736
    private val margin = 20
    private val pages = mutableListOf(StringBuilder())
    private var y = height - margin

    /** Starts a new page unless [space] points are left, to keep things that belong together on one page. */
    fun keep(space: Int) {
        if (y - space < margin) {
            pages += StringBuilder()
            y = height - margin
        }
    }

    fun gap(space: Int) { y -= space }

    fun rule() {
        pages.last().append("0.88 0.89 0.86 RG 1 w $margin $y m ${width - margin} $y l S\n")
    }

    /** One line: [left] is cut short if needed, [right] is always shown whole. */
    fun line(left: String, right: String = "", size: Int = 13, bold: Boolean = false, quiet: Boolean = false) {
        val height = size * 3 / 2
        keep(height)
        y -= height
        val rightWidth = textWidth(right, size, bold)
        val room = width - 2 * margin - rightWidth - if (right.isEmpty()) 0.0 else 12.0
        var text = left
        if (textWidth(text, size, bold) > room) {
            while (text.isNotEmpty() && textWidth("$text...", size, bold) > room) text = text.dropLast(1)
            text += "..."
        }
        show(margin.toDouble(), text, size, bold, quiet)
        if (right.isNotEmpty()) show(width - margin - rightWidth, right, size, bold, quiet)
    }

    /** A table row: a name that is cut short if needed, and amounts in columns at the right. */
    fun row(name: String, vararg amounts: String, size: Int = 11, bold: Boolean = false, quiet: Boolean = false) {
        val column = if (amounts.size > 2) 72.0 else 112.0
        val height = size * 3 / 2 + 2
        keep(height)
        y -= height
        val room = width - 2 * margin - amounts.size * column
        var text = name
        if (textWidth(text, size, bold) > room) {
            while (text.isNotEmpty() && textWidth("$text...", size, bold) > room) text = text.dropLast(1)
            text += "..."
        }
        show(margin.toDouble(), text, size, bold, quiet)
        amounts.forEachIndexed { i, amount ->
            show(width - margin - (amounts.size - 1 - i) * column - textWidth(amount, size, bold), amount, size, bold, quiet)
        }
    }

    /** Text over as many lines as it needs. */
    fun paragraph(text: String, size: Int = 11) {
        var line = ""
        for (word in text.split(" ")) {
            val next = if (line.isEmpty()) word else "$line $word"
            if (textWidth(next, size, false) > width - 2 * margin && line.isNotEmpty()) {
                line(line, size = size, quiet = true)
                line = word
            } else {
                line = next
            }
        }
        if (line.isNotEmpty()) line(line, size = size, quiet = true)
    }

    private fun show(x: Double, text: String, size: Int, bold: Boolean, quiet: Boolean) {
        val safe = encode(text).replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)")
        val hundredths = (x * 100).toInt()
        val left = "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}"
        pages.last().append("BT /${if (bold) "B" else "F"} $size Tf ${if (quiet) "0.42 0.43 0.38" else "0.17 0.18 0.15"} rg $left ${y + size / 3} Td ($safe) Tj ET\n")
    }

    fun bytes(): ByteArray {
        val objects = mutableListOf(
            "<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${5 + it * 2} 0 R" }}] >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>",
        )
        for ((i, page) in pages.withIndex()) {
            objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $width $height] /Contents ${6 + i * 2} 0 R " +
                "/Resources << /Font << /F 3 0 R /B 4 0 R >> >> >>"
            objects += "<< /Length ${page.length} >>\nstream\n${page}endstream"
        }
        val out = StringBuilder("%PDF-1.4\n")
        val starts = objects.mapIndexed { i, body -> out.length.also { out.append("${i + 1} 0 obj\n$body\nendobj\n") } }
        val xref = out.length
        out.append("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (start in starts) out.append(start.toString().padStart(10, '0')).append(" 00000 n \n")
        out.append("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        // Every character is below 256 by now, so one character is one byte and the offsets above are right.
        return ByteArray(out.length) { out[it].code.toByte() }
    }

    companion object {
        private val special = mapOf('–' to 0x96, '—' to 0x97, '‘' to 0x91, '’' to 0x92, '“' to 0x93, '”' to 0x94, '•' to 0x95, '€' to 0x80)

        private fun encode(text: String) = text.map { c ->
            special[c]?.toChar() ?: if (c.code in 32..126 || c.code in 160..255) c else '?'
        }.joinToString("")

        /** Helvetica's widths for the characters from space to ~, in thousandths of the font size. */
        private val widths = intArrayOf(
            278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278, 556, 556, 556, 556, 556, 556, 556, 556,
            556, 556, 278, 278, 584, 584, 584, 556, 1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
            667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556, 333, 556, 556, 500, 556, 556, 278, 556,
            556, 222, 222, 500, 222, 833, 556, 556, 556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584,
        )

        /** Bold digits and punctuation match the regular ones; bold letters are up to a tenth wider. */
        fun textWidth(text: String, size: Int, bold: Boolean): Double = text.sumOf { c ->
            val w = widths.getOrElse(c.code - 32) { 556 }
            if (bold && c.isLetter()) w * 1.1 else w.toDouble()
        } * size / 1000
    }
}

/** What one customer bought, to send to them. */
fun receipt(shop: Shop, sale: Sale, dateTime: (Long) -> Pair<String, String>): ByteArray {
    val pdf = Pdf()
    val (date, time) = dateTime(sale.paidAt ?: sale.closedAt ?: sale.openedAt)
    pdf.line("Receipt", size = 22, bold = true)
    pdf.line("$date ${time.take(5)}", size = 13, quiet = true)
    if (sale.customerId != WALK_IN) pdf.line(shop.customers[sale.customerId]?.name ?: "Customer")
    pdf.gap(10)
    pdf.rule()
    pdf.gap(4)
    for (l in sale.lines) {
        pdf.keep(40)
        pdf.line(l.name, formatMoney(l.amount))
        pdf.line("${l.qty} x ${formatMoney(l.rate)}", size = 11, quiet = true)
    }
    pdf.gap(8)
    pdf.rule()
    pdf.gap(4)
    val (inside, added) = sale.taxes.partition { (tax, _) -> tax.included }
    if (added.isNotEmpty()) pdf.line("Before tax", formatMoney(sale.lines.sumOf { it.amount }))
    for ((tax, sum) in added) pdf.line(tax.label, formatMoney(sum))
    pdf.line("Total", formatMoney(sale.total), size = 17, bold = true)
    for ((tax, sum) in inside) pdf.line("${tax.label} in the total", formatMoney(sum), size = 11, quiet = true)
    pdf.line(if (sale.isUnpaid) "Not paid yet" else "Paid by ${shop.receiptLabel(sale)}")
    pdf.gap(10)
    pdf.paragraph("Made with Mii POS. This is not a tax invoice.")
    return pdf.bytes()
}

/** Every sale paid since [from] and before [until], for keeping or sending. [dateTime] gives a time as "2026-12-25" and "10:00:00". */
fun salesReport(shop: Shop, period: String, from: Long, now: Stamp, until: Long = Long.MAX_VALUE, dateTime: (Long) -> Pair<String, String>): ByteArray {
    fun moment(at: Long) = dateTime(at).let { (date, time) -> "$date ${time.take(5)}" }
    fun name(sale: Sale) = shop.customers[sale.customerId]?.name ?: "Customer"
    val sold = shop.sold(from, until)
    val paid = sold.paid
    val earlier = shop.unpaidSales - sold.unpaid.toSet()
    val open = shop.openSales.sortedBy { it.openedAt }
    val pdf = Pdf()

    fun heading(text: String) {
        pdf.keep(70)
        pdf.gap(14)
        pdf.line(text, size = 15, bold = true)
        pdf.gap(5)
        pdf.rule()
        pdf.gap(3)
    }

    fun sales(title: String, list: List<Sale>, note: (Sale) -> String) {
        if (list.isEmpty()) return
        fun height(sale: Sale) = 46 + sale.lines.size * 17
        pdf.keep(minOf(700, 50 + height(list.first()))) // a heading never stands alone at the foot of a page
        heading(title)
        for (sale in list) {
            pdf.keep(minOf(700, height(sale)))
            pdf.line(name(sale), formatMoney(sale.total), bold = true)
            pdf.line(note(sale), size = 11, quiet = true)
            for (l in sale.lines) pdf.line("${l.qty} x ${l.name}", formatMoney(l.amount), size = 11)
            for ((tax, sum) in sale.taxes) if (!tax.included) pdf.line(tax.label, formatMoney(sum), size = 11)
            pdf.gap(8)
        }
    }

    pdf.line("Sales report", size = 22, bold = true)
    pdf.line(period, size = 13)
    pdf.line("Made ${moment(now.at)}" + if (now.user.isEmpty()) "" else " by ${now.user}", size = 11, quiet = true)
    pdf.gap(10)
    pdf.line("Paid (${paid.size})", formatMoney(sold.paidTotal))
    pdf.line("Unpaid (${sold.unpaid.size})", formatMoney(sold.unpaidTotal))
    pdf.line("Total (${sold.all.size})", formatMoney(sold.total), size = 17, bold = true)
    pdf.gap(4)
    if (earlier.isNotEmpty()) pdf.line("Owed from other days (${earlier.size})", formatMoney(earlier.sumOf { it.total }), size = 11, quiet = true)
    if (open.isNotEmpty()) pdf.line("Still open (${open.size})", formatMoney(open.sumOf { it.total }), size = 11, quiet = true)

    if (sold.all.isNotEmpty()) {
        heading("Sales people")
        pdf.row("", "Paid", "Unpaid", "Total", quiet = true)
        for ((who, part) in sold.byPerson()) pdf.row(who, formatMoney(part.paidTotal), formatMoney(part.unpaidTotal), formatMoney(part.total))
        pdf.row("Total", formatMoney(sold.paidTotal), formatMoney(sold.unpaidTotal), formatMoney(sold.total), bold = true)
    }

    if (paid.isNotEmpty()) {
        heading("Paid by")
        for ((label, sum) in shop.paidByMethod(paid)) pdf.line(label, formatMoney(sum))
        pdf.line("Total", formatMoney(sold.paidTotal), bold = true)
    }
    val taxes = taxesIn(sold.all)
    if (taxes.isNotEmpty()) {
        heading("Tax in these sales")
        for ((tax, sum) in taxes) pdf.line(tax.label, formatMoney(sum))
    }
    val shifts = shop.shiftsClosed(from, until)
    if (shifts.isNotEmpty()) {
        heading("Shifts")
        for (s in shifts) {
            pdf.keep(if (s.note.isEmpty()) 60 else 76)
            pdf.line(s.owner.ifEmpty { "No name" }, differenceText(s.difference), bold = true)
            pdf.line("${moment(s.openedAt)} to ${moment(s.closedAt!!)}", size = 11, quiet = true)
            pdf.line("Started with ${formatMoney(s.float)}, should have ${formatMoney(s.expected)}", "Has ${formatMoney(s.counted)}", size = 11)
            if (s.note.isNotEmpty()) pdf.line(s.note, size = 11, quiet = true)
            pdf.gap(8)
        }
    }
    val closed = shop.closedSince(from, until)
    if (closed.isNotEmpty()) {
        heading("Items sold")
        closed.flatMap { it.lines }.groupBy { it.code }.values
            .map { lines -> Triple(lines.first().name, lines.sumOf { it.qty }, lines.sumOf { it.amount }) }
            .sortedByDescending { it.third }
            .forEach { (item, qty, amount) -> pdf.line("$qty x $item", formatMoney(amount)) }
        for ((tax, sum) in taxesIn(closed)) if (!tax.included) pdf.line(tax.label, formatMoney(sum))
    }
    for ((who, part) in sold.byPerson()) {
        sales("Sold by $who", part.all.sortedBy { it.paidAt ?: it.closedAt }) {
            if (it.isUnpaid) "${moment(it.closedAt!!)} · Unpaid" else "${moment(it.paidAt!!)} · ${shop.methodLabel(it)}"
        }
        pdf.row("Sub-total", "Paid " + formatMoney(part.paidTotal), "Unpaid " + formatMoney(part.unpaidTotal), bold = true)
    }
    sales("Owed from other days", earlier) { "Closed ${moment(it.closedAt!!)}" }
    sales("Still open", open) { "Since ${moment(it.openedAt)}" }
    pdf.gap(10)
    pdf.paragraph("Made with Mii POS. This is not a tax invoice.")
    return pdf.bytes()
}
