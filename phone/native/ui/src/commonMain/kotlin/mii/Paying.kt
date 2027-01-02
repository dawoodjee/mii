package mii

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Asks how it was paid. There is no default, so a sale is never recorded under the wrong method by accident. */
private fun App.askMethod(
    sale: Sale, unpaid: (() -> Unit)?, title: String = "How was ${formatMoney(sale.owing)} paid?", part: Boolean = false, then: (List<Payment>, change: Money) -> Unit,
): Unit = show(title) { close ->
    MethodChoice(this@askMethod, sale, unpaid?.let { { close(); it() } }, part, { editMethod(null) { askMethod(sale, unpaid, title, part, then) } }, { split(sale, then) }) { paid, change ->
        close()
        then(listOf(paid), change)
    }
}

/** What is asked for now: what is left of a bill that is owed, and otherwise all of it. */
internal val Sale.owing: Money get() = if (isUnpaid) due else total

/** Takes one amount after the other until the whole bill is paid. */
private fun App.split(sale: Sale, then: (List<Payment>, change: Money) -> Unit): Unit = show("Split ${formatMoney(sale.owing)}") { close ->
    var parts by remember { mutableStateOf(emptyList<Payment>()) }
    fun left() = sale.owing - parts.sumOf { it.amount }
    val amount = rememberTextFieldState(priceText(left()))
    fun change(new: List<Payment>) { parts = new; amount.setTextAndPlaceCursorAtEnd(priceText(left())) }
    Say("${formatMoney(left())} left to pay", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, 20.sp, bold = true)
    if (parts.isNotEmpty()) Column {
        parts.forEachIndexed { i, p ->
            val name = shop.methodLabel(p.methodId)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Say(name, Modifier.weight(1f))
                Say(formatMoney(p.amount), Modifier.padding(horizontal = 8.dp), lines = 1)
                Link("Remove", label = "Remove $name ${formatMoney(p.amount)}") { change(parts.filterIndexed { at, _ -> at != i }) }
            }
            Line()
        }
    }
    Field("Amount", amount, keyboard = KeyboardType.Decimal, last = true, replace = true)
    Note("Enter a part, then tap how it was paid.")
    Column {
        for (m in shop.activeMethods) MethodRow(m) {
            val given = parseMoney(amount.value)
            val left = left()
            when {
                given == null || given == 0L -> say("Enter the amount, like 25.50")
                given > left && m.type != PayType.CASH -> say("Only ${formatMoney(left)} is left to pay")
                given >= left -> { close(); then(parts + Payment(m.id, left), given - left) }
                else -> change(parts + Payment(m.id, given))
            }
        }
    }
}

private fun App.changedElsewhere() = say("Another phone changed this sale. Check it.")

internal fun App.askPayment(sale: Sale) = askMethod(sale, { closeUnpaid(sale) }, part = true) { parts, change ->
    if (parts.sumOf { it.amount } < sale.total) closeUnpaid(sale, parts, change) else act {
        // Another phone may have added to the sale, or closed it, while the payment was being chosen.
        val current = till.pay(sale, parts) ?: return@act changedElsewhere()
        if (parts.size > 1) till.note("split")
        closed(current)
        val now = till.shop.sales.getValue(current.id)
        say("Paid ${formatMoney(now.total)}, ${till.shop.methodLabel(now)}" + changeText(change), "Undo") { sellAgain(current) }
        sendReceipt(now)
    }
}

/** Someone has to owe it, so a walk-in needs a name first. */
private fun App.closeUnpaid(sale: Sale, now: List<Payment> = emptyList(), change: Money = 0) {
    val rest = sale.total - now.sumOf { it.amount }
    fun close(shown: Sale) = act {
        val current = (if (now.isEmpty()) till.pay(shown, UNPAID) else till.payPart(shown, now)) ?: return@act changedElsewhere()
        closed(current)
        say("Unpaid: ${formatMoney(rest)}, ${till.shop.customers.getValue(current.customerId).name}" + changeText(change), "Undo") { sellAgain(current) }
    }
    /** Over their limit, an admin decides. */
    fun finish(shown: Sale) {
        val why = till.shop.overLimit(shown.customerId, rest)
        if (why == null) close(shown) else show("Over the limit") { done ->
            Say(why)
            if (isAdmin) Submit("Allow it this time", this@closeUnpaid) { done(); close(shown) }
            else { Note("Ask an admin, or take a payment first."); Pill("OK", Modifier.fillMaxWidth(), strong = true) { done() } }
        }
    }
    if (sale.customerId != WALK_IN) { finish(sale); return }
    pickName("Who owes this?") { id -> act { save(till.shop.assign(sale.id, id)); till.shop.openSale(id)?.let { finish(it) } } }
}

/** Records the money for a sale that was closed unpaid. */
private fun App.settle(sale: Sale) = askMethod(sale, null, part = true) { parts, change ->
    act {
        val id = till.stamp().id
        if (!till.settle(sale, parts, id)) return@act changedElsewhere()
        if (parts.size > 1) till.note("split")
        val now = till.shop.sales.getValue(sale.id)
        val how = parts.joinToString(" + ") { till.shop.methodLabel(it.methodId) }
        say("Paid ${formatMoney(parts.sumOf { it.amount })}, $how" + (if (now.due > 0) ". ${formatMoney(now.due)} left" else "") + changeText(change), "Undo") { sheet?.let(::close); act { till.undoPayment(id) } }
        if (!now.isUnpaid) sendReceipt(now)
    }
}

