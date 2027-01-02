package mii

/** How much time a report covers. */
enum class Period(val label: String) { DAY("Day"), WEEK("Week"), MONTH("Month"), ALL("All") }

/** The sales since [from] and before [until]. [title] is how people say when that is, [file] is for the name of a file. */
data class Span(val period: Period, val from: Long, val until: Long, val title: String, val file: String) {
    operator fun contains(at: Long) = at in from..<until
}

private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
private val DAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** A date as the parts of "2026-12-25". */
private class Day(text: String) {
    val year = text.substring(0, 4).toInt()
    val month = text.substring(5, 7).toInt()
    val day = text.substring(8, 10).toInt()
    val monthName get() = MONTHS[month - 1]

    /** Days since 1 January 1970. */
    val number: Int get() {
        val y = if (month <= 2) year - 1 else year
        val m = if (month <= 2) month + 9 else month - 3
        return 365 * y + y / 4 - y / 100 + y / 400 + (153 * m + 2) / 5 + day - 1 - 719_468
    }

    /** Monday is 0. */
    val weekday get() = (number + 3).mod(7)
    val short get() = "${DAYS[weekday]} $day ${monthName.take(3)}"
}

/** Days from 1 January 1970 to a date like "2026-12-25". */
internal fun dayNumber(date: String): Int = Day(date).number

/** "2026-12-25" as "Fri 25 Dec", with the year if it is not the one of [today]. */
fun shortDate(date: String, today: String): String = Day(date).short + if (date.take(4) == today.take(4)) "" else " ${date.take(4)}"

/**
 * The day, week or month that [at] is in. Weeks start on Monday. [startOfDay] gives the first moment of the day so many
 * days after a moment, and [date] its date as "2026-12-25", both where the phone is.
 */
fun spanOf(period: Period, at: Long, startOfDay: (Long, Int) -> Long, date: (Long) -> String): Span {
    val text = date(at)
    val day = Day(text)
    return when (period) {
        Period.DAY -> Span(period, startOfDay(at, 0), startOfDay(at, 1), "${DAYS[day.weekday]}, ${day.day} ${day.monthName} ${day.year}", text)
        Period.WEEK -> {
            val from = startOfDay(at, -day.weekday)
            val last = startOfDay(at, 6 - day.weekday)
            val a = Day(date(from))
            val b = Day(date(last))
            val start = when {
                a.year != b.year -> "${a.day} ${a.monthName} ${a.year}"
                a.month != b.month -> "${a.day} ${a.monthName}"
                else -> "${a.day}"
            }
            Span(period, from, startOfDay(last, 1), "$start to ${b.day} ${b.monthName} ${b.year}", "${date(from)}-to-${date(last)}")
        }
        Period.MONTH -> {
            val from = startOfDay(at, 1 - day.day)
            val until = startOfDay(from, 32).let { startOfDay(it, 1 - Day(date(it)).day) }
            Span(period, from, until, "${day.monthName} ${day.year}", text.take(7))
        }
        Period.ALL -> Span(period, 0, Long.MAX_VALUE, "All sales", "all-to-$text")
    }
}

/** A part of the sales, such as those of one person or one day. [at] is the first moment of that day. */
data class Part(val name: String, val paid: Money, val unpaid: Money, val count: Int, val at: Long = 0) {
    val total: Money get() = paid + unpaid
}

data class ItemSold(val name: String, val qty: Int, val amount: Money)

data class ShiftResult(val owner: String, val time: String, val difference: Money)

/**
 * What a report says about the sales as a whole. It has the names of the shop's own people, but no customers, notes or
 * whole phone numbers, because it is also what a link shows to anyone who has it.
 */
