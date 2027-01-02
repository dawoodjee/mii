package mii

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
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
internal fun App.withMethod(then: () -> Unit) = if (shop.activeMethods.isEmpty()) editMethod(null, then) else then()

private fun App.moment(at: Long) = if (at >= today) time(at) else shortDate(phone.dateTime(at).first, phone.dateTime(today).first)

/** A line of a list with an amount. What was cancelled no longer counts, so it shows none. */
@Composable
private fun Spent(title: String, detail: String, amount: Money, cancelled: Boolean, open: () -> Unit) =
    Choice(title, detail, if (cancelled) "" else formatMoney(amount), action = open)

// Goods that came in. They add to the stock, where a count replaces it.

internal fun App.purchases(): Unit = show("Purchases") { _ ->
    var all by remember { mutableStateOf(false) }
    Pill("New purchase", Modifier.fillMaxWidth(), strong = true) { withMethod { newPurchase() } }
    Pills {
        if (shop.supplierNames.isNotEmpty()) Pill("Suppliers") { suppliers() }
        Pill("Shopping list") { shoppingList() }
    }
    val list = shop.purchases.values.sortedByDescending { it.at }
    if (list.isEmpty()) Note("Record what you buy, and it is added to your stock.")
    Column {
        for (p in if (all) list else list.take(10)) Spent(
            p.supplier.ifEmpty { "Purchase" },
            dots(moment(p.at), if (p.cancelled) "Cancelled" else if (p.methodId == UNPAID && p.installments.active.isNotEmpty()) "${formatMoney(shop.leftOf(p))} left to pay" else shop.spendingLabel(p.methodId), p.lines.joinToString { "${it.qty} ${it.name}" }),
            p.total, p.cancelled,
        ) { purchaseDetails(p.id) }
    }
    if (!all && list.size > 10) Link("Show all ${list.size}") { all = true }
}

private class Bought(val item: Item, cost: String, val many: Int? = null) {
    val qty = TextFieldState(many?.toString() ?: "")
    val cost = TextFieldState(cost)
}

