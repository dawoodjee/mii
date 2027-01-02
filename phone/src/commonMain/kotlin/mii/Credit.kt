package mii

/**
 * Money that came in for a bill after it was closed, or went out for a purchase. It stays once it is there, also when it is
 * [cancelled]: two phones can each add theirs without a connection, and the same one never counts twice.
 */
data class Installment(val id: String, val methodId: String, val amount: Money, val at: Long, val by: String, val cancelled: Boolean = false)

private val IN_ORDER = compareBy<Installment>({ it.at }, { it.id })

internal fun List<Installment>.inOrder(): List<Installment> = sortedWith(IN_ORDER)

val List<Installment>.active: List<Installment> get() = filter { !it.cancelled }

/** What two phones know together. Each payment keeps the change that [local] made to it since [base], and once cancelled it stays so. */
internal fun joinInstallments(base: List<Installment>, local: List<Installment>, remote: List<Installment>): List<Installment> {
    val (before, mine, theirs) = listOf(base, local, remote).map { list -> list.associateBy { it.id } }
    return (theirs.keys + mine.keys).map { id ->
        val a = mine[id]
        val b = theirs[id]
        if (a == null) b!! else if (b == null) a else (if (a != before[id]) a else b).copy(cancelled = a.cancelled || b.cancelled)
    }.inOrder()
}

private fun parts(money: List<Installment>) = money.groupBy { it.methodId }.map { (id, list) -> Payment(id, list.sumOf { it.amount }) }

private fun Sale.owed() = copy(methodId = UNPAID, settledAt = null, cashier = "", payments = emptyList())

/** Whether the installments cover the bill decides whether it is paid. Versions before 0.19 only look at that. */
internal fun Sale.balanced(): Sale {
    if (isOpen) return this
    val money = installments.active
    if (money.isEmpty()) return if (settledAt == null) this else owed()
    if (money.sumOf { it.amount } < total) return owed()
    val parts = parts(money)
    return copy(methodId = parts.maxBy { it.amount }.methodId, payments = if (parts.size == 1) emptyList() else parts, settledAt = money.last().at, cashier = money.last().by)
}

/** The same sale with all its money as installments, to join it with another phone's. A version before 0.19 records money without them. */
internal fun Sale.withInstallments(): Sale {
    if (isOpen || isUnpaid) return this
    val money = installments.active
    val rest = total - money.sumOf { it.amount }
    val more = if (money.isEmpty()) parts else if (rest > 0) listOf(Payment(methodId ?: "", rest)) else emptyList()
    return if (more.isEmpty()) this else copy(installments = (installments + more.mapIndexed { i, p -> Installment("paid-$paidAt-$i", p.methodId, p.amount, paidAt!!, takenBy) }).inOrder())
}

/**
 * A sale as it counts in a report: the part of its money that came in at one time, or the part that is still owed. Only one
 * of them [isWhole], which is the one that what was sold counts with.
 */
data class Entry(val sale: Sale, val at: Long, val amount: Money, val isPaid: Boolean, val parts: List<Payment>, val by: String, val isWhole: Boolean)

/** Every bit of the sale's money once: on the moment it came in, or while it is owed, on the one the sale was closed. */
fun Sale.entries(): List<Entry> {
    if (isOpen) return emptyList()
    val money = installments.active
    if (money.isEmpty()) return listOf(if (isUnpaid) Entry(this, closedAt!!, total, false, emptyList(), "", true) else Entry(this, paidAt!!, total, true, parts, takenBy, true))
    val rest = total - money.sumOf { it.amount }
    val came = money.groupBy { it.at to it.by }.map { (key, list) -> Entry(this, key.first, list.sumOf { it.amount }, true, parts(list), key.second, false) } +
        if (rest > 0 && !isUnpaid) listOf(Entry(this, paidAt!!, rest, true, listOf(Payment(methodId ?: "", rest)), takenBy, false)) else emptyList()
    return if (isUnpaid && rest > 0) came + Entry(this, closedAt!!, rest, false, emptyList(), "", true) else came.dropLast(1) + came.last().copy(isWhole = true)
}

fun Shop.methodLabel(entry: Entry): String = if (entry.isPaid) entry.parts.joinToString(" + ") { methodLabel(it.methodId) } else "Unpaid"

/** True for a bill that was owed at some time, which is what an account is about. */
val Sale.wasOwed: Boolean get() = !isOpen && (isUnpaid || settledAt != null || installments.active.isNotEmpty())

private fun Shop.change(sale: Sale) = copy(sales = sales + (sale.id to sale))

private fun Shop.checked(paid: List<Payment>): List<Payment> {
    // The same method twice is one payment: it is also one amount to look for in that account.
    val parts = paid.groupBy { it.methodId }.map { (id, list) -> Payment(id, list.sumOf { it.amount }) }
    require(parts.isNotEmpty() && parts.all { methods[it.methodId]?.disabled == false }) { "Choose how it was paid" }
    return parts
}