data class Summary(
    val shop: String,
    val title: String,
    val file: String,
    /** When it was made, and by whom. */
    val made: String,
    val currency: String,
    val all: Part,
    val paidCount: Int,
    val people: List<Part>,
    /** Each day with sales, or each month in a long report. Empty in the report of a single day. */
    val days: List<Part>,
    val methods: List<Pair<String, Money>>,
    val taxes: List<Pair<String, Money>>,
    /** What was sold, without tax that comes on top. The one that brought in the most is first. */
    val items: List<ItemSold>,
    val shifts: List<ShiftResult>,
    /** Closed unpaid at another time, and still owed. */
    val owed: Part,
    val open: Part,
    /** Petty cash by category, and stock bought. Only for the shop itself: a link and a message leave it out. */
    val spent: List<Pair<String, Money>> = emptyList(),
)

/** True when [Summary.days] holds months. */
val Summary.isByMonth: Boolean get() = days.isNotEmpty() && days.none { it.name.take(4).endsWith(" ") }

/** How many items a report shows before someone asks for all. */
const val TOP_ITEMS = 5

private fun sumUp(name: String, sold: Sold, at: Long = 0) = Part(name, sold.paidTotal, sold.unpaidTotal, sold.count, at)

/** What is owed from other times than [sold] covers. */
fun Shop.owedBefore(sold: Sold): List<Sale> = sold.unpaid.map { it.sale.id }.toSet().let { here -> unpaidSales.filter { it.id !in here } }

/** Enough of the number to tell two of the shop's accounts apart. */
private fun Shop.shortLabel(methodId: String): String {
    val method = methods[methodId] ?: return methodLabel(methodId)
    if (method.type == PayType.CASH || method.number.length <= 4) return method.label
    return "${method.network} …${method.number.takeLast(3)}"
}

private fun clock(dateTime: (Long) -> Pair<String, String>, at: Long) = dateTime(at).let { (date, time) -> "$date ${time.take(5)}" }

private fun fromTo(dateTime: (Long) -> Pair<String, String>, from: Long, to: Long): String =
    "${clock(dateTime, from)} to ${if (dateTime(from).first == dateTime(to).first) dateTime(to).second.take(5) else clock(dateTime, to)}"

fun itemsIn(sales: List<Sale>): List<ItemSold> = sales.flatMap { it.lines }.groupBy { it.code }.values
    .map { lines -> ItemSold(lines.last().name, lines.sumOf { it.qty }, lines.sumOf { it.amount }) }
    .sortedWith(compareBy({ -it.amount }, { it.name.lowercase() }))

/** [name] is the shop's, or empty when it has none yet. */
fun Shop.summary(span: Span, name: String, now: Stamp, dateTime: (Long) -> Pair<String, String>): Summary {
    val sold = sold(span.from, span.until)
    val byMonth = sold.all.isNotEmpty() && sold.all.maxOf { it.at } - sold.all.minOf { it.at } > 62 * 86_400_000L
    fun key(entry: Entry) = dateTime(entry.at).first.take(if (byMonth) 7 else 10)
    val days = if (span.period == Period.DAY) emptyList() else sold.all.groupBy(::key).toList().sortedByDescending { it.first }.map { (key, sales) ->
        val day = Day(if (byMonth) "$key-01" else key)
        sumUp(if (byMonth) "${day.monthName} ${day.year}" else day.short, Sold(sales.filter { it.isPaid }, sales.filter { !it.isPaid }), sales.minOf { it.at })
    }
    return Summary(
        name, span.title, span.file, clock(dateTime, now.at) + if (now.user.isEmpty()) "" else " by ${now.user}", currency,
        sumUp("Total", sold), sold.paidCount,
        sold.byPerson().map { (who, part) -> sumUp(who, part) },
        days,
        sold.paid.flatMap { it.parts }.groupBy { shortLabel(it.methodId) }.map { (label, list) -> label to list.sumOf { it.amount } }.sortedByDescending { it.second },
        taxesIn(sold.sales).map { (tax, sum) -> tax.label + (if (tax.included) " in the total" else "") to sum },
        itemsIn(sold.sales),
        shiftsClosed(span.from, span.until).map { ShiftResult(it.owner.ifEmpty { "No name" }, fromTo(dateTime, it.openedAt, it.closedAt!!), it.difference) },
        owedBefore(sold).let { Part("Owed", 0, it.sumOf { s -> s.due }, it.size) },
        // Open sales belong to now, not to a day that is over.
        (if (now.at in span) openSales else emptyList()).let { Part("Open", 0, it.sumOf { s -> s.total }, it.size) },
        spending(span),
    )
}

