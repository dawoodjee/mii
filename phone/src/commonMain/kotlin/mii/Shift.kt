package mii

/**
 * One person's time at the till. They count the cash when they start, and again when they stop. [expected] is what
 * should have been there at that moment, kept because a sale may be corrected later.
 */
data class Shift(
    val id: String,
    val owner: String,
    val openedAt: Long,
    val float: Money,
    val closedAt: Long? = null,
    val expected: Money = 0,
    val counted: Money = 0,
    val note: String = "",
) {
    val isOpen: Boolean get() = closedAt == null
    val difference: Money get() = counted - expected
}

/** The shift someone has open. Two phones could each open one without internet, and then the first counts. */
fun Shop.openShift(user: String): Shift? = shifts.values.filter { it.isOpen && it.owner == user }.minWithOrNull(compareBy({ it.openedAt }, { it.id }))

fun Shop.startShift(float: Money, stamp: Stamp): Shop {
    require(openShift(stamp.user) == null) { "Your shift is already open" }
    require(float >= 0) { "Enter the cash you start with" }
    return copy(shifts = shifts + (stamp.id to Shift(stamp.id, stamp.user, stamp.at, float)))
}

/** What this person was paid during the shift, by any method. */
fun Shop.salesOf(shift: Shift): List<Entry> = sold(shift.openedAt, shift.closedAt ?: Long.MAX_VALUE).paid.filter { it.by == shift.owner }

private fun Shop.isCash(methodId: String) = methods[methodId]?.type == PayType.CASH

/** The cash that came in, also as a part of a sale that was paid in several ways. */
fun Shop.cashIn(shift: Shift): Money = salesOf(shift).flatMap { it.parts }.filter { isCash(it.methodId) }.sumOf { it.amount }

private fun Shift.during(at: Long) = at >= openedAt && at < (closedAt ?: Long.MAX_VALUE)

/** The cash that this person took out of the drawer for petty cash and purchases. */
fun Shop.cashOut(shift: Shift): Money {
    fun during(at: Long) = shift.during(at)
    return expenses.values.filter { !it.cancelled && it.owner == shift.owner && during(it.at) && isCash(it.methodId) }.sumOf { it.amount } +
        purchases.values.flatMap { it.paidOut() }.filter { it.by == shift.owner && during(it.at) && isCash(it.methodId) }.sumOf { it.amount }
}

/** The cash that suppliers gave back for what was returned. */
fun Shop.cashBack(shift: Shift): Money =
    returns.values.filter { !it.cancelled && it.owner == shift.owner && shift.during(it.at) && isCash(it.methodId) }.sumOf { it.total }

/**
 * Cash that someone put into their drawer (more than 0) or took out of it (less than 0), and that is no sale and was not spent:
 * change, or money that goes to the bank. [why] is one of [CASH_IN] or [CASH_OUT], or their own words.
 */
data class CashMove(val id: String, val amount: Money, val why: String, val note: String, val at: Long, val owner: String, val cancelled: Boolean = false)

val CASH_IN = listOf("Change", "From the owner")
val CASH_OUT = listOf("To the bank", "To the safe", "To the owner")

/** Records cash that went into the drawer, or with less than 0, out of it. It counts for the shift that is open. */
fun Shop.moveCash(amount: Money, why: String, note: String, stamp: Stamp): Shop {
    val shift = openShift(stamp.user)
    require(shift != null) { "Start your shift first" }
    require(amount != 0L) { "Enter the amount, like 25.50" }
    require(why.isNotBlank()) { if (amount > 0) "Choose where it came from" else "Choose where it went" }
    require(-amount <= maxOf(0, expectedCash(shift))) { "Only ${formatMoney(maxOf(0, expectedCash(shift)))} should be in the drawer" }
    return copy(cash = cash + (stamp.id to CashMove(stamp.id, amount, why.trim(), note.trim(), stamp.at, stamp.user)))
}

fun Shop.cancelCash(id: String): Shop {
    val old = cash.getValue(id)
    require(!old.cancelled) { "This is already cancelled" }
    return copy(cash = cash + (id to old.copy(cancelled = true)))
}

/** The cash that was put in or taken out during a shift, the last first. */
fun Shop.cashMoves(shift: Shift): List<CashMove> = cash.values.filter { !it.cancelled && it.owner == shift.owner && shift.during(it.at) }.sortedByDescending { it.at }

