package mii

// What moved the stock, apart from sales. The start of a movement's id says so. Older versions of the app only see a movement,
// which is right too.

enum class Cause(val start: String) { SOLD(""), BOUGHT("P-"), RETURNED("R-"), LOST("W-") }

val Move.cause: Cause get() = Cause.entries.lastOrNull { it.start.isNotEmpty() && id.startsWith(it.start) } ?: Cause.SOLD

/** Stock that can't be sold any more. [cost] is what one of it had cost. */
data class Loss(
    val id: String, val code: String, val name: String, val qty: Int, val reason: String, val note: String, val cost: Money, val at: Long, val owner: String,
    val cancelled: Boolean = false,
) {
    val value: Money get() = cost * qty
}

val LOSS_REASONS = listOf("Damaged", "Expired", "Wasted", "Missing")

private fun Loss.move(back: Boolean) = Move(Cause.LOST.start + id + if (back) "-back" else "", code, if (back) qty else -qty, at)

fun Shop.lose(code: String, qty: Int, reason: String, note: String, stamp: Stamp): Shop {
    val item = items.getValue(code)
    require(qty in 1..1_000_000) { "Enter how many" }
    require(reason.isNotBlank()) { "Choose what happened" }
    val new = Loss(stamp.id, code, item.name, qty, reason.trim(), note.trim(), lastCost(code) ?: 0, stamp.at, stamp.user)
    return copy(losses = losses + (new.id to new), moves = moves + new.move(back = false).let { it.id to it })
}

/** It goes back as of the same moment, so a later count stays right. */
fun Shop.cancelLoss(id: String): Shop {
    val old = losses.getValue(id)
    require(!old.cancelled) { "This is already cancelled" }
    return copy(losses = losses + (id to old.copy(cancelled = true)), moves = moves + old.move(back = true).let { it.id to it })
}

// Counting

enum class CountState { DRAFT, WAITING, APPROVED, CANCELLED }

/** That there were [qty] of an item, seen at the moment [at]. */
data class Counted(val code: String, val qty: Int, val at: Long)

/**
 * A count of several items. It changes nothing until an admin approves it. Then each line is an [Opening], from which on the
 * item has that many. With [at] all of it was counted at that one moment, and otherwise each item when it was entered: people
 * go on selling while someone counts.
 */
data class Count(
    val id: String, val owner: String, val madeAt: Long, val at: Long? = null, val lines: List<Counted> = emptyList(),
    val state: CountState = CountState.DRAFT, val note: String = "", val decidedBy: String = "", val decidedAt: Long? = null,
) {
    fun timeOf(line: Counted): Long = at ?: line.at
    /** When it was counted, or the last item of it. */
    val countedAt: Long get() = at ?: lines.maxOfOrNull { it.at } ?: madeAt
    val isOver: Boolean get() = state == CountState.APPROVED || state == CountState.CANCELLED
}

/** Short and the same on every phone. Codes can be too long to be a part of an id. */
private fun shortId(text: String): String = text.encodeToByteArray().fold(-3750763034362895579L) { hash, byte -> (hash xor (byte.toLong() and 0xff)) * 1099511628211L }.toULong().toString(36)

private fun Count.openings(now: Long) = lines.map { Opening("C-$id-${shortId(it.code)}", it.code, it.qty, 0, 0, timeOf(it), owner, id, now) }

/** Which of two counts of an item came last. Of two for the same moment, it is the one that was entered last. */
internal val LATEST = compareBy<Opening>({ it.at }, { it.made }, { it.id })

/** Keeps what was entered so far. */
fun Shop.saveCount(count: Count, now: Long): Shop {
    require(counts[count.id]?.isOver != true) { "This count is already closed" }
    require(count.at == null || count.at <= now) { "That moment is still to come" }
    for (l in count.lines) require(l.qty in 0..10_000_000 && l.code in items) { "Enter a whole number" }
    return copy(counts = counts + (count.id to count))
}

