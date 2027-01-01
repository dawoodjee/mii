package mii

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Pills to choose how something was paid, with [UNPAID] as the last one if [later]. */
@Composable
private fun MethodPills(shop: Shop, label: String, later: Boolean, now: String, choose: (String) -> Unit) {
    Note(label)
    Pills { for ((id, name) in shop.activeMethods.map { it.id to it.label } + if (later) listOf(UNPAID to "Not paid yet") else emptyList()) Pill(name, on = id == now) { choose(id) } }
}

/** Both need a way to pay, and a new shop has none yet. */
private fun App.withMethod(then: () -> Unit) = if (shop.activeMethods.isEmpty()) editMethod(null, then) else then()

private fun App.moment(at: Long) = if (at >= today) time(at) else shortDate(phone.dateTime(at).first, phone.dateTime(today).first)

/** A line of a list with an amount. What was cancelled no longer counts, so it shows none. */
@Composable
private fun Spent(title: String, detail: String, amount: Money, cancelled: Boolean, open: () -> Unit) =
    Choice(title, detail, if (cancelled) "" else formatMoney(amount), action = open)

// Goods that came in. They add to the stock, where a count replaces it.

internal fun App.purchases(): Unit = show("Purchases") { _ ->
    var all by remember { mutableStateOf(false) }
    Pill("New purchase", Modifier.fillMaxWidth(), strong = true) { withMethod { newPurchase() } }
    val list = shop.purchases.values.sortedByDescending { it.at }
    if (list.isEmpty()) Note("Record what you buy, and it is added to your stock.")
    Column {
        for (p in if (all) list else list.take(10)) Spent(
            p.supplier.ifEmpty { "Purchase" },
            listOf(moment(p.at), if (p.cancelled) "Cancelled" else shop.spendingLabel(p.methodId), p.lines.joinToString { "${it.qty} ${it.name}" }).joinToString(" · "),
            p.total, p.cancelled,
        ) { purchaseDetails(p) }
    }
    if (!all && list.size > 10) Link("Show all ${list.size}") { all = true }
}

private class Bought(val item: Item, cost: String) {
    val qty = TextFieldState()
    val cost = TextFieldState(cost)
}

private fun App.newPurchase(): Unit = show("New purchase") { close ->
    if (shop.activeItems.isEmpty()) {
        Say("Add items first, then record what you buy.")
        Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
        return@show
    }
    val supplier = rememberTextFieldState()
    val reference = rememberTextFieldState()
    var rows by remember { mutableStateOf(emptyList<Bought>()) }
    var paid by remember { mutableStateOf("") }
    Field("Supplier (optional)", supplier, hint = "Shoprite")
    val known = shop.suppliers.take(6)
    if (known.isNotEmpty()) Pills { for (s in known) Pill(s) { supplier.setTextAndPlaceCursorAtEnd(s) } }
    Field("Invoice number (optional)", reference)
    for (row in rows) key(row) {
        Column(Modifier.fillMaxWidth().border(1.dp, Moss.line, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Say(row.item.name, Modifier.weight(1f), bold = true)
                Link("Remove", label = "Remove ${row.item.name}") { rows = rows - row }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("How many (${row.item.uom})", row.qty, Modifier.weight(1f), keyboard = KeyboardType.Number, focus = true)
                Field("Cost of one", row.cost, Modifier.weight(1f), keyboard = KeyboardType.Decimal, last = true)
            }
        }
    }
    Sum(rows.sumOf { (it.qty.value.trim().toIntOrNull() ?: 0) * (parseMoney(it.cost.value) ?: 0) })
    ItemPicker(shop, "Add what you bought") { item ->
        if (rows.any { it.item.code == item.code }) say("${item.name} is already in the list") else rows = rows + Bought(item, shop.lastCost(item.code)?.let(::priceText) ?: "")
    }
    MethodPills(shop, "How did you pay?", later = true, paid) { paid = it }
    Submit("Add to stock", this@newPurchase) {
        val lines = rows.map { PurchaseLine(it.item.code, it.item.name, it.item.uom, count(it.qty.value), price(it.cost.value, "cost of one ${it.item.name}")) }
        till.buy(supplier.value, reference.value, lines, paid)
        till.note("purchase")
        close()
        say("${countOf(lines.size, "item")} added to the stock")
    }
}