/** What went out in this time: each category of petty cash, the largest first, and then what suppliers were paid, less what they gave back. */
fun Shop.spending(span: Span): List<Pair<String, Money>> {
    val petty = spentIn(span.from, span.until).groupBy { it.category }.map { (name, list) -> name to list.sumOf { it.amount } }.sortedByDescending { it.second }
    val stock = purchases.values.flatMap { it.paidOut() }.filter { it.at in span }.sumOf { it.amount }
    val back = returns.values.filter { !it.cancelled && it.methodId != UNPAID && it.at in span }.sumOf { it.total }
    return petty + listOf("Stock bought" to stock, "Back from suppliers" to -back).filter { it.second != 0L }
}

fun countOf(n: Int, one: String) = if (n == 1) "1 $one" else "$n ${one}s"

/** Names can hold the signs that WhatsApp reads as bold or italic, so they get a look-alike or go. */
internal fun plainForChat(text: String) = text.replace('*', '×').replace('_', ' ').replace("~", "").replace("`", "")

/** What a customer owes in all, from [count] sales. */
data class Due(val name: String, val amount: Money, val count: Int)

/** Everyone who owes at this moment, from whatever day. The one who owes most is first. */
fun Shop.dues(): List<Due> = unpaidSales.groupBy { it.customerId }
    .map { (id, sales) -> Due(customers[id]?.name ?: "Customer", sales.sumOf { it.due }, sales.size) }
    .sortedWith(compareBy({ -it.amount }, { it.name.lowercase() }))

/** How many of those who owe a message names. */
private const val MOST_DUES = 20

private fun dueLines(dues: List<Due>): List<String> {
    val shown = if (dues.size > MOST_DUES) dues.take(MOST_DUES - 1) else dues
    val rest = dues.drop(shown.size)
    return shown.map { "${plainForChat(it.name)}  ${formatMoney(it.amount)}" + if (it.count > 1) " (${it.count} sales)" else "" } +
        if (rest.isEmpty()) emptyList() else listOf("and ${rest.size} more  ${formatMoney(rest.sumOf { it.amount })}")
}

/**
 * The report as a WhatsApp message: short enough to read in the chat, with [link] for the rest. The names in [dues] are
 * only in the message itself, never in what the link shows.
 */
fun Summary.asText(link: String?, dues: List<Due> = emptyList()): String = buildString {
    fun part(title: String, lines: List<String>) {
        if (lines.isEmpty()) return
        append("\n\n*$title*")
        for (line in lines) append("\n• $line")
    }
    append("*").append(plainForChat(shop.ifEmpty { "Sales report" })).append("*\n")
    if (shop.isNotEmpty()) append("Sales, ")
    append(title)
    append("\n\n*${formatMoney(all.total)}* from ${countOf(all.count, "sale")}")
    if (all.unpaid > 0) append("\nPaid ${formatMoney(all.paid)}\nUnpaid ${formatMoney(all.unpaid)}")
    part("Sales people", people.map { plainForChat(it.name) + "  " + formatMoney(it.total) + if (it.unpaid > 0) " (${formatMoney(it.unpaid)} unpaid)" else "" })
    part("Paid by", methods.map { (label, sum) -> "${plainForChat(label)}  ${formatMoney(sum)}" })
    part("Who owes now, ${formatMoney(dues.sumOf { it.amount })}", dueLines(dues))
    part(if (items.size > 5) "Top 5 of ${items.size} items" else "Items", items.take(5).map { "${it.qty} × ${plainForChat(it.name)}  ${formatMoney(it.amount)}" })
    part("Shifts", shifts.map { "${plainForChat(it.owner)}  ${differenceText(it.difference)}" })
    val others = owed.count > 0 && dues.isEmpty()
    if (others) append("\n\nOwed from other days: ${formatMoney(owed.total)}")
    if (open.count > 0) append(if (others) "\n" else "\n\n").append("Still open: ${formatMoney(open.total)}")
    if (link != null) append("\n\nFull report, PDF and Excel:\n$link")
    append("\n\n_Made with Mii, the till on your phone_")
    if (link == null) append("\nhttps://mii.bantoo.app")
}