/** Puts a count that was entered before an admin. */
fun Shop.sendCount(id: String): Shop {
    val count = counts.getValue(id)
    require(count.state == CountState.DRAFT) { "This count was sent already" }
    require(count.lines.isNotEmpty()) { "Count at least one item" }
    return copy(counts = counts + (id to count.copy(state = CountState.WAITING)))
}

/** Gives it back, to count again. */
fun Shop.returnCount(id: String): Shop {
    val count = counts.getValue(id)
    require(count.state == CountState.WAITING) { "This count is not waiting" }
    return copy(counts = counts + (id to count.copy(state = CountState.DRAFT)))
}

fun Shop.approveCount(id: String, by: String, now: Long): Shop {
    val count = counts.getValue(id)
    require(!count.isOver) { "This count is already closed" }
    require(count.lines.isNotEmpty()) { "Count at least one item" }
    return copy(
        counts = counts + (id to count.copy(state = CountState.APPROVED, decidedBy = by, decidedAt = now)),
        openings = openings + count.openings(now).associateBy { it.id },
    )
}

/**
 * Takes a count back. Its openings become one of nothing before all time, which changes no balance, and which older versions
 * of the app understand as well.
 */
fun Shop.cancelCount(id: String, by: String, now: Long): Shop {
    val count = counts.getValue(id)
    require(count.state != CountState.CANCELLED) { "This count is already cancelled" }
    val gone = openings.values.filter { it.count == id }.associate { it.id to it.copy(qty = 0, at = 0) }
    return copy(counts = counts + (id to count.copy(state = CountState.CANCELLED, decidedBy = by, decidedAt = now)), openings = openings + gone)
}

/** One line of a count next to what Mii expected at that moment. [cost] is what one of it cost then, if anyone knows. */
data class Variance(val code: String, val name: String, val uom: String, val expected: Int, val counted: Int, val cost: Money?, val before: Int, val after: Int) {
    val difference: Int get() = counted - expected
    val value: Money? get() = cost?.let { it * difference }
}

/**
 * What a count finds, item by item. [Variance.before] and [Variance.after] are the stock of this moment without and with it. They
 * are worked out again each time, so that a sale which another phone made before the count, and which comes in late, is seen.
 */
fun Shop.variances(count: Count): List<Variance> {
    val codes = count.lines.map { it.code }.toSet()
    val openings = openings.values.filter { it.code in codes && it.count != count.id && !it.isVoid }.groupBy { it.code }
    val moves = moves.values.filter { it.code in codes }.groupBy { it.code }
    fun balance(from: Opening?, code: String, until: Long) = (from?.qty ?: 0) + moves[code].orEmpty().filter { it.at >= (from?.at ?: 0) && it.at < until }.sumOf { it.qty }
    return count.lines.map { line ->
        val mine = Opening("C-${count.id}", line.code, line.qty, 0, 0, count.timeOf(line), count.owner, count.id, count.decidedAt ?: Long.MAX_VALUE)
        val others = openings[line.code].orEmpty()
        val item = items[line.code]
        Variance(
            line.code, item?.name ?: line.code, item?.uom ?: "", balance(others.filter { LATEST.compare(it, mine) < 0 }.maxWithOrNull(LATEST), line.code, mine.at), line.qty, costAt(line.code, mine.at),
            balance(others.maxWithOrNull(LATEST), line.code, Long.MAX_VALUE), balance((others + mine).maxWithOrNull(LATEST), line.code, Long.MAX_VALUE),
        )
    }
}

/** "2 short", "3 over" or "Right". */
fun varianceText(difference: Int): String = if (difference == 0) "Right" else if (difference < 0) "${-difference} short" else "$difference over"

/** What is missing and what is too much, in money. */
fun List<Variance>.values(): Pair<Money, Money> = mapNotNull { it.value }.let { all -> all.filter { it < 0 }.sum() to all.filter { it > 0 }.sum() }

