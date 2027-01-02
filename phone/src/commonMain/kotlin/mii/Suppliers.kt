package mii

/** Someone the shop buys from. What was bought there is found by the [name], as purchases from before there was a list have only that. */
data class Supplier(val id: String, val name: String, val phone: String = "", val email: String = "", val note: String = "")

/** Goods of a [purchase] that went back. [methodId] is how the money came back, or [UNPAID] when it comes off what the shop owes there. */
data class Return(
    val id: String, val purchase: String, val supplier: String, val lines: List<PurchaseLine>, val at: Long, val owner: String, val methodId: String, val cancelled: Boolean = false,
) {
    val total: Money get() = lines.sumOf { it.amount }
}

/** A picture of a paper that belongs to a purchase. The [image] is empty once it was taken away. */
data class Photo(val id: String, val of: String, val image: String, val at: Long)

private fun same(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

/** The names of all suppliers, those of the last purchases first. */
val Shop.supplierNames: List<String> get() =
    (purchases.values.sortedByDescending { it.at }.map { it.supplier } + suppliers.values.map { it.name }.sortedBy { it.lowercase() }).filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

fun Shop.supplier(name: String): Supplier? = suppliers.values.filter { same(it.name, name) }.minByOrNull { it.id }

/** Adds a supplier, or changes the one that was called [old]. A new name goes to all that was bought there. */
fun Shop.saveSupplier(old: String, new: Supplier): Shop {
    val clean = new.copy(name = new.name.trim(), phone = new.phone.trim(), email = new.email.trim(), note = new.note.trim())
    require(clean.name.isNotEmpty()) { "Enter a name" }
    require(clean.email.isEmpty() || isEmail(clean.email)) { "Enter an e-mail address, like name@example.com" }
    require(same(old, clean.name) || supplierNames.none { same(it, clean.name) }) { "${clean.name} is already a supplier" }
    val next = copy(suppliers = suppliers + (clean.id to clean))
    if (old.isEmpty() || old == clean.name) return next
    return next.copy(
        purchases = purchases.mapValues { (_, p) -> if (same(p.supplier, old)) p.copy(supplier = clean.name) else p },
        returns = returns.mapValues { (_, r) -> if (same(r.supplier, old)) r.copy(supplier = clean.name) else r },
    )
}

/** Decides from the installments whether a purchase is paid. Versions before 0.19 only look at that. */
internal fun Purchase.balanced(): Purchase {
    val money = installments.active
    if (money.isEmpty()) return if (installments.isEmpty()) this else copy(methodId = UNPAID)
    return copy(methodId = if (money.sumOf { it.amount } < total) UNPAID else money.groupBy { it.methodId }.maxBy { (_, list) -> list.sumOf { it.amount } }.key)
}

/** With the rest that a version before 0.19 paid as an installment too. */
internal fun Purchase.withInstallments(): Purchase {
    val rest = total - installments.active.sumOf { it.amount }
    return if (methodId == UNPAID || installments.active.isEmpty() || rest <= 0) this else copy(installments = (installments + Installment("paid-rest", methodId, rest, at, owner)).inOrder())
}

/** Money that left the shop for a purchase. */
data class PaidOut(val at: Long, val by: String, val methodId: String, val amount: Money)

fun Purchase.paidOut(): List<PaidOut> {
    if (cancelled) return emptyList()
    val money = installments.active
    val rest = if (methodId == UNPAID) 0 else total - money.sumOf { it.amount }
    return money.map { PaidOut(it.at, it.by, it.methodId, it.amount) } + if (rest > 0) listOf(PaidOut(at, owner, methodId, rest)) else emptyList()
}

/** What the shop owes a supplier: what is [left] of each purchase once returned goods came off, the oldest first. */
data class SupplierAccount(val name: String, val left: List<Pair<Purchase, Money>>, /** What the supplier owes the shop. */ val credit: Money) {
    val owed: Money get() = left.sumOf { it.second }
}

fun Shop.supplierAccount(name: String): SupplierAccount {
    val credits = returns.values.filter { !it.cancelled && it.methodId == UNPAID && same(it.supplier, name) }
    val left = purchases.values.filter { it.due > 0 && same(it.supplier, name) }.sortedWith(compareBy({ it.at }, { it.id })).map { it to it.due }.toMutableList()
    var credit = 0L
    // What went back comes off its own purchase first.
    for ((purchase, list) in credits.groupBy { it.purchase }) {
        val i = left.indexOfFirst { it.first.id == purchase }
        val sum = list.sumOf { it.total }
        val off = if (i < 0) 0 else minOf(sum, left[i].second)
        if (i >= 0) left[i] = left[i].first to left[i].second - off
        credit += sum - off
    }
    val rest = left.map { (p, owed) -> minOf(credit, owed).let { credit -= it; p to owed - it } }
    return SupplierAccount(name, rest.filter { it.second > 0 }, credit)
}

/** What is still to be paid for one purchase. */
fun Shop.leftOf(p: Purchase): Money = supplierAccount(p.supplier).left.firstOrNull { it.first.id == p.id }?.second ?: 0

/** Every supplier with what the shop owes them, the largest first. */
fun Shop.supplierAccounts(): List<SupplierAccount> = supplierNames.map { supplierAccount(it) }.sortedByDescending { it.owed }

private fun Shop.pay(p: Purchase, methodId: String, amount: Money, stamp: Stamp) =
    copy(purchases = purchases + (p.id to p.copy(installments = (p.installments + Installment(stamp.id, methodId, amount, stamp.at, stamp.user)).inOrder()).balanced()))

private fun Shop.checkPayment(methodId: String, amount: Money, owed: Money) {
    require(methods[methodId]?.disabled == false) { "Choose how it was paid" }
    require(amount > 0) { "Enter the amount, like 25.50" }
    require(amount <= owed) { "Only ${formatMoney(owed)} is left to pay" }
}

/** Records money that went to the supplier for one purchase: all that is left, or a part of it. */
fun Shop.payPurchase(id: String, methodId: String, stamp: Stamp, amount: Money = leftOf(purchases.getValue(id))): Shop {
    val old = purchases.getValue(id)
    require(!old.cancelled && leftOf(old) > 0) { "This purchase is already paid" }
    checkPayment(methodId, amount, leftOf(old))
    return pay(old, methodId, amount, stamp)
}

/** Pays a supplier one amount. The oldest purchase is paid first. */
fun Shop.paySupplier(name: String, amount: Money, methodId: String, stamp: Stamp): Shop {
    val account = supplierAccount(name)
    checkPayment(methodId, amount, account.owed)
    var left = amount
    return account.left.fold(this) { shop, (p, owed) ->
        val part = minOf(left, owed)
        left -= part
        if (part == 0L) shop else shop.pay(p, methodId, part, stamp)
    }
}

/** Takes back what was recorded as paid with [stampId]. */
fun Shop.cancelSupplierPayment(stampId: String): Shop = copy(purchases = purchases.mapValues { (_, p) ->
    if (p.installments.none { it.id == stampId && !it.cancelled }) p else p.copy(installments = p.installments.map { if (it.id == stampId) it.copy(cancelled = true) else it }).balanced()
})

/** How many of each line of a purchase can still go back. */
fun Shop.returnable(p: Purchase): List<PurchaseLine> {
    val back = returns.values.filter { it.purchase == p.id && !it.cancelled }.flatMap { it.lines }.groupBy { it.code to it.cost }.mapValues { (_, l) -> l.sumOf { it.qty } }.toMutableMap()
    return p.lines.map { l -> minOf(l.qty, back[l.code to l.cost] ?: 0).let { back[l.code to l.cost] = (back[l.code to l.cost] ?: 0) - it; l.copy(qty = l.qty - it) } }.filter { it.qty > 0 }
}

private fun Return.moves(back: Boolean) = lines.mapIndexed { i, l -> Move("${Cause.RETURNED.start}$id-$i" + if (back) "-back" else "", l.code, if (back) l.qty else -l.qty, at) }

fun Shop.returnGoods(purchaseId: String, lines: List<PurchaseLine>, methodId: String, stamp: Stamp): Shop {
    val from = purchases.getValue(purchaseId)
    val most = returnable(from)
    require(!from.cancelled) { "This purchase is cancelled" }
    require(lines.isNotEmpty()) { "Enter how many go back" }
    for (l in lines) require(l.qty in 1..most.filter { it.code == l.code && it.cost == l.cost }.sumOf { it.qty }) { "You can't return that many ${l.name}" }
    require(methodId == UNPAID || methods[methodId]?.disabled == false) { "Choose how you get the money back" }
    val new = Return(stamp.id, purchaseId, from.supplier, lines, stamp.at, stamp.user, methodId)
    return copy(returns = returns + (new.id to new), moves = moves + new.moves(back = false).associateBy { it.id })
}

fun Shop.cancelReturn(id: String): Shop {
    val old = returns.getValue(id)
    require(!old.cancelled) { "This is already cancelled" }
    return copy(returns = returns + (id to old.copy(cancelled = true)), moves = moves + old.moves(back = true).associateBy { it.id })
}

/** What one of an item cost at a supplier the last time. */
data class Offered(val supplier: String, val cost: Money, val at: Long)

/** What an item cost everywhere it was bought, the cheapest first. */
fun Shop.offersOf(code: String): List<Offered> = purchases.values.filter { !it.cancelled }.sortedByDescending { it.at }
    .flatMap { p -> p.lines.filter { it.code == code && it.cost > 0 }.map { Offered(p.supplier, it.cost, p.at) } }
    .distinctBy { it.supplier.lowercase() }.sortedBy { it.cost }

/** The same in a few words, to see while buying. */
fun Shop.offerText(code: String): String {
    val all = offersOf(code)
    val last = all.maxByOrNull { it.at } ?: return ""
    fun Offered.text() = formatMoney(cost) + if (supplier.isEmpty()) "" else " at $supplier"
    return "Last ${last.text()}" + if (all.first().cost < last.cost) ", cheapest ${all.first().text()}" else ""
}

/** The pictures that belong to a purchase. */
fun Shop.photosOf(purchaseId: String): List<Photo> = photos.values.filter { it.of == purchaseId && it.image.isNotEmpty() }.sortedBy { it.at }

/** How large a picture may be as text, so that a slow connection can still take it. */
const val MAX_PHOTO = 90_000

fun Shop.attach(purchaseId: String, image: String, stamp: Stamp): Shop {
    require(purchaseId in purchases) { "This purchase is no longer here" }
    require(image.length <= MAX_PHOTO) { "This picture is too large" }
    return copy(photos = photos + (stamp.id to Photo(stamp.id, purchaseId, image, stamp.at)))
}

fun Shop.detach(photoId: String): Shop = copy(photos = photos + (photoId to photos.getValue(photoId).copy(image = "")))
