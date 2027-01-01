package mii

/** Starts the id of every stock movement that belongs to a purchase. Older versions of the app only see a movement, which is right too. */
private const val BOUGHT = "P-"

/** True for stock that came in with a purchase, or left again when that was cancelled. */
val Move.isPurchase: Boolean get() = id.startsWith(BOUGHT)

data class PurchaseLine(val code: String, val name: String, val uom: String, val qty: Int, val cost: Money) {
    val amount: Money get() = cost * qty
}

/** Stock that was bought and has arrived. [methodId] is how it was paid, or [UNPAID] while the supplier is still owed. */
data class Purchase(
    val id: String,
    val supplier: String,
    /** The number on the supplier's invoice, if there is one. */
    val reference: String,
    val lines: List<PurchaseLine>,
    val at: Long,
    val owner: String,
    val methodId: String,
    val cancelled: Boolean = false,
) {
    val total: Money get() = lines.sumOf { it.amount }
}

/** Petty cash: small money that went out for something that is not stock. */
data class Expense(
    val id: String,
    val category: String,
    val note: String,
    val amount: Money,
    val at: Long,
    val owner: String,
    val methodId: String,
    val cancelled: Boolean = false,
)

/** What petty cash usually goes to. The shop's own categories come first. */
private val USUAL_EXPENSES = listOf("Transport", "Airtime", "Cleaning", "Repairs", "Food", "Casual work")

val Shop.expenseCategories: List<String> get() {
    val own = expenses.values.filter { !it.cancelled }.groupingBy { it.category }.eachCount().toList().sortedByDescending { it.second }.map { it.first }
    return (own + USUAL_EXPENSES).distinctBy { it.lowercase() }.take(10)
}

/** Suppliers from before, the last one first. */
val Shop.suppliers: List<String> get() = purchases.values.sortedByDescending { it.at }.map { it.supplier }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

/** The movements of a purchase. Their ids follow from its own, so that two phones which both cancel it do so only once. */
private fun Purchase.moves(back: Boolean) = lines.mapIndexed { i, l -> Move("$BOUGHT$id-$i" + if (back) "-back" else "", l.code, if (back) -l.qty else l.qty, at) }

/** Records stock that came in. It adds to what there is, where a stock count would replace it. */
fun Shop.buy(supplier: String, reference: String, lines: List<PurchaseLine>, methodId: String, stamp: Stamp): Shop {
    require(lines.isNotEmpty()) { "Add what you bought" }
    for (l in lines) {
        require(l.code in items) { "${l.name} is no longer an item" }
        require(l.qty in 1..1_000_000) { "Enter how many ${l.name} you bought" }
        require(l.cost >= 0) { "Enter what one ${l.name} cost" }
    }
    require(methodId == UNPAID || methods[methodId]?.disabled == false) { "Choose how it was paid" }
    val new = Purchase(stamp.id, supplier.trim(), reference.trim(), lines, stamp.at, stamp.user, methodId)
    return copy(purchases = purchases + (new.id to new), moves = moves + new.moves(back = false).associateBy { it.id })
}

/** Takes a purchase back. It stays in the list as cancelled. The stock leaves as of the same moment, so a later count stays right. */
fun Shop.cancelPurchase(id: String): Shop {
    val old = purchases.getValue(id)
    require(!old.cancelled) { "This purchase is already cancelled" }
    return copy(purchases = purchases + (id to old.copy(cancelled = true)), moves = moves + old.moves(back = true).associateBy { it.id })
}

/** Records that the supplier was paid after all. */
fun Shop.payPurchase(id: String, methodId: String): Shop {
    val old = purchases.getValue(id)
    require(!old.cancelled && old.methodId == UNPAID) { "This purchase is already paid" }
    require(methods[methodId]?.disabled == false) { "Choose how it was paid" }
    return copy(purchases = purchases + (id to old.copy(methodId = methodId)))
}

fun Shop.spend(category: String, note: String, amount: Money, methodId: String, stamp: Stamp): Shop {
    val clean = category.trim()
    require(clean.isNotEmpty()) { "Enter what it was for" }
    require(amount > 0) { "Enter the amount, like 25.50" }
    require(methods[methodId]?.disabled == false) { "Choose how it was paid" }
    val name = expenseCategories.firstOrNull { it.equals(clean, ignoreCase = true) } ?: clean
    return copy(expenses = expenses + (stamp.id to Expense(stamp.id, name, note.trim(), amount, stamp.at, stamp.user, methodId)))
}

fun Shop.cancelExpense(id: String): Shop {
    val old = expenses.getValue(id)
    require(!old.cancelled) { "This is already cancelled" }
    return copy(expenses = expenses + (id to old.copy(cancelled = true)))
}

fun Shop.spentIn(from: Long, until: Long): List<Expense> = expenses.values.filter { !it.cancelled && it.at in from..<until }.sortedByDescending { it.at }

fun Shop.boughtIn(from: Long, until: Long): List<Purchase> = purchases.values.filter { !it.cancelled && it.at in from..<until }.sortedByDescending { it.at }

fun Shop.spendingLabel(methodId: String): String = if (methodId == UNPAID) "Not paid yet" else methodLabel(methodId)
