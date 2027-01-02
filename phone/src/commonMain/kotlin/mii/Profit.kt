package mii

import kotlin.math.roundToLong

// What things cost, and what was earned.
//
// One of an item costs the moving average of what was paid for the stock that is there. A purchase is mixed in with what was
// left at that moment, goods that go back to a supplier take their own price with them, and a stock count with a cost starts
// again from that cost. Selling, losing and counting do not change what one costs. A sale costs what its items cost when it
// was closed: a later purchase never changes it. Everything is worked out from the records each time, so a purchase that is
// cancelled, or comes in late from another phone, is corrected in old reports too. Where no cost was known, Mii says so and
// never makes one up.

/** How many there were of an item after something happened, and what one of them cost then. */
private class After(val at: Long, val balance: Int, val cost: Double?)

/** That a count found [qty] more, or fewer, than there should have been. */
internal class Found(val at: Long, val qty: Int, val cost: Double?)

private fun Double.each(qty: Int): Money = (this * qty).roundToLong()

/** What every item cost at each moment, or only those in [only]. It reads the whole shop, so make it once for a report. */
class Costs(shop: Shop, only: Set<String>? = null) {
    private val steps = mutableMapOf<String, List<After>>()
    internal val found = mutableListOf<Found>()

    init {
        fun isWanted(code: String) = only == null || code in only
        val openings = shop.openings.values.filter { !it.isVoid && isWanted(it.code) }.sortedWith(LATEST).groupBy { it.code }
        val moves = shop.moves.values.filter { isWanted(it.code) }.sortedWith(compareBy({ it.at }, { it.id })).groupBy { it.code }
        for (code in openings.keys + moves.keys) steps[code] = follow(shop, openings[code].orEmpty(), moves[code].orEmpty())
    }

    private fun follow(shop: Shop, openings: List<Opening>, moves: List<Move>): List<After> {
        val out = ArrayList<After>(openings.size + moves.size)
        var balance = 0
        var cost: Double? = null
        var isKnown = false // whether the balance says anything about what is on the shelf
        var next = 0
        fun count(o: Opening) {
            if (o.count.isNotEmpty() && isKnown && o.qty != balance) found += Found(o.at, o.qty - balance, cost)
            balance = o.qty
            isKnown = true
            if (o.orderPrice > 0) cost = o.orderPrice.toDouble()
            out += After(o.at, balance, cost)
        }
        for (m in moves) {
            while (next < openings.size && openings[next].at <= m.at) count(openings[next++])
            val price = shop.priceOf(m)
            val now = cost
            if (price > 0 && m.qty > 0) cost = if (now == null || balance <= 0) price.toDouble() else (now * balance + price.toDouble() * m.qty) / (balance + m.qty)
            if (price > 0 && m.qty < 0 && now != null && balance + m.qty > 0) ((now * balance + price.toDouble() * m.qty) / (balance + m.qty)).let { if (it > 0) cost = it }
            if (m.cause == Cause.BOUGHT && balance == 0 && m.qty > 0 && out.isEmpty()) isKnown = true
            balance += m.qty
            // More was sold than there can have been, so the shop also had stock that it never told about.
            if (balance < 0 && next == 0) isKnown = false
            out += After(m.at, balance, cost)
        }
        while (next < openings.size) count(openings[next++])
        return out
    }

    private fun last(code: String, until: Long): After? {
        val all = steps[code] ?: return null
        var from = 0
        var to = all.size
        while (from < to) ((from + to) / 2).let { if (all[it].at < until) from = it + 1 else to = it }
        return all.getOrNull(from - 1)
    }

    /** What one cost just before [until], in parts of a ngwee or cent too, or null if nobody had said by then. */
    internal fun exact(code: String, until: Long): Double? = last(code, until)?.cost

    fun of(code: String, until: Long = Long.MAX_VALUE): Money? = exact(code, until)?.roundToLong()
}

/** What one of these cost when they came or went back, or 0 when this moved no stock of a known price. */
private fun Shop.priceOf(m: Move): Money {
    if (m.cause != Cause.BOUGHT && m.cause != Cause.RETURNED || m.id.endsWith("-back")) return 0
    val id = m.id.drop(2).substringBeforeLast('-')
    val i = m.id.substringAfterLast('-').toIntOrNull() ?: return 0
    val lines = if (m.cause == Cause.BOUGHT) purchases[id]?.takeIf { !it.cancelled }?.lines else returns[id]?.takeIf { !it.cancelled }?.lines
    return lines?.getOrNull(i)?.cost ?: 0
}

