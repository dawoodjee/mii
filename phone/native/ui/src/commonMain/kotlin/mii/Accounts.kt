@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** The last moment of a day. */
private fun endOf(day: Long) = startOfDay(day, 1)

internal fun App.customers(): Unit = show("Customers") { _ ->
    val find = rememberTextFieldState()
    Pill("New customer", Modifier.fillMaxWidth(), strong = true) { pickName("New customer") { customer(it) } }
    Field("Find a customer", find, hint = "Name or number", last = true)
    val found = shop.customersLike(find.value)
    if (found.isEmpty()) Note(if (find.value.isBlank()) "No customers yet." else "Nobody found.")
    Column { for (c in found.take(60)) Choice(c.name, dots(c.phone, c.email), shop.owedBy(c.id).let { if (it > 0) formatMoney(it) else "" }) { customer(c.id) } }
    if (found.size > 60) Note("Type a name to see more.")
    Fold("Who owed on a past day") {
        var day by remember { mutableStateOf(startOfDay(today, -1)) }
        DayField(this@customers, day) { day = it }
        val all = remember(shop, day) { shop.owedOn(endOf(day)) }
        Column { for (a in all) Choice(a.customer.name, right = formatMoney(a.balance)) { statement(a.customer.id, day) } }
        Note(if (all.isEmpty()) "Nobody owed anything." else "Together ${formatMoney(all.sumOf { it.balance })}")
    }
}

/** One customer: what they owe, what they paid, and how to reach them. */
internal fun App.customer(id: String, first: String = "Owes"): Unit = show(shop.customers[id]?.name ?: "Customer") { _ ->
    var part by remember { mutableStateOf(first) }
    val c = shop.customers.getValue(id)
    val bills = shop.unpaidSales.filter { it.customerId == id }
    val owes = bills.sumOf { it.due }
    val late = bills.filter { shop.isOverdue(it, phone.now()) }.sumOf { it.due }
    Big(if (owes > 0) "Owes ${formatMoney(owes)}" else "Owes nothing")
    Note(dots(if (late > 0) "${formatMoney(late)} overdue" else "", c.limit?.let { "Limit ${formatMoney(it)}" }, c.phone, c.email).ifEmpty { "No number or e-mail address" })
    Tabs(listOf("Owes", "Payments", "Details"), part) { part = it }
    when (part) {
        "Owes" -> {
            if (owes > 0) Pill("Take payment", Modifier.fillMaxWidth(), strong = true) { takeFor(c, owes) }
            Column {
                for (s in bills) Choice(
                    whenText(s.closedAt!!), dots(if (shop.isOverdue(s, phone.now())) "Overdue" else "", if (s.received > 0) "${formatMoney(s.received)} paid" else "", s.lines.joinToString { "${it.qty} ${it.name}" }), formatMoney(s.due),
                ) { saleDetails(s) }
            }
            Pill("Statement", Modifier.fillMaxWidth()) { statement(id) }
        }
        "Payments" -> {
            val all = remember(shop) { shop.paymentsOf(id) }
            if (all.isEmpty()) Note("No payments yet.")
            Column { for (e in all.take(60)) Choice(shop.methodLabel(e), "${whenText(e.at)} · No. ${e.sale.number}", formatMoney(e.amount)) { saleDetails(e.sale) } }
        }
        else -> {
            Pill("Change number or e-mail address", Modifier.fillMaxWidth()) { editContact(c) { customer(id, part) } }
            if (!isAdmin) return@show
            val limit = rememberTextFieldState(c.limit?.let(::priceText) ?: "")
            val days = rememberTextFieldState(c.days?.toString() ?: "")
            Field("May owe at most (optional)", limit, hint = "No limit", keyboard = KeyboardType.Decimal)
            Field("Days to pay", days, hint = "$USUAL_DAYS", keyboard = KeyboardType.Number, last = true)
            Submit("Save", this@customer) {
                till.saveCredit(id, if (limit.value.isBlank()) null else price(limit.value, "limit"), if (days.value.isBlank()) null else count(days.value))
                part = "Owes"
                say("Saved")
            }
        }
    }
}

/** One amount for everything they owe. The oldest bill is paid first. */
private fun App.takeFor(c: Customer, owes: Money): Unit = show("Payment of ${c.name}") { close ->
    val amount = rememberTextFieldState(priceText(owes))
    Field("Amount", amount, keyboard = KeyboardType.Decimal, last = true, replace = true)
    Note("The oldest bill is paid first. Tap how it was paid.")
    Column {
        for (m in shop.activeMethods) MethodRow(m) {
            act {
                // A second tap on a slow phone comes after this panel is gone.
                if (sheet?.title != "Payment of ${c.name}") return@act
                val sum = price(amount.value, "amount")
                val id = till.payBills(c.id, sum, m.id)
                close()
                customer(c.id)
                say("Paid ${formatMoney(sum)}, ${m.label}", "Undo") { act { till.undoPayment(id) } }
            }
        }
    }
    Link("Add payment method", Modifier.fillMaxWidth()) { editMethod(null) { takeFor(c, owes) } }
}

/** All that went on the account and off it, up to now or to the end of a past [first] day. */
internal fun App.statement(id: String, first: Long? = null): Unit = show("Statement") { _ ->
    var day by remember { mutableStateOf(first) }
    val a = remember(shop, day) { shop.account(id, day?.takeIf { it < today }?.let(::endOf) ?: Long.MAX_VALUE) }
    val on = phone.dateTime(day ?: today).first
    Note("${a.customer.name}, $on")
    Big(if (a.balance < 0) "${formatMoney(-a.balance)} paid too much" else "To pay ${formatMoney(a.balance)}")
    Column {
        for (l in a.lines.asReversed().take(100)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) { Say(if (l.amount < 0) "Paid, ${l.method}" else "Bill No. ${l.sale.number}", bold = true); Note("${whenText(l.at)} · owed ${formatMoney(l.balance)}") }
                Say(formatMoney(l.amount), lines = 1)
            }
            Line()
        }
    }
    if (a.lines.isEmpty()) Note("Nothing was bought on credit.")
    Pills { for ((label, how) in listOf("WhatsApp" to Chat.WHATSAPP, "E-mail" to Chat.EMAIL, "PDF" to null)) Pill(label) { sendStatement(a, on, how) } }
    Fold("On a past day", first != null) { DayField(this@statement, day ?: today) { day = it } }
}
