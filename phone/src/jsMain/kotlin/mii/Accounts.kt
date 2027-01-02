package mii

import kotlin.js.Date
import org.w3c.dom.*

private fun now() = Date.now().toLong()

/** What can stay out of the way while a customer only needs a name. */
internal fun Element.contactFields(): Pair<HTMLInputElement, HTMLInputElement> {
    lateinit var phone: HTMLInputElement
    lateinit var email: HTMLInputElement
    fold("Add contact details") {
        phone = field("WhatsApp number (optional)", mode = "tel", hint = "+260 977 123456")
        email = field("E-mail (optional)", mode = "email", hint = "name@example.com")
    }
    return phone to email
}

internal fun customers(): Unit = sheet("Customers") { _ ->
    button("New customer", "pill strong wide") { pickName("New customer") { id -> render(); customer(id) } }
    val find = field("Find a customer", hint = "Name or number")
    val list = el("div", "list")
    fun show() {
        list.textContent = ""
        val found = shop.customersLike(find.value)
        if (found.isEmpty()) list.el("p", "note", if (find.value.isBlank()) "No customers yet." else "Nobody found.")
        for (c in found.take(60)) list.button("", "item") { customer(c.id) }.apply {
            val owes = shop.owedBy(c.id)
            el("span", "name") { el("b", text = c.name); el("small", text = listOf(c.phone, c.email).filter { it.isNotEmpty() }.joinToString(" · ")) }
            el("span", "amount", if (owes > 0) formatMoney(owes) else "")
        }
        if (found.size > 60) list.el("p", "note", "Type a name to see more.")
    }
    find.oninput = { show() }
    find.onkeydown = { if (it.key == "Enter") it.preventDefault() }
    show()
    val day = startOfToday()
    fold("Who owed on a past day") {
        val at = field("End of this day").apply { type = "date"; max = localDateTime(now()).first; value = localDateTime(day - 1).first }
        val who = el("div", "list")
        fun look() {
            who.textContent = ""
            val until = (momentOf(at.value, "23:59", now(), ::startOfDay, ::localDateTime) ?: return) + 1
            val all = shop.owedOn(until)
            for (a in all) who.button("", "item") { statement(a.customer.id, at.value) }.apply { el("span", "name", a.customer.name); el("span", "amount", formatMoney(a.balance)) }
            who.el("p", "note", if (all.isEmpty()) "Nobody owed anything." else "Together ${formatMoney(all.sumOf { it.balance })}")
        }
        at.onchange = { look(); null }
        look()
    }
}