private fun installments(paid: List<Payment>, at: Long, by: String, id: String) = paid.mapIndexed { i, p -> Installment("$id-$i", p.methodId, p.amount, at, by) }

/** Records money for a bill that is owed: all of it or a part. What is left stays owed. [id] makes sure that it counts once. */
fun Shop.settle(saleId: String, paid: List<Payment>, at: Long, by: String = "", id: String = "$at-$by"): Shop {
    val sale = sales.getValue(saleId)
    require(sale.isUnpaid) { "This sale is already paid" }
    val parts = checked(paid)
    val sum = parts.sumOf { it.amount }
    require(parts.all { it.amount > 0 } || sale.due == 0L) { "Enter the amount, like 25.50" }
    require(sum <= sale.due) { "${formatMoney(sum - sale.due)} too much" }
    return change(sale.copy(installments = (sale.installments + installments(parts, at, by, id)).inOrder()).balanced())
}

fun Shop.settle(saleId: String, methodId: String, at: Long, by: String = ""): Shop = settle(saleId, listOf(Payment(methodId, sales.getValue(saleId).due)), at, by)

/** Closes an open sale of which only a part is paid now. The rest is owed. */
fun Shop.payPart(saleId: String, paid: List<Payment>, at: Long, by: String, id: String): Shop {
    checked(paid)
    require(paid.sumOf { it.amount } in 1..<sales.getValue(saleId).total) { "Enter a part of ${formatMoney(sales.getValue(saleId).total)}" }
    return pay(saleId, UNPAID, at).settle(saleId, paid, at, by, id)
}

/** Takes one amount for everything a customer owes. The oldest bill is paid first. */
fun Shop.payBills(customerId: String, amount: Money, methodId: String, stamp: Stamp): Shop {
    val bills = unpaidSales.filter { it.customerId == customerId && it.due > 0 }
    val owed = bills.sumOf { it.due }
    require(amount > 0) { "Enter the amount, like 25.50" }
    require(amount <= owed) { "Only ${formatMoney(owed)} is owed" }
    var left = amount
    return bills.fold(this) { shop, bill ->
        val part = minOf(left, bill.due)
        left -= part
        if (part == 0L) shop else shop.settle(bill.id, listOf(Payment(methodId, part)), stamp.at, stamp.user, stamp.id)
    }
}

/** Takes back payments that were recorded by mistake. They stay in the history as cancelled. */
fun Shop.cancelInstallments(saleId: String, which: (Installment) -> Boolean): Shop {
    val sale = sales.getValue(saleId)
    return change(sale.copy(installments = sale.installments.map { if (which(it)) it.copy(cancelled = true) else it }).balanced())
}

/** Undoes what was recorded as [stampId], on every bill that it was for. */
fun Shop.undoPayment(stampId: String): Shop = sales.values.filter { s -> s.installments.any { !it.cancelled && it.id.startsWith("$stampId-") } }
    .fold(this) { shop, sale -> shop.cancelInstallments(sale.id) { it.id.startsWith("$stampId-") } }

/** Undoes [settle] as a whole. */
fun Shop.unsettle(saleId: String): Shop {
    val sale = sales.getValue(saleId)
    return if (sale.installments.active.isEmpty()) change(sale.owed()) else cancelInstallments(saleId) { true }
}

/** Corrects how one of the payments came in. */
fun Shop.changeInstallment(saleId: String, id: String, methodId: String): Shop {
    val sale = sales.getValue(saleId)
    checked(listOf(Payment(methodId, 0)))
    return change(sale.copy(installments = sale.installments.map { if (it.id == id) it.copy(methodId = methodId) else it }).balanced())
}

/** The same for a bill that was paid at one moment, now perhaps in several ways. */
internal fun replaceInstallments(sale: Sale, paid: List<Payment>): Sale {
    val old = sale.installments.active
    require(old.distinctBy { it.at }.size == 1) { "It was paid at different times. Tap the payment that is wrong." }
    val kept = sale.installments.map { one ->
        val i = old.indexOf(one)
        if (i < 0) one else paid.getOrNull(i)?.let { one.copy(methodId = it.methodId, amount = it.amount) } ?: one.copy(cancelled = true)
    }
    val more = paid.drop(old.size).mapIndexed { i, p -> Installment("${old[0].id}+$i", p.methodId, p.amount, old[0].at, old[0].by) }
    return sale.copy(installments = (kept + more).inOrder()).balanced()
}

// What customers may owe, and for how long

/** How many days a customer has to pay when nobody said otherwise. */
const val USUAL_DAYS = 30

private const val DAY = 86_400_000L

val Customer.daysToPay: Int get() = days ?: USUAL_DAYS

/** [limit] and [days] are null for no limit and the usual time. */
fun Shop.saveCredit(customerId: String, limit: Money?, days: Int?): Shop {
    require(customerId != WALK_IN) { "A walk-in can't owe anything. Choose a name first." }
    require(days == null || days in 0..3650) { "Enter a number of days, like 14" }
    return copy(customers = customers + (customerId to customers.getValue(customerId).copy(limit = limit, days = days)))
}