/** The report as a PDF. With [shop] it also lists every sale, with the customers' names, and with [finances] what was earned. */
fun Summary.asPdf(shop: Shop? = null, span: Span? = null, dateTime: (Long) -> Pair<String, String> = { "" to "" }, finances: Finances? = null): ByteArray {
    fun moment(at: Long) = clock(dateTime, at)
    val pdf = Pdf()

    fun heading(text: String) {
        pdf.keep(70)
        pdf.gap(22)
        pdf.line(text, size = 11, quiet = true)
        pdf.gap(4)
        pdf.rule()
        pdf.gap(4)
    }

    fun entry(sale: Sale) = Entry(sale, sale.closedAt ?: sale.openedAt, if (sale.isOpen) sale.total else sale.due, false, emptyList(), "", true)

    fun sales(title: String, list: List<Entry>, note: (Entry) -> String) {
        if (list.isEmpty()) return
        fun height(e: Entry) = 46 + (if (e.isWhole) e.sale.lines.size * 17 else 17)
        pdf.keep(minOf(700, 50 + height(list.first()))) // a heading never stands alone at the foot of a page
        heading(title)
        for (e in list) {
            val sale = e.sale
            pdf.keep(minOf(700, height(e)))
            pdf.line(shop!!.customers[sale.customerId]?.name ?: "Customer", formatMoney(e.amount), bold = true)
            pdf.line(note(e), size = 11, quiet = true)
            if (!sale.isOpen && e.amount != sale.total) pdf.line("Part of No. ${sale.number}, ${formatMoney(sale.total)} in all", size = 11, quiet = true)
            if (!e.isWhole) { pdf.gap(10); continue }
            for (l in sale.lines) pdf.line("${l.qty} x ${l.name}", formatMoney(l.amount), size = 11)
            for ((tax, sum) in sale.taxes) if (!tax.included) pdf.line(tax.label, formatMoney(sum), size = 11)
            pdf.gap(10)
        }
    }

    fun parts(title: String, list: List<Part>) {
        if (list.isEmpty()) return
        heading(title)
        pdf.row("", "Paid", "Unpaid", "Total", quiet = true)
        for (p in list) pdf.row(p.name, formatMoney(p.paid), formatMoney(p.unpaid), formatMoney(p.total))
        if (list.size > 1) pdf.row("Total", formatMoney(all.paid), formatMoney(all.unpaid), formatMoney(all.total), bold = true)
    }

    pdf.line(this.shop.ifEmpty { "Sales report" }, size = 13, bold = true)
    pdf.line(title, size = 11, quiet = true)
    pdf.gap(14)
    pdf.line(formatMoney(all.total), size = 30, bold = true)
    pdf.line(countOf(all.count, "sale"), size = 11, quiet = true)
    pdf.gap(10)
    pdf.line("Paid ($paidCount)", formatMoney(all.paid))
    pdf.line("Unpaid (${all.count - paidCount})", formatMoney(all.unpaid))
    if (owed.count > 0) pdf.line("Owed from other days (${owed.count})", formatMoney(owed.total), size = 11, quiet = true)
    if (open.count > 0) pdf.line("Still open (${open.count})", formatMoney(open.total), size = 11, quiet = true)

    parts("Sales people", people)
    if (methods.isNotEmpty()) {
        heading("Paid by")
        for ((label, sum) in methods) pdf.line(label, formatMoney(sum))
        if (methods.size > 1) pdf.line("Total", formatMoney(all.paid), bold = true)
    }
    parts("Days", days)
    if (items.isNotEmpty()) {
        heading("Items sold")
        for (i in items) pdf.line("${i.qty} x ${i.name}", formatMoney(i.amount))
    }
    if (taxes.isNotEmpty()) {
        heading("Tax in these sales")
        for ((label, sum) in taxes) pdf.line(label, formatMoney(sum))
    }
    if (shop != null && spent.isNotEmpty()) {
        heading("Money out")
        for ((label, sum) in spent) pdf.line(label, formatMoney(sum))
        if (spent.size > 1) pdf.line("Total", formatMoney(spent.sumOf { it.second }), bold = true)
    }
    if (finances != null) {
        for ((title, rows) in finances.rows()) {
            heading(title)
            for (r in rows) pdf.line(r.label, r.text ?: formatMoney(r.sum), bold = r.bold)
        }
        if (finances.profit.items.isNotEmpty()) {
            heading("Earned by item, without tax")
            pdf.row("", "Sold", "Cost", "Left", quiet = true)
            for (i in finances.profit.items) pdf.row("${i.qty} x ${i.name}", formatMoney(i.sales), formatMoney(i.cost ?: 0), formatMoney(i.gross))
        }
        if (finances.profit.missing.isNotEmpty()) {
            heading("Sold without a known cost")
            for (i in finances.profit.missing) pdf.line("${i.qty} x ${i.name}", formatMoney(i.sales))
        }
    }
    val closed = if (span == null) null else shop?.shiftsClosed(span.from, span.until)
    if (shifts.isNotEmpty()) {
        heading("Shifts")
        shifts.forEachIndexed { i, s ->
            val full = closed?.get(i)
            pdf.keep(if (full?.note.isNullOrEmpty()) 60 else 76)
            pdf.line(s.owner, differenceText(s.difference), bold = true)
            pdf.line(s.time, size = 11, quiet = true)
            if (full != null) {
                pdf.line("Started with ${formatMoney(full.float)}, should have ${formatMoney(full.expected)}", "Has ${formatMoney(full.counted)}", size = 11)
                if (full.note.isNotEmpty()) pdf.line(full.note, size = 11, quiet = true)
            }
            pdf.gap(8)
        }
    }
    if (shop != null && span != null) {
        val sold = shop.sold(span.from, span.until)
        for ((who, part) in sold.byPerson()) {
            sales("Sold by $who", part.all.sortedBy { it.at }) {
                "${moment(it.at)} · ${shop.methodLabel(it)}"
            }
            pdf.row("Sub-total", "Paid " + formatMoney(part.paidTotal), "Unpaid " + formatMoney(part.unpaidTotal), bold = true)
        }
        sales("Owed from other days", shop.owedBefore(sold).map(::entry)) { "Closed ${moment(it.at)}" }
        if (open.count > 0) sales("Still open", shop.openSales.sortedBy { it.openedAt }.map(::entry)) { "Since ${moment(it.at)}" }
    }
    pdf.gap(16)
    pdf.paragraph("Made $made with Mii, the till on your phone. mii.bantoo.app")
    pdf.paragraph("This is not a tax invoice.")
    return pdf.bytes()
}

