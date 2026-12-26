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
fun Shop.salesOf(shift: Shift): List<Sale> = paidSince(shift.openedAt, shift.closedAt ?: Long.MAX_VALUE).filter { it.takenBy == shift.owner }

/** What should be in the drawer: the cash at the start and the cash that came in. */
fun Shop.expectedCash(shift: Shift): Money =
    shift.float + salesOf(shift).filter { methods[it.methodId]?.type == PayType.CASH }.sumOf { it.total }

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