private fun App.purchaseDetails(p: Purchase): Unit = show(p.supplier.ifEmpty { "Purchase" }) { close ->
    Note(listOf("${phone.dateTime(p.at).first} ${time(p.at)}", p.reference, p.owner, if (p.cancelled) "Cancelled" else shop.spendingLabel(p.methodId)).filter { it.isNotEmpty() }.joinToString(" · "))
    Column { for (l in p.lines) Columns("${l.qty} × ${l.name}", listOf(formatMoney(l.amount))) }
    Sum(p.total)
    if (p.cancelled) return@show
    if (p.methodId == UNPAID) {
        var paid by remember { mutableStateOf("") }
        MethodPills(shop, "Paid since then?", later = false, paid) { paid = it }
        Submit("Mark as paid", this@purchaseDetails) { till.payPurchase(p.id, paid); close(); say("Paid ${formatMoney(p.total)}") }
    }
    Link("Cancel this purchase", Modifier.fillMaxWidth()) {
        show("Cancel this purchase?") { done ->
            Say("Its items leave your stock again. It stays in the list as cancelled.")
            Submit("Cancel purchase", this@purchaseDetails) { till.cancelPurchase(p.id); done(); say("Purchase cancelled") }
        }
    }
}

// Small money that goes out of the drawer, on the page where everyone can find it.

@Composable
internal fun PettyCash(app: App) = Section("Petty cash") {
    val today = app.shop.spentIn(app.today, Long.MAX_VALUE)
    Note(if (today.isEmpty()) "Nothing spent today." else "Spent today: ${formatMoney(today.sumOf { it.amount })}")
    Pills {
        Pill("Record an expense") { app.withMethod { app.newExpense() } }
        if (app.shop.expenses.isNotEmpty()) Pill("See all") { app.expenses() }
    }
}

private fun App.newExpense(): Unit = show("Petty cash") { close ->
    val amount = rememberTextFieldState()
    val category = rememberTextFieldState()
    val note = rememberTextFieldState()
    var paid by remember { mutableStateOf("") }
    Field("Amount", amount, keyboard = KeyboardType.Decimal, focus = true)
    Field("What for", category, hint = "Transport")
    Pills { for (c in shop.expenseCategories) Pill(c) { category.setTextAndPlaceCursorAtEnd(c) } }
    Field("Note (optional)", note, hint = "Taxi to the market", last = true)
    MethodPills(shop, "Where did the money come from?", later = false, paid) { paid = it }
    Submit("Save", this@newExpense) {
        val sum = price(amount.value, "amount")
        till.spend(category.value, note.value, sum, paid)
        till.note("expense")
        close()
        say("${formatMoney(sum)} recorded")
    }
}

private fun App.expenses(): Unit = show("Petty cash") { _ ->
    var all by remember { mutableStateOf(false) }
    val list = shop.expenses.values.sortedByDescending { it.at }
    Column {
        for (e in if (all) list else list.take(20)) Spent(
            e.category, listOf(moment(e.at), if (e.cancelled) "Cancelled" else shop.methodLabel(e.methodId), e.owner, e.note).filter { it.isNotEmpty() }.joinToString(" · "), e.amount, e.cancelled,
        ) { expenseDetails(e) }
    }
    if (!all && list.size > 20) Link("Show all ${list.size}") { all = true }
}

private fun App.expenseDetails(e: Expense): Unit = show(e.category) { close ->
    Say(formatMoney(e.amount), size = 20.sp, bold = true)
    Note(listOf("${phone.dateTime(e.at).first} ${time(e.at)}", shop.methodLabel(e.methodId), e.owner, if (e.cancelled) "Cancelled" else "").filter { it.isNotEmpty() }.joinToString(" · "))
    if (e.note.isNotEmpty()) Say(e.note)
    if (!e.cancelled && isAdmin) Link("Cancel this expense", Modifier.fillMaxWidth()) { act { till.cancelExpense(e.id); close(); say("Expense cancelled") } }
    else if (!e.cancelled) Note("Wrong? An admin can cancel it.")
}