/** The report as an Excel workbook. With [shop] it also lists every sale and what was in it, with the customers' names, and with [finances] what was earned. */
fun Summary.asExcel(shop: Shop? = null, span: Span? = null, dateTime: (Long) -> Pair<String, String> = { "" to "" }, finances: Finances? = null): ByteArray {
    val book = Workbook()
    book.sheet("Report", listOf(30, 14, 14, 14)) {
        row(Cell.Title(this@asExcel.shop.ifEmpty { "Sales report" }))
        row(Cell.Quiet(title))
        row(Cell.Quiet("Amounts in $currency. Made $made with Mii, mii.bantoo.app"))
        fun parts(title: String, list: List<Part>) {
            if (list.isEmpty()) return
            row()
            head(title, "Paid", "Unpaid", "Total")
            for (p in list) row(Cell.Text(p.name), Cell.Amount(p.paid), Cell.Amount(p.unpaid), Cell.Amount(p.total))
        }
        fun sums(title: String, list: List<Pair<String, Money>>) {
            if (list.isEmpty()) return
            row()
            head(title, "Amount")
            for ((label, sum) in list) row(Cell.Text(label), Cell.Amount(sum))
        }
        row()
        head("Sales", "Number", "Amount")
        row(Cell.Text("Paid"), Cell.Count(paidCount), Cell.Amount(all.paid))
        row(Cell.Text("Unpaid"), Cell.Count(all.count - paidCount), Cell.Amount(all.unpaid))
        row(Cell.Bold("Total"), Cell.Count(all.count), Cell.Amount(all.total, bold = true))
        if (owed.count > 0) row(Cell.Text("Owed from other days"), Cell.Count(owed.count), Cell.Amount(owed.total))
        if (open.count > 0) row(Cell.Text("Still open"), Cell.Count(open.count), Cell.Amount(open.total))
        parts("Sales people", people)
        sums("Paid by", methods)
        sums("Tax in these sales", taxes)
        parts("Days", days)
        if (shop != null) sums("Money out", spent)
        if (finances != null) for ((title, rows) in finances.rows()) {
            row()
            head(title, "Amount")
            for (r in rows) row(if (r.bold) Cell.Bold(r.label) else Cell.Text(r.label), r.text?.let { Cell.Text(it) } ?: Cell.Amount(r.sum, r.bold))
        }
        if (shifts.isNotEmpty()) {
            row()
            head("Shifts", "Difference", "Time")
            for (s in shifts) row(Cell.Text(s.owner), Cell.Amount(s.difference), Cell.Text(s.time))
        }
    }
    book.sheet("Items", listOf(34, 12, 14), table = true) {
        head("Item", "Quantity", "Amount")
        for (i in items) row(Cell.Text(i.name), Cell.Count(i.qty), Cell.Amount(i.amount))
    }
    if (finances != null) {
        val p = finances.profit
        if (p.items.isNotEmpty() || p.missing.isNotEmpty()) book.sheet("Profit by item", listOf(34, 10, 14, 14, 14, 10), table = true) {
            head("Item", "Quantity", "Sold, no tax", "Cost", "Left", "Margin")
            for (i in p.items) row(Cell.Text(i.name), Cell.Count(i.qty), Cell.Amount(i.sales), Cell.Amount(i.cost ?: 0), Cell.Amount(i.gross), Cell.Text(marginText(i.gross, i.sales) ?: "-"))
            for (i in p.missing) row(Cell.Text(i.name), Cell.Count(i.qty), Cell.Amount(i.sales), Cell.Text("Not known"), Cell.Empty, Cell.Empty)
        }
        if (finances.stock.isNotEmpty()) book.sheet("Stock value", listOf(34, 10, 14, 14), table = true) {
            head("Item", "In stock", "Cost of one", "Value")
            for (w in finances.stock) row(Cell.Text(w.item.name), Cell.Count(w.qty), w.cost?.let { Cell.Amount(it) } ?: Cell.Text("Not known"), w.value?.let { Cell.Amount(it) } ?: Cell.Empty)
        }
    }
    if (shop != null && span != null) {
        val sales = shop.sold(span.from, span.until).all.sortedBy { it.at }
        fun moment(entry: Entry) = dateTime(entry.at).let { (date, time) -> Cell.Moment(date, time) }
        fun name(entry: Entry) = Cell.Text(shop.customers[entry.sale.customerId]?.name ?: "Customer")
        book.sheet("Sales", listOf(18, 24, 18, 24, 14, 14), table = true) {
            head("Time", "Customer", "Sold by", "Paid by", "Paid", "Unpaid")
            for (s in sales) row(
                moment(s), name(s), Cell.Text(s.sale.owner), Cell.Text(shop.methodLabel(s)),
                if (s.isPaid) Cell.Amount(s.amount) else Cell.Empty, if (s.isPaid) Cell.Empty else Cell.Amount(s.amount),
            )
        }
        book.sheet("Items in each sale", listOf(18, 24, 18, 30, 10, 12, 14), table = true) {
            head("Time", "Customer", "Sold by", "Item", "Quantity", "Price", "Amount")
            for (s in sales) if (s.isWhole) for (l in s.sale.lines) row(moment(s), name(s), Cell.Text(s.sale.owner), Cell.Text(l.name), Cell.Count(l.qty), Cell.Amount(l.rate), Cell.Amount(l.amount))
        }
        val petty = shop.spentIn(span.from, span.until)
        val bought = shop.boughtIn(span.from, span.until)
        if (petty.isNotEmpty()) book.sheet("Petty cash", listOf(18, 20, 30, 18, 24, 14), table = true) {
            head("Time", "For", "Note", "By", "Paid with", "Amount")
            for (e in petty) row(dateTime(e.at).let { (d, t) -> Cell.Moment(d, t) }, Cell.Text(e.category), Cell.Text(e.note), Cell.Text(e.owner), Cell.Text(shop.spendingLabel(e.methodId)), Cell.Amount(e.amount))
        }
        if (bought.isNotEmpty()) book.sheet("Purchases", listOf(18, 24, 18, 30, 10, 12, 14, 18, 24), table = true) {
            head("Time", "Supplier", "Reference", "Item", "Quantity", "Price", "Amount", "By", "Paid with")
            for (p in bought) for (l in p.lines) row(
                dateTime(p.at).let { (d, t) -> Cell.Moment(d, t) }, Cell.Text(p.supplier), Cell.Text(p.reference), Cell.Text(l.name), Cell.Count(l.qty), Cell.Amount(l.cost), Cell.Amount(l.amount),
                Cell.Text(p.owner), Cell.Text(shop.spendingLabel(p.methodId)),
            )
        }
    }
    return book.bytes()
}