/** One customer: what they owe, what they paid, and how to reach them. */
internal fun customer(id: String, part: String = "Owes"): Unit = sheet(shop.customers[id]?.name ?: "Customer") { _ ->
    val c = shop.customers.getValue(id)
    val bills = shop.unpaidSales.filter { it.customerId == id }
    val owes = bills.sumOf { it.due }
    val late = bills.filter { shop.isOverdue(it, now()) }.sumOf { it.due }
    el("p", "change", if (owes > 0) "Owes ${formatMoney(owes)}" else "Owes nothing")
    el("p", "note", listOfNotNull(if (late > 0) "${formatMoney(late)} overdue" else null, c.limit?.let { "Limit ${formatMoney(it)}" }, c.phone.ifEmpty { null }, c.email.ifEmpty { null }).joinToString(" · ").ifEmpty { "No number or e-mail address" })
    val tabs = listOf("Owes", "Payments", "Details")
    el("div", "parts") {
        setAttribute("role", "tablist")
        for (t in tabs) button(t, if (t == part) "on" else "") { customer(id, t) }.apply { setAttribute("role", "tab"); setAttribute("aria-selected", "${t == part}") }
    }
    when (part) {
        "Owes" -> {
            if (owes > 0) button("Take payment", "pill strong wide") { takeFor(c, owes) }
            el("div", "list") {
                for (s in bills) button("", "item") { saleDetails(s) }.apply {
                    el("span", "name") { el("b", text = whenText(s.closedAt!!)); el("small", text = listOf(if (shop.isOverdue(s, now())) "Overdue" else "", if (s.received > 0) "${formatMoney(s.received)} paid" else "", s.lines.joinToString { "${it.qty} ${it.name}" }).filter { it.isNotEmpty() }.joinToString(" · ")) }
                    el("span", "amount", formatMoney(s.due))
                }
            }
            button("Statement", "pill wide") { statement(id) }
        }
        "Payments" -> {
            val all = shop.paymentsOf(id)
            if (all.isEmpty()) el("p", "note", "No payments yet.")
            el("div", "list") {
                for (e in all.take(60)) button("", "item") { saleDetails(e.sale) }.apply {
                    el("span", "name") { el("b", text = shop.methodLabel(e)); el("small", text = "${whenText(e.at)} · No. ${e.sale.number}") }
                    el("span", "amount", formatMoney(e.amount))
                }
            }
        }
        else -> {
            button("Change number or e-mail address", "pill wide") { editContact(c) { customer(id, part) } }
            if (!till.isAdmin) return@sheet
            val limit = field("May owe at most (optional)", c.limit?.let(::priceText) ?: "", "decimal", "No limit")
            val days = field("Days to pay", c.days?.toString() ?: "", "numeric", "$USUAL_DAYS")
            submit("Save") {
                till.saveCredit(id, if (limit.value.isBlank()) null else price(limit, "limit"), if (days.value.isBlank()) null else count(days.value))
                render()
                customer(id)
                toast("Saved")
            }
        }
    }
}

/** One amount for everything they owe. The oldest bill is paid first. */
private fun takeFor(c: Customer, owes: Money): Unit = sheet("Payment of ${c.name}") { close ->
    val amount = field("Amount", priceText(owes), "decimal")
    el("p", "note", "The oldest bill is paid first. Tap how it was paid.")
    el("div", "list") {
        for (m in shop.activeMethods) methodRow(m) {
            act {
                val sum = price(amount, "amount")
                val id = till.payBills(c.id, sum, m.id)
                close()
                render()
                customer(c.id)
                toast("Paid ${formatMoney(sum)}, ${m.label}", "Undo") { act { till.undoPayment(id); render(); customer(c.id) } }
            }
        }
    }
    button("Add payment method", "link wide") { editMethod(null) { takeFor(c, owes) } }
}

/** All that went on the account and off it, up to now or to the end of a past [day]. */
internal fun statement(id: String, day: String = ""): Unit = sheet("Statement") { _ ->
    val until = if (day.isEmpty()) Long.MAX_VALUE else (momentOf(day, "23:59", now(), ::startOfDay, ::localDateTime) ?: now()) + 1
    val a = shop.account(id, until)
    val on = if (day.isEmpty()) localDateTime(now()).first else day
    el("p", "note", "${a.customer.name}, $on")
    el("p", "change", if (a.balance < 0) "${formatMoney(-a.balance)} paid too much" else "To pay ${formatMoney(a.balance)}")
    el("div", "list") {
        for (l in a.lines.asReversed().take(100)) el("div", "item") {
            el("span", "name") { el("b", text = if (l.amount < 0) "Paid, ${l.method}" else "Bill No. ${l.sale.number}"); el("small", text = "${whenText(l.at)} · owed ${formatMoney(l.balance)}") }
            el("span", "amount", formatMoney(l.amount))
        }
    }
    if (a.lines.isEmpty()) el("p", "note", "Nothing was bought on credit.")
    sendStatement(a, on)
    fold("On a past day", day.isNotEmpty()) {
        val at = field("End of this day").apply { type = "date"; max = localDateTime(now()).first; value = on }
        at.onchange = { if (at.value.isNotEmpty()) statement(id, at.value); null }
    }
}