fun Shop.countPdf(count: Count, name: String, dateTime: (Long) -> Pair<String, String>): ByteArray {
    val pdf = Pdf()
    fun moment(at: Long) = dateTime(at).let { (date, time) -> "$date ${time.take(5)}" }
    val found = variances(count)
    if (name.isNotEmpty()) pdf.line(name, size = 13, bold = true)
    pdf.line("Stock count", size = 22, bold = true)
    pdf.line("Counted ${moment(count.countedAt)} by ${count.owner}", size = 11, quiet = true)
    if (count.decidedAt != null) pdf.line("${if (count.state == CountState.APPROVED) "Approved" else "Cancelled"} ${moment(count.decidedAt)} by ${count.decidedBy}", size = 11, quiet = true)
    if (count.note.isNotEmpty()) pdf.line(count.note)
    pdf.gap(10)
    pdf.row("", "Expected", "Counted", "Value", quiet = true)
    for (v in found) pdf.row("${v.name}, ${varianceText(v.difference)}", "${v.expected}", "${v.counted}", v.value?.let(::formatMoney) ?: "-")
    val (short, over) = found.values()
    pdf.gap(8)
    pdf.line("Short", formatMoney(short))
    pdf.line("Over", formatMoney(over))
    pdf.line("Together", formatMoney(short + over), bold = true)
    return pdf.bytes()
}

/** Counts that someone still has to do something about, the last one first. */
val Shop.openCounts: List<Count> get() = counts.values.filter { !it.isOver }.sortedByDescending { it.madeAt }

val Shop.pastCounts: List<Count> get() = counts.values.filter { it.isOver && it.lines.isNotEmpty() }.sortedByDescending { it.countedAt }

/** Two people who add to one draft both count. Once a phone has closed it, that is how it stays. */
internal fun joinCount(base: Count?, local: Count, remote: Count): Count {
    if (remote.state == CountState.CANCELLED || local.state == CountState.CANCELLED) return if (remote.state == CountState.CANCELLED) remote else local
    if (remote.isOver) return remote
    if (local.isOver) return local
    fun Count?.byCode() = this?.lines.orEmpty().associateBy { it.code }
    val (before, mine, theirs) = listOf(base.byCode(), local.byCode(), remote.byCode())
    val lines = (theirs.keys + mine.keys).mapNotNull { code -> if (mine[code] != before[code]) mine[code] else theirs[code] }
    val kept = if (local.copy(lines = emptyList()) != base?.copy(lines = emptyList())) local else remote
    return kept.copy(lines = lines)
}

/**
 * The moment of a [date] like "2026-12-30" and a [time] like "23:59", at the end of that minute, or null when it is none. [now]
 * stands for the same minute as this one. [startOfDay] and [dateTime] are those of the phone.
 */
fun momentOf(date: String, time: String, now: Long, startOfDay: (Long, Int) -> Long, dateTime: (Long) -> Pair<String, String>): Long? {
    if (!Regex("""20\d\d-(0[1-9]|1[0-2])-(0[1-9]|[12]\d|3[01])""").matches(date.trim())) return null
    val clock = Regex("""([01]?\d|2[0-3])[:.]([0-5]\d)""").matchEntire(time.trim()) ?: return null
    val (today, minute) = dateTime(now)
    val (hours, minutes) = clock.destructured
    if (date.trim() == today && "${hours.padStart(2, '0')}:$minutes" == minute.take(5)) return now
    val at = startOfDay(now, dayNumber(date.trim()) - dayNumber(today)) + (hours.toLong() * 60 + minutes.toLong()) * 60_000 + 59_999
    return at.takeIf { dateTime(it).first == date.trim() } // there is no 31 February
}

// Looking back

/** Something that changed the stock of an item, and how many there were after it. Sales of one day are together. */
data class StockEvent(val at: Long, val what: String, val change: Int, val balance: Int, val by: String = "")