// What a link holds. Newer apps may add fields, and older links must keep opening, so nothing here may change its meaning.

private fun Part.toDoc(): Doc = mapOf("name" to name, "paid" to paid, "unpaid" to unpaid, "count" to count)

private fun pairs(list: List<Pair<String, Money>>) = list.map { (name, sum) -> mapOf("name" to name, "sum" to sum) }

fun Summary.toDoc(): Doc = mapOf(
    "shop" to shop, "title" to title, "file" to file, "made" to made, "currency" to currency, "all" to all.toDoc(), "paidCount" to paidCount,
    "people" to people.map { it.toDoc() }, "days" to days.map { it.toDoc() }, "methods" to pairs(methods), "taxes" to pairs(taxes),
    "items" to items.map { mapOf("name" to it.name, "qty" to it.qty, "sum" to it.amount) },
    "shifts" to shifts.map { mapOf("name" to it.owner, "time" to it.time, "sum" to it.difference) }, "owed" to owed.toDoc(), "open" to open.toDoc(),
)

@Suppress("UNCHECKED_CAST")
fun summaryFrom(doc: Doc): Summary {
    fun Doc.text(field: String) = this[field] as? String ?: ""
    fun Doc.whole(field: String) = (this[field] as? Number)?.toLong() ?: 0
    fun Doc.part(field: String) = this[field] as? Doc ?: emptyMap()
    fun Doc.list(field: String) = (this[field] as? List<Doc>).orEmpty()
    fun part(d: Doc) = Part(d.text("name"), d.whole("paid"), d.whole("unpaid"), d.whole("count").toInt())
    fun pairs(field: String) = doc.list(field).map { it.text("name") to it.whole("sum") }
    return Summary(
        doc.text("shop"), doc.text("title"), doc.text("file"), doc.text("made"), doc.text("currency"), part(doc.part("all")), doc.whole("paidCount").toInt(),
        doc.list("people").map(::part), doc.list("days").map(::part), pairs("methods"), pairs("taxes"),
        doc.list("items").map { ItemSold(it.text("name"), it.whole("qty").toInt(), it.whole("sum")) },
        doc.list("shifts").map { ShiftResult(it.text("name"), it.text("time"), it.whole("sum")) }, part(doc.part("owed")), part(doc.part("open")),
    )
}
