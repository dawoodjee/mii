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

/** What should be in the drawer: the cash at the start and the cash that came in, less what was paid out of it. */
fun Shop.expectedCash(shift: Shift): Money = shift.float + cashIn(shift) + cashBack(shift) - cashOut(shift)

/** How [expectedCash] was worked out, in words. */
fun Shop.expectedText(shift: Shift): String {
    val out = cashOut(shift)
    val back = cashBack(shift)
    return "Started with ${formatMoney(shift.float)}, cash sales ${formatMoney(cashIn(shift))}" +
        (if (back == 0L) "" else ", cash back from suppliers ${formatMoney(back)}") +
        (if (out == 0L) "" else ", cash paid out ${formatMoney(out)}") + ", so ${formatMoney(expectedCash(shift))}."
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