fun Shop.owedBy(customerId: String): Money = unpaidSales.filter { it.customerId == customerId }.sumOf { it.due }

/** Why this customer may not owe [more], or null when they may. */
fun Shop.overLimit(customerId: String, more: Money): String? {
    val customer = customers[customerId] ?: return null
    val limit = customer.limit ?: return null
    val then = owedBy(customerId) + more
    return if (more <= 0 || then <= limit) null else "${customer.name} may owe up to ${formatMoney(limit)}, and this makes it ${formatMoney(then)}."
}

/** True when this bill should have been paid by [now]. */
fun Shop.isOverdue(sale: Sale, now: Long): Boolean = sale.isUnpaid && sale.due > 0 && sale.closedAt!! + (customers[sale.customerId]?.daysToPay ?: USUAL_DAYS) * DAY < now

fun Shop.overdue(statement: Statement, now: Long): Money = statement.sales.filter { isOverdue(it, now) }.sumOf { it.due }

/** A bill (above zero) or a payment (below) in a customer's account, and what they owed after it. */
data class AccountLine(val at: Long, val sale: Sale, val amount: Money, val balance: Money, val method: String = "")

data class Account(val customer: Customer, val lines: List<AccountLine>) {
    /** Below zero when more was paid than was owed. */
    val balance: Money get() = lines.lastOrNull()?.balance ?: 0
}

/** Everything a customer was given on credit and paid for before [until], the oldest first. What was paid at once is not in it. */
fun Shop.account(customerId: String, until: Long = Long.MAX_VALUE): Account {
    val lines = sales.values.filter { it.customerId == customerId && it.wasOwed && it.closedAt!! < until }.flatMap { sale ->
        listOf(AccountLine(sale.closedAt!!, sale, sale.total, 0)) +
            sale.entries().filter { it.isPaid && it.at < until }.map { e -> AccountLine(e.at, sale, -e.amount, 0, e.parts.joinToString(" + ") { receiptLabel(it.methodId) }) }
    }.sortedWith(compareBy({ it.at }, { it.amount < 0 }, { it.sale.id }))
    var sum = 0L
    return Account(customers[customerId] ?: Customer(customerId, "Customer"), lines.map { sum += it.amount; it.copy(balance = sum) })
}

/** Who owed something at the moment [until], the one who owed most first. */
fun Shop.owedOn(until: Long): List<Account> = sales.values.filter { it.wasOwed }.map { it.customerId }.distinct().map { account(it, until) }
    .filter { it.balance > 0 }.sortedWith(compareBy({ -it.balance }, { it.customer.name.lowercase() }))

/** What a customer paid, at the till or later, the last one first. */
fun Shop.paymentsOf(customerId: String): List<Entry> = sales.values.filter { it.customerId == customerId }.flatMap { it.entries() }.filter { it.isPaid }.sortedByDescending { it.at }

/** Everyone but the walk-in, by name. */
fun Shop.customersLike(text: String): List<Customer> = customers.values.filter { c -> c.id != WALK_IN && listOf(c.name, c.phone, c.email).any { it.contains(text.trim(), ignoreCase = true) } }
    .sortedWith(compareBy({ it.name.lowercase() }, { it.id }))

/** [on] says of which day it is, when it is not of now. */
fun Account.asPdf(shop: String, on: String, dateTime: (Long) -> Pair<String, String>, paper: Paper = PHONE): ByteArray {
    val pdf = Pdf(paper)
    if (shop.isNotEmpty()) pdf.line(shop, bold = true)
    pdf.line("Statement", size = 22, bold = true)
    pdf.line(customer.name)
    pdf.line(on, size = 11, quiet = true)
    pdf.gap(10); pdf.rule(); pdf.gap(4)
    for (l in lines) {
        pdf.keep(40)
        pdf.line(if (l.amount < 0) "Paid, ${l.method}" else "Bill No. ${l.sale.number}", formatMoney(l.amount))
        pdf.line(dateTime(l.at).first, "Owed ${formatMoney(l.balance)}", size = 11, quiet = true)
    }
    pdf.gap(8); pdf.rule(); pdf.gap(4)
    pdf.line("To pay", formatMoney(maxOf(0, balance)), size = 17, bold = true)
    if (balance < 0) pdf.line("Paid too much", formatMoney(-balance))
    pdf.gap(10)
    pdf.paragraph("Made with Mii, the till on your phone. This is not a tax invoice.")
    return pdf.bytes()
}

fun Account.message(shop: String): String = buildString {
    if (shop.isNotEmpty()) append("*${plainForChat(shop)}*\n")
    append("Hello ${plainForChat(customer.name)},\nHere is your statement.\n\nTo pay: ${formatMoney(maxOf(0, balance))}")
}