internal fun App.newPurchase(low: List<Low> = emptyList()): Unit = show("New purchase") { close ->
    if (shop.activeItems.isEmpty()) {
        Say("Add items first, then record what you buy.")
        Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
        return@show
    }
    val supplier = rememberTextFieldState()
    val reference = rememberTextFieldState()
    var rows by remember { mutableStateOf(low.map { Bought(it.item, shop.lastCost(it.item.code)?.let(::priceText) ?: "", it.qty) }) }
    var paid by remember { mutableStateOf("") }
    Field("Supplier (optional)", supplier, hint = "Shoprite")
    val known = shop.supplierNames.take(6)
    if (known.isNotEmpty()) Pills { for (s in known) Pill(s) { supplier.setTextAndPlaceCursorAtEnd(s) } }
    Field("Invoice number (optional)", reference)
    for (row in rows) key(row) {
        Column(Modifier.fillMaxWidth().border(1.dp, Moss.line, RoundedCornerShape(14.dp)).padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Say(row.item.name, Modifier.weight(1f), bold = true)
                Link("Remove", label = "Remove ${row.item.name}") { rows = rows - row }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Field("How many (${row.item.uom})", row.qty, Modifier.weight(1f), keyboard = KeyboardType.Number, focus = row.many == null)
                Field("Cost of one", row.cost, Modifier.weight(1f), keyboard = KeyboardType.Decimal, last = true)
            }
            shop.offerText(row.item.code).let { if (it.isNotEmpty()) Note(it, Modifier.padding(top = 8.dp)) }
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

private fun App.purchaseDetails(id: String): Unit = show(shop.purchases.getValue(id).supplier.ifEmpty { "Purchase" }) { close ->
    val p = shop.purchases.getValue(id)
    val left = shop.leftOf(p)
    Note(dots("${phone.dateTime(p.at).first} ${time(p.at)}", p.reference, p.owner, if (p.cancelled) "Cancelled" else if (left > 0 && left < p.total) "Partly paid" else shop.spendingLabel(p.methodId)))
    Column { for (l in p.lines) Columns("${l.qty} × ${l.name}", listOf(formatMoney(l.amount))) }
    Sum(p.total)
    val back = shop.returns.values.filter { it.purchase == id }.sortedBy { it.at }
    Column {
        for (m in p.installments.active) Choice("Paid, ${shop.methodLabel(m.methodId)}", dots(whenText(m.at), m.by), formatMoney(m.amount)) { paidDetails(m) { purchaseDetails(id) } }
        for (r in back) Spent("Returned" + if (r.cancelled) ", cancelled" else "", dots(whenText(r.at), r.lines.joinToString { "${it.qty} ${it.name}" }), r.total, r.cancelled) { returnDetails(r) }
    }
    val photos = shop.photosOf(id)
    if (photos.isNotEmpty()) Pills {
        for (photo in photos) picture(photo.image)?.let {
            Image(it, "Open the photo", Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button) { photoDetails(photo) }, contentScale = ContentScale.Crop)
        }
    }
    if (p.cancelled) return@show
    if (left > 0) {
        if (left != p.total) Sum(left, "Still to pay")
        var paid by remember { mutableStateOf("") }
        val amount = rememberTextFieldState()
        MethodPills(shop, "Paid since then?", later = false, paid) { paid = it }
        Fold("Only a part") { Field("Amount", amount, keyboard = KeyboardType.Decimal, last = true) }
        Submit("Mark as paid", this@purchaseDetails) {
            val sum = if (amount.value.isBlank()) left else price(amount.value, "amount")
            till.payPurchase(id, paid, sum)
            close()
            say("Paid ${formatMoney(sum)}" + if (sum < left) ". ${formatMoney(left - sum)} left" else "")
        }
    }
    val choose = photoPicker { photo -> act { till.attach(id, phone.paperPhoto(photo)) } }
    Link(if (photos.isEmpty()) "Add a photo of the receipt" else "Add another photo", Modifier.fillMaxWidth(), action = choose)
    if (!rules.stock && shop.returnable(p).isNotEmpty()) Link("Return goods", Modifier.fillMaxWidth()) { returnGoods(p) }
    Link("Cancel this purchase", Modifier.fillMaxWidth()) {
        show("Cancel this purchase?") { done ->
            Say("Its items leave your stock again. It stays in the list as cancelled.")
            Submit("Cancel purchase", this@purchaseDetails) { till.cancelPurchase(id); done(); say("Purchase cancelled") }
        }
    }
}

private fun App.photoDetails(photo: Photo): Unit = show("Photo") { _ ->
    picture(photo.image)?.let { Image(it, "Photo of the receipt", Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth) }
    Link("Remove this photo", Modifier.fillMaxWidth()) { act { till.detach(photo.id); purchaseDetails(photo.of) } }
}

/** A payment to a supplier. One amount can be for several purchases, and is taken back as one. */
private fun App.paidDetails(m: Installment, then: () -> Unit): Unit = show("Payment") { _ ->
    val all = remember { shop.purchases.values.flatMap { it.installments.active }.filter { it.id == m.id } }
    Big(formatMoney(all.sumOf { it.amount }))
    Note(dots(whenText(m.at), shop.methodLabel(m.methodId), m.by))
    if (all.size > 1) Note("For ${all.size} purchases together.")
    Link("Take this payment off", Modifier.fillMaxWidth()) { act { till.cancelSupplierPayment(m.id); then(); say("Taken off") } }
}

private fun App.returnGoods(p: Purchase): Unit = show("Return goods") { close ->
    val rows = remember { shop.returnable(p).map { it to TextFieldState() } }
    val owed = shop.leftOf(p) > 0
    var how by remember { mutableStateOf(if (owed) UNPAID else "") }
    Note("Enter how many go back. They leave your stock.")
    for ((l, field) in rows) Field("${l.name} (${l.qty} at most)", field, keyboard = KeyboardType.Number)
    Note("How do you get the money back?")
    Pills { for ((id, name) in listOf(UNPAID to if (owed) "Off what I owe" else "Later") + shop.activeMethods.map { it.id to it.label }) Pill(name, on = id == how) { how = id } }
    Submit("Return them", this@returnGoods) {
        till.returnGoods(p.id, rows.filter { it.second.value.isNotBlank() }.map { (l, field) -> l.copy(qty = count(field.value)) }.filter { it.qty > 0 }, how)
        till.note("return")
        close()
        say("Returned. They left your stock.")
    }
}

private fun App.returnDetails(r: Return): Unit = show("Returned goods") { close ->
    Note(dots(whenText(r.at), if (r.methodId == UNPAID) "Off what you owe" else shop.methodLabel(r.methodId), r.owner, if (r.cancelled) "Cancelled" else ""))
    Column { for (l in r.lines) Columns("${l.qty} × ${l.name}", listOf(formatMoney(l.amount))) }
    if (!r.cancelled) Link("Cancel this return", Modifier.fillMaxWidth()) { act { till.cancelReturn(r.id); close(); say("Return cancelled") } }
}

// Suppliers

internal fun App.suppliers(): Unit = show("Suppliers") { _ ->
    val all = remember(shop) { shop.supplierAccounts() }
    val owed = all.sumOf { it.owed }
    Big(if (owed > 0) "You owe ${formatMoney(owed)}" else "You owe nothing")
    Column { for (a in all) Choice(a.name, shop.supplier(a.name)?.phone ?: "", if (a.owed > 0) formatMoney(a.owed) else "") { supplier(a.name) } }
    Link("Add supplier", Modifier.fillMaxWidth()) { editSupplier("") }
}

private fun App.supplier(name: String): Unit = show(name) { _ ->
    val a = shop.supplierAccount(name)
    val about = shop.supplier(name)
    Big(if (a.owed > 0) "You owe ${formatMoney(a.owed)}" else if (a.credit > 0) "They owe you ${formatMoney(a.credit)}" else "You owe nothing")
    Note(dots(about?.phone, about?.email, about?.note).ifEmpty { "No number or e-mail address" })
    if (a.owed > 0) Pill("Pay ${a.name}", Modifier.fillMaxWidth(), strong = true) { withMethod { paySupplier(a) } }
    Pill("Change details", Modifier.fillMaxWidth()) { editSupplier(name) }
    Column {
        for (p in shop.purchases.values.filter { it.supplier.equals(name, ignoreCase = true) }.sortedByDescending { it.at }.take(30)) {
            val left = shop.leftOf(p)
            Spent(whenText(p.at), dots(if (p.cancelled) "Cancelled" else if (left > 0) "${formatMoney(left)} left to pay" else "", p.lines.joinToString { "${it.qty} ${it.name}" }), p.total, p.cancelled) { purchaseDetails(p.id) }
        }
    }
}

private fun App.paySupplier(a: SupplierAccount): Unit = show("Pay ${a.name}") { _ ->
    val amount = rememberTextFieldState(priceText(a.owed))
    var paid by remember { mutableStateOf("") }
    Field("Amount", amount, keyboard = KeyboardType.Decimal, last = true, replace = true)
    MethodPills(shop, "How did you pay?", later = false, paid) { paid = it }
    if (a.left.size > 1) Note("The oldest purchase is paid first.")
    Submit("Save payment", this@paySupplier) {
        val sum = price(amount.value, "amount")
        till.paySupplier(a.name, sum, paid)
        supplier(a.name)
        say("Paid ${formatMoney(sum)}")
    }
}

private fun App.editSupplier(old: String): Unit = show(if (old.isEmpty()) "New supplier" else old) { _ ->
    val now = shop.supplier(old)
    val name = rememberTextFieldState(old)
    val number = rememberTextFieldState(now?.phone ?: "")
    val email = rememberTextFieldState(now?.email ?: "")
    val about = rememberTextFieldState(now?.note ?: "")
    Field("Name", name, focus = old.isEmpty())
    Field("Phone (optional)", number, keyboard = KeyboardType.Phone)
    Field("E-mail (optional)", email, keyboard = KeyboardType.Email)
    Field("Note (optional)", about, hint = "Delivers on Mondays", last = true)
    Submit("Save", this@editSupplier) { till.saveSupplier(old, name.value, number.value, email.value, about.value); supplier(name.value.trim()) }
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