/** What one of it costs now: the average of the stock that is there. Null if nobody said. */
fun Shop.unitCost(code: String): Money? = Costs(this, setOf(code)).of(code)

// What the stock is worth

/** What is left of one item. [value] is null when nobody said what it cost. */
data class Worth(val item: Item, val qty: Int, val cost: Money?, val value: Money?)

/** What was in stock just before [until]. Less than nothing is worth nothing, so that is left out. */
fun Shop.worth(until: Long = Long.MAX_VALUE, costs: Costs = Costs(this)): List<Worth> = stock(until).filter { it.balance > 0 }
    .map { line -> costs.exact(line.item.code, until).let { Worth(line.item, line.balance, it?.roundToLong(), it?.each(line.balance)) } }
    .sortedByDescending { it.value ?: -1 }

/** What the stock was worth just before [until], as far as the cost is known. */
fun Shop.stockValue(until: Long = Long.MAX_VALUE): Money = worth(until).sumOf { it.value ?: 0 }

// What was earned

/** What was sold of an item, without tax. [cost] is null for what was sold before anyone said what it cost. */
data class Earned(val name: String, val qty: Int, val sales: Money, val cost: Money?) {
    val gross: Money get() = sales - (cost ?: 0)
}

/** "35.2%": how much of [sales] is left. Null when nothing was sold for money. */
fun marginText(gross: Money, sales: Money): String? {
    if (sales <= 0) return null
    val tenths = (gross.toDouble() * 1000 / sales).roundToLong()
    val abs = if (tenths < 0) -tenths else tenths
    return (if (tenths < 0) "-" else "") + "${abs / 10}" + (if (abs % 10 == 0L) "" else ".${abs % 10}") + "%"
}

/**
 * What the sales that were closed in some time earned, paid or not. That is not the money that came in then, which is
 * [received]: that also has tax, and bills from before that were paid now.
 */
data class Profit(
    /** What the customers were asked, with tax. */
    val charged: Money, val tax: Money,
    /** Items with a known cost, and those without. What was sold of one item can be in both. */
    val items: List<Earned>, val missing: List<Earned>,
    /** What was lost, and what counts found too little (less than 0) or too much, at cost. */
    val lost: Money, val counted: Money, /** Losses and count differences of things without a known cost. */ val unvalued: Int,
    val spent: List<Pair<String, Money>>, val received: Money,
    /** Of the sales themselves, what is still not paid now. */
    val owed: Money,
) {
    val sales: Money get() = charged - tax
    val knownSales: Money get() = items.sumOf { it.sales }
    val cost: Money get() = items.sumOf { it.cost ?: 0 }
    /** What is left of the sales with a known cost, after that cost. */
    val gross: Money get() = knownSales - cost
    val margin: String? get() = marginText(gross, knownSales)
    val expenses: Money get() = spent.sumOf { it.second }
    val left: Money get() = gross - lost + counted - expenses
    val isEmpty: Boolean get() = items.isEmpty() && missing.isEmpty() && expenses == 0L && lost == 0L && counted == 0L && unvalued == 0
}

/** Each line of a sale with what it brought in without tax. Together that is exactly the total less the tax. */
internal fun Sale.withoutTax(): List<Pair<Line, Money>> {
    val before = mutableMapOf<LineTax, Money>()
    return lines.map { line ->
        val tax = line.tax
        if (tax == null || !tax.included) return@map line to line.amount
        val from = before[tax] ?: 0
        val to = from + line.amount
        before[tax] = to
        line to line.amount - (tax.on(to) - tax.on(from))
    }
}

fun Shop.profit(from: Long, until: Long, costs: Costs = Costs(this)): Profit {
    val closed = closedSince(from, until)
    val lines = closed.flatMap { sale -> sale.withoutTax().map { (line, sum) -> Triple(line, sum, costs.exact(line.code, sale.closedAt!! + 1)?.each(line.qty)) } }
    fun group(list: List<Triple<Line, Money, Money?>>) = list.groupBy { it.first.code }.values
        .map { all -> Earned(all.last().first.name, all.sumOf { it.first.qty }, all.sumOf { it.second }, if (all.first().third == null) null else all.sumOf { it.third!! }) }
        .sortedWith(compareBy({ -it.gross }, { it.name.lowercase() }))
    val (known, missing) = lines.partition { it.third != null }
    val gone = losses.values.filter { !it.cancelled && it.at in from..<until }.map { costs.exact(it.code, it.at + 1)?.each(it.qty) }
    val found = costs.found.filter { it.at in from..<until }.map { it.cost?.each(it.qty) }
    return Profit(
        closed.sumOf { it.total }, closed.sumOf { s -> s.taxes.sumOf { it.second } }, group(known), group(missing),
        gone.sumOf { it ?: 0 }, found.sumOf { it ?: 0 }, (gone + found).count { it == null },
        spentIn(from, until).groupBy { it.category }.map { (name, list) -> name to list.sumOf { it.amount } }.sortedByDescending { it.second },
        sold(from, until).paidTotal, closed.sumOf { it.due },
    )
}