/** Everything that happened to an item, the last first. [day] is the date of a moment. */
fun Shop.historyOf(code: String, day: (Long) -> String): List<StockEvent> {
    val from = { m: Move -> m.id.drop(2).removeSuffix("-back") }
    // What was cancelled came and went at the same moment.
    val bought = purchases.values.flatMap { p -> p.lines.indices.map { "${p.id}-$it" to p } }.toMap()
    val returned = returns.values.flatMap { r -> r.lines.indices.map { "${r.id}-$it" to r } }.toMap()
    val out = mutableListOf<StockEvent>()
    var balance = 0
    val events = openings.values.filter { it.code == code && !it.isVoid }.sortedWith(LATEST).map { Triple(it.at, 0, it as Any) } + moves.values.filter { it.code == code }.map { Triple(it.at, 1, it as Any) }
    for ((at, _, event) in events.sortedWith(compareBy({ it.first }, { it.second }))) {
        if (event is Opening) {
            out += StockEvent(at, "Counted ${event.qty}", event.qty - balance, event.qty, event.owner)
            balance = event.qty
            continue
        }
        event as Move
        val what: Pair<String, String> = when (event.cause) {
            Cause.BOUGHT -> bought[from(event)].let { if (it?.cancelled == true) null else "Bought" + (it?.supplier?.takeIf { s -> s.isNotEmpty() }?.let { s -> ", $s" } ?: "") to (it?.owner ?: "") }
            Cause.RETURNED -> returned[from(event)].let { if (it?.cancelled == true) null else "Returned" + (it?.supplier?.takeIf { s -> s.isNotEmpty() }?.let { s -> " to $s" } ?: "") to (it?.owner ?: "") }
            Cause.LOST -> losses[from(event)].let { if (it?.cancelled == true) null else (it?.reason ?: "Lost") to (it?.owner ?: "") }
            Cause.SOLD -> "Sold" to ""
        } ?: continue
        balance += event.qty
        val last = out.lastOrNull()
        if (what.first == "Sold" && last?.what == "Sold" && day(last.at) == day(at)) out[out.lastIndex] = StockEvent(at, "Sold", last.change + event.qty, balance)
        else out += StockEvent(at, what.first, event.qty, balance, what.second)
    }
    return out.filter { it.what != "Sold" || it.change != 0 }.asReversed()
}

/** What one of it cost at the moment [at], or else what it cost first after that. Null if nobody said. */
fun Shop.costAt(code: String, at: Long): Money? {
    val known = openings.values.filter { it.code == code && it.orderPrice > 0 }.map { it.at to it.orderPrice } +
        purchases.values.filter { !it.cancelled }.flatMap { p -> p.lines.filter { it.code == code && it.cost > 0 }.map { p.at to it.cost } }
    return (known.filter { it.first <= at }.maxByOrNull { it.first } ?: known.minByOrNull { it.first })?.second
}

/** What the stock was worth just before [until], as far as the cost is known. Less than nothing is worth nothing. */
fun Shop.stockValue(until: Long = Long.MAX_VALUE): Money = stock(until).filter { it.balance > 0 }.sumOf { (costAt(it.item.code, until) ?: 0) * it.balance }

// What has to be bought

/** An item of which there is too little, and how many to buy. */
data class Low(val item: Item, val balance: Int, val qty: Int, val cost: Money?)

/** What is at or below the number that someone set for it. */
fun Shop.lowStock(): List<Low> = stock().filter { !it.item.disabled && it.item.low != null && it.balance <= it.item.low }.map {
    Low(it.item, it.balance, it.item.orderQty.takeIf { n -> n > 0 } ?: maxOf(1, it.item.low!! * 2 - it.balance), lastCost(it.item.code))
}

/** [low] is null for no warning, and [orderQty] is 0 when Mii should work it out. */
fun Shop.saveLow(code: String, low: Int?, orderQty: Int): Shop = copy(items = items + (code to items.getValue(code).copy(low = low, orderQty = orderQty)))

fun shoppingList(low: List<Low>, shop: String): String = buildString {
    append("*").append(plainForChat(shop.ifEmpty { "To buy" })).append("*")
    if (shop.isNotEmpty()) append("\nTo buy")
    append("\n")
    for (l in low) append("\n• ${l.qty} × ${plainForChat(l.item.name)}")
    val sum = low.sumOf { (it.cost ?: 0) * it.qty }
    if (sum > 0) append("\n\nAbout ${formatMoney(sum)}")
}