fun Shop.cashAdded(shift: Shift): Money = cashMoves(shift).sumOf { maxOf(0, it.amount) }

fun Shop.cashTaken(shift: Shift): Money = -cashMoves(shift).sumOf { minOf(0, it.amount) }

/** What should be in the drawer: the cash at the start and the cash that came in, less what was paid and taken out of it. */
fun Shop.expectedCash(shift: Shift): Money = shift.float + cashIn(shift) + cashBack(shift) + cashMoves(shift).sumOf { it.amount } - cashOut(shift)

/** How [expectedCash] was worked out, in words. */
fun Shop.expectedText(shift: Shift): String {
    val out = cashOut(shift)
    val back = cashBack(shift)
    val added = cashAdded(shift)
    val taken = cashTaken(shift)
    return "Started with ${formatMoney(shift.float)}, cash sales ${formatMoney(cashIn(shift))}" +
        (if (back == 0L) "" else ", cash back from suppliers ${formatMoney(back)}") +
        (if (added == 0L) "" else ", put in ${formatMoney(added)}") +
        (if (out == 0L) "" else ", cash paid out ${formatMoney(out)}") +
        (if (taken == 0L) "" else ", taken out ${formatMoney(taken)}") + ", so ${formatMoney(expectedCash(shift))}."
}

fun Shop.closeShift(id: String, counted: Money, note: String, at: Long): Shop {
    val shift = shifts.getValue(id)
    require(shift.isOpen) { "This shift is already closed" }
    require(counted >= 0) { "Enter the cash you counted" }
    return copy(shifts = shifts + (id to shift.copy(closedAt = at, expected = expectedCash(shift), counted = counted, note = note.trim())))
}

/** Undoes [closeShift]. */
fun Shop.reopenShift(id: String): Shop {
    val shift = shifts.getValue(id)
    require(openShift(shift.owner) == null) { "${shift.owner.ifEmpty { "This person" }} has started another shift since" }
    return copy(shifts = shifts + (id to shift.copy(closedAt = null, expected = 0, counted = 0, note = "")))
}

/** The shifts closed since [from] and before [until], in the order they were closed. */
fun Shop.shiftsClosed(from: Long, until: Long = Long.MAX_VALUE): List<Shift> =
    shifts.values.filter { (it.closedAt ?: -1) in from..<until }.sortedBy { it.closedAt }

/** "Right", "K5 short" or "K5 over". */
fun differenceText(difference: Money): String = when {
    difference == 0L -> "Right"
    difference < 0 -> "${formatMoney(-difference)} short"
    else -> "${formatMoney(difference)} over"
}

/** All the cash that came in and went out of the drawers in some time, and what the shifts that ended then were short (less than 0) or over. */
data class CashBook(
    /** From customers, also for older bills. */
    val sales: Money, /** From suppliers. */ val back: Money, val added: Money, val spent: Money, val suppliers: Money, val taken: Money, val shifts: Int, val difference: Money,
) {
    val change: Money get() = sales + back + added - spent - suppliers - taken
    val isEmpty: Boolean get() = shifts == 0 && listOf(sales, back, added, spent, suppliers, taken).all { it == 0L }
}

fun Shop.cashBook(from: Long, until: Long): CashBook {
    fun here(at: Long) = at in from..<until
    val moved = cash.values.filter { !it.cancelled && here(it.at) }
    val closed = shiftsClosed(from, until)
    return CashBook(
        sold(from, until).paid.flatMap { it.parts }.filter { isCash(it.methodId) }.sumOf { it.amount },
        returns.values.filter { !it.cancelled && here(it.at) && isCash(it.methodId) }.sumOf { it.total },
        moved.sumOf { maxOf(0, it.amount) },
        spentIn(from, until).filter { isCash(it.methodId) }.sumOf { it.amount },
        purchases.values.flatMap { it.paidOut() }.filter { here(it.at) && isCash(it.methodId) }.sumOf { it.amount },
        -moved.sumOf { minOf(0, it.amount) }, closed.size, closed.sumOf { it.difference },
    )
}

/** What has changed in a closed shift since the cash was counted: a sale was corrected, or came in late from another phone. */
fun Shop.changedSince(shift: Shift): Money = if (shift.isOpen) 0 else expectedCash(shift) - shift.expected