/** A closed sale: what was on it, and what can still be done with it. */
internal fun App.saleDetails(sale: Sale): Unit = show(shop.customers[sale.customerId]?.name ?: "Sale") { close ->
    val at = sale.paidAt ?: sale.closedAt!!
    Note(listOf("${phone.dateTime(at).first} ${time(at)}", if (sale.isSplit) "" else shop.methodLabel(sale), sale.owner, "No. ${sale.number}").filter { it.isNotEmpty() }.joinToString(" · "))
    Column {
        for (l in sale.lines) Columns("${l.qty} × ${l.name}", listOf(formatMoney(l.amount)))
        for ((tax, sum) in sale.taxes) if (!tax.included) Columns(tax.label, listOf(formatMoney(sum)))
    }
    Sum(sale.total)
    for ((tax, sum) in sale.taxes) if (tax.included) Note("${tax.label} in the total: ${formatMoney(sum)}")
    val later = sale.installments.active
    if (later.isNotEmpty()) Column { for (p in later) Choice("Paid, ${shop.methodLabel(p.methodId)}", dots(whenText(p.at), p.by), formatMoney(p.amount)) { paymentDetails(sale, p) } }
    if (later.isNotEmpty() && sale.due > 0) Sum(sale.due, "Still to pay")
    if (sale.over > 0) Say("${formatMoney(sale.over)} was paid too much. Give it back, then take that payment off here.", bold = true)
    if (sale.isSplit && later.isEmpty()) Column { for (p in sale.parts) Columns(shop.methodLabel(p.methodId), listOf(formatMoney(p.amount))) }
    if (sale.isUnpaid) {
        Pill("Take payment", Modifier.fillMaxWidth(), strong = true) { settle(sale) }
        Pill("Share bill", Modifier.fillMaxWidth()) { shareBill(sale) }
        if (isAdmin) Pill("Edit bill", Modifier.fillMaxWidth()) { editBill(sale) }
        return@show
    }
    Pill("Send receipt", Modifier.fillMaxWidth(), strong = true) { shareBill(sale) }
    if (later.size > 1) return@show
    Pill("Change payment method", Modifier.fillMaxWidth()) {
        askMethod(sale, null, "What should it be?") { parts, _ ->
            act { save(till.shop.changeMethod(sale.id, parts)); say("Changed to ${till.shop.methodLabel(till.shop.sales.getValue(sale.id))}") }
        }
    }
    Link("Open the sale again", Modifier.fillMaxWidth()) { close(); sellAgain(sale) }
}

/** One payment of a bill that was owed. */
private fun App.paymentDetails(sale: Sale, p: Installment): Unit = show("Payment") { close ->
    fun done(said: String) { close(); till.shop.sales[sale.id]?.let { saleDetails(it) }; say(said) }
    Big(formatMoney(p.amount))
    Note(dots(whenText(p.at), shop.methodLabel(p.methodId), p.by))
    Note("Paid another way?")
    Column { for (m in shop.activeMethods) if (m.id != p.methodId) MethodRow(m) { act { save(till.shop.changeInstallment(sale.id, p.id, m.id)); done("Changed to ${m.label}") } } }
    if (isAdmin) Link("Take this payment off", Modifier.fillMaxWidth()) { act { till.cancelInstallment(sale.id, p.id); done("${formatMoney(p.amount)} taken off") } }
    else Note("Wrong? An admin can take it off.")
}

@Composable
internal fun Sum(total: Money, label: String = "Total") = Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, Arrangement.SpaceBetween, Alignment.CenterVertically) {
    Say(label)
    Say(formatMoney(total), size = 22.sp, bold = true)
}

/** Changes what is on a bill that is still owed. It stays owed, and on its own day. */
private fun App.editBill(sale: Sale): Unit = show("Edit bill") { close ->
    var lines by remember { mutableStateOf(sale.lines) }
    Column {
        for (line in lines) {
            fun set(qty: Int) { lines = lines.map { if (it === line) it.copy(qty = qty) else it }.filter { it.qty > 0 } }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 6.dp)) { Say(line.name); Note(formatMoney(line.rate)) }
                Step("−", "One less ${line.name}") { set(line.qty - 1) }
                Say("${line.qty}", Modifier.widthIn(min = 24.dp), bold = true, align = TextAlign.Center)
                Step("+", "One more ${line.name}") { set(line.qty + 1) }
                Say(formatMoney(line.amount), Modifier.widthIn(min = 74.dp), align = TextAlign.End, lines = 1)
            }
            Line()
        }
        if (lines.isEmpty()) Note("Nothing is left on it. Add an item.")
    }
    Sum(sale.copy(lines = lines).total)
    ItemPicker(shop, "Add an item") { lines = shop.addTo(lines, it) }
    Submit("Save changes", this@editBill) {
        val saved = till.editBill(sale, lines)
        close()
        val now = till.shop.sales[sale.id] ?: return@Submit changedElsewhere()
        saleDetails(now)
        say(if (saved) "The bill is now ${formatMoney(now.total)}" else "Another phone changed this bill. Check it.")
    }
}

/** A field that finds items by their name, and calls [then] for each one that is tapped. */
@Composable
internal fun ItemPicker(shop: Shop, label: String, then: (Item) -> Unit) {
    val name = rememberTextFieldState()
    Field(label, name, hint = "Type a part of its name", last = true)
    val found = shop.activeItems.filter { it.name.contains(name.value.trim(), ignoreCase = true) }.take(8)
    if (found.isNotEmpty()) Pills { for (i in found) Pill(i.name, label = "Add ${i.name}") { name.setTextAndPlaceCursorAtEnd(""); then(i) } }
}