// What an admin can add to a report, or send to Fi

/** The money side of a report. Only an admin sees it, and it is never a part of a [Summary], which a link shows to anyone. */
data class Finances(val profit: Profit, val stock: List<Worth>, val cash: CashBook) {
    val stockValue: Money get() = stock.sumOf { it.value ?: 0 }
    val uncosted: List<Worth> get() = stock.filter { it.value == null }
}

fun Shop.finances(span: Span): Finances = Costs(this).let { Finances(profit(span.from, span.until, it), worth(span.until, it), cashBook(span.from, span.until)) }

/** One line of the money side of a report: a sum, or else a [text]. */
class SumRow(val label: String, val sum: Money, val bold: Boolean = false, val text: String? = null)

/** How the profit was worked out, step by step. The screens and the files show the same. */
fun Profit.rows(): List<SumRow> = listOfNotNull(
    SumRow("Sales", charged), SumRow("Tax in them", -tax).takeIf { tax != 0L }, SumRow("Sales without a known cost", -missing.sumOf { it.sales }).takeIf { missing.isNotEmpty() },
    SumRow("What those items cost", -cost), SumRow("Gross profit", gross, bold = true), margin?.let { SumRow("Margin", 0, text = it) },
)

fun Profit.afterwards(): List<SumRow> = listOfNotNull(
    SumRow("Gross profit", gross), SumRow("Lost stock", -lost).takeIf { lost != 0L }, SumRow("Count differences", counted).takeIf { counted != 0L },
) + spent.map { (name, sum) -> SumRow(name, -sum) } + SumRow("Left after expenses", left, bold = true)

fun CashBook.rows(): List<SumRow> = listOfNotNull(
    SumRow("Cash from customers", sales), SumRow("Cash back from suppliers", back).takeIf { back != 0L }, SumRow("Put in", added).takeIf { added != 0L },
    SumRow("Expenses", -spent).takeIf { spent != 0L }, SumRow("Paid to suppliers", -suppliers).takeIf { suppliers != 0L }, SumRow("Taken out", -taken).takeIf { taken != 0L },
    SumRow("More or less cash", change, bold = true), SumRow("Shifts short or over", difference).takeIf { shifts > 0 },
)

/** That money which came in is something else than sales, in one sentence. */
fun Profit.moneyText(): String = "${formatMoney(received)} came in during this time. That also counts tax and older bills that were paid now." +
    if (owed > 0) " Of these sales, ${formatMoney(owed)} is still owed." else ""

internal fun Finances.rows(): List<Pair<String, List<SumRow>>> = listOf(
    "Gross profit" to profit.rows(), "After expenses" to profit.afterwards(),
    "Money" to listOf(SumRow("Money that came in", profit.received), SumRow("Still owed from these sales", profit.owed)),
    "Stock" to listOfNotNull(SumRow("Worth at cost", stockValue), SumRow("Items without a known cost", 0, text = "${uncosted.size}").takeIf { uncosted.isNotEmpty() }),
    "Cash" to cash.rows(),
)

/** What goes to Fi about one day, week or month: sums only, without names of customers, suppliers or people. */
fun Finances.toFi(): Doc = mapOf(
    "charged" to profit.charged, "tax" to profit.tax, "sales" to profit.sales, "salesWithoutCost" to profit.missing.sumOf { it.sales }, "costOfGoods" to profit.cost,
    "grossProfit" to profit.gross, "expenses" to profit.expenses, "stockLosses" to profit.lost - profit.counted, "leftAfterExpenses" to profit.left,
    "received" to profit.received, "owed" to profit.owed, "stockValue" to stockValue, "itemsWithoutCost" to uncosted.size, "cashDifference" to cash.difference,
)

/** What to call an expense or a purchase that Fi refused. */
fun Shop.spentName(r: ErpRefusal): String =
    expenses[r.id]?.let { "${it.category}, ${formatMoney(it.amount)}" } ?: purchases[r.id]?.let { "${it.supplier.ifEmpty { "Purchase" }}, ${formatMoney(it.total)}" } ?: "A ${r.kind}"
