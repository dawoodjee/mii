package mii

import org.w3c.dom.*

/** Pills to choose how something was paid, with [UNPAID] as the last one if [later]. Returns what was chosen. */
private fun Element.methodPills(label: String, later: Boolean): () -> String {
    el("p", "note", label)
    val pills = el("div", "pills wrap") { setAttribute("role", "group"); setAttribute("aria-label", label) }
    var now = ""
    fun show() {
        pills.textContent = ""
        for ((id, name) in shop.activeMethods.map { it.id to it.label } + if (later) listOf(UNPAID to "Not paid yet") else emptyList()) {
            pills.button(name, if (id == now) "pill on" else "pill") { now = id; show() }.setAttribute("aria-pressed", "${id == now}")
        }
    }
    show()
    return { now }
}

/** Both need a way to pay, and a new shop has none yet. */
private fun withMethod(then: () -> Unit) = if (shop.activeMethods.isEmpty()) editMethod(null, then) else then()

private fun moment(at: Long): String = localDateTime(at).let { (date, time) -> if (at >= startOfToday()) time.take(5) else shortDate(date, localDateTime(startOfToday()).first) }

/** Goods that came in. They add to the stock, where a count replaces it. */
internal fun purchases(all: Boolean = false): Unit = sheet("Purchases") { close ->
    button("New purchase", "pill strong wide") { withMethod(::newPurchase) }
    val list = shop.purchases.values.sortedByDescending { it.at }
    if (list.isEmpty()) el("p", "note", "Record what you buy, and it is added to your stock.")
    el("div", "list") {
        for (p in if (all) list else list.take(10)) button("", "item") { purchaseDetails(p) }.apply {
            el("span", "name") {
                el("b", text = p.supplier.ifEmpty { "Purchase" })
                el("small", text = listOf(moment(p.at), if (p.cancelled) "Cancelled" else shop.spendingLabel(p.methodId), p.lines.joinToString { "${it.qty} ${it.name}" }).joinToString(" · "))
            }
            el("span", if (p.cancelled) "amount gone" else "amount", formatMoney(p.total))
        }
    }
    if (!all && list.size > 10) button("Show all ${list.size}", "link") { purchases(all = true) }
}

private class Bought(val item: Item, val qty: HTMLInputElement, val cost: HTMLInputElement)

private fun newPurchase(): Unit = sheet("New purchase") { close ->
    if (shop.activeItems.isEmpty()) { el("p", text = "Add items first, then record what you buy."); submit("OK") { close() }; return@sheet }
    val supplier = field("Supplier (optional)", hint = "Shoprite")
    val known = shop.suppliers.take(6)
    if (known.isNotEmpty()) el("div", "pills") { for (s in known) button(s) { supplier.value = s } }
    val reference = field("Invoice number (optional)")
    val rows = mutableListOf<Bought>()
    val list = el("div", "bought")
    val total = el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(0)) }
    fun sum() {
        total.lastElementChild!!.textContent = formatMoney(rows.sumOf { (it.qty.value.trim().toIntOrNull() ?: 0) * (parseMoney(it.cost.value) ?: 0) })
    }
    val paid: () -> String
    itemPicker("Add what you bought") { item ->
        rows.firstOrNull { it.item.code == item.code }?.let { it.qty.focus(); return@itemPicker }
        list.el("section") {
            val place = this
            setAttribute("aria-label", item.name)
            el("div", "row") { el("b", text = item.name); button("Remove", "link", "Remove ${item.name}") { rows.removeAll { it.item.code == item.code }; place.remove(); sum() } }
            el("div", "two even") {
                val row = Bought(item, field("How many (${item.uom})", mode = "numeric"), field("Cost of one", shop.lastCost(item.code)?.let(::priceText) ?: "", "decimal"))
                rows += row
                for (f in listOf(row.qty, row.cost)) f.oninput = { sum() }
                row.qty.focus()
            }
        }
    }
    paid = methodPills("How did you pay?", later = true)
    submit("Add to stock") {
        val lines = rows.map { PurchaseLine(it.item.code, it.item.name, it.item.uom, count(it.qty.value), price(it.cost, "cost of one ${it.item.name}")) }
        till.buy(supplier.value, reference.value, lines, paid())
        note("purchase")
        close()
        render()
        toast("${countOf(lines.size, "item")} added to the stock")
    }
}

private fun purchaseDetails(p: Purchase): Unit = sheet(p.supplier.ifEmpty { "Purchase" }) { close ->
    val (date, time) = localDateTime(p.at)
    el("p", "note", listOf("$date ${time.take(5)}", p.reference, p.owner, if (p.cancelled) "Cancelled" else shop.spendingLabel(p.methodId)).filter { it.isNotEmpty() }.joinToString(" · "))
    el("div", "list") {
        for (l in p.lines) el("div", "item") {
            el("span", "name") { el("span", text = l.name); el("small", text = "${l.qty} × ${formatMoney(l.cost)}") }
            el("span", "amount", formatMoney(l.amount))
        }
    }
    el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(p.total)) }
    if (p.cancelled) return@sheet
    if (p.methodId == UNPAID) {
        val paid = methodPills("Paid since then?", later = false)
        button("Mark as paid", "pill strong wide") { act { till.payPurchase(p.id, paid()); close(); render(); toast("Paid ${formatMoney(p.total)}") } }
    }
    button("Cancel this purchase", "link wide") {
        sheet("Cancel this purchase?") { done ->
            el("p", text = "Its items leave your stock again. It stays in the list as cancelled.")
            submit("Cancel purchase") { till.cancelPurchase(p.id); done(); render(); toast("Purchase cancelled") }
        }
    }
}

/** Small money that goes out of the drawer, on the page where everyone can find it. */
internal fun Element.pettyCash() {
    el("h2", text = "Petty cash")
    val today = shop.spentIn(startOfToday(), Long.MAX_VALUE)
    el("p", "note", if (today.isEmpty()) "Nothing spent today." else "Spent today: ${formatMoney(today.sumOf { it.amount })}")
    el("div", "pills wrap") {
        button("Record an expense") { withMethod(::newExpense) }
        if (shop.expenses.isNotEmpty()) button("See all") { expenses() }
    }
}

private fun newExpense(): Unit = sheet("Petty cash") { close ->
    val amount = field("Amount", mode = "decimal")
    val category = field("What for", hint = "Transport")
    el("div", "pills") { for (c in shop.expenseCategories) button(c) { category.value = c } }
    val note = field("Note (optional)", hint = "Taxi to the market")
    val paid = methodPills("Where did the money come from?", later = false)
    submit("Save") {
        till.spend(category.value, note.value, price(amount, "amount"), paid())
        note("expense")
        close()
        render()
        toast("${formatMoney(parseMoney(amount.value)!!)} recorded")
    }
    amount.focus()
}

private fun expenses(all: Boolean = false): Unit = sheet("Petty cash") { _ ->
    val list = shop.expenses.values.sortedByDescending { it.at }
    el("div", "list") {
        for (e in if (all) list else list.take(20)) button("", "item") { expenseDetails(e) }.apply {
            el("span", "name") { el("b", text = e.category); el("small", text = listOf(moment(e.at), if (e.cancelled) "Cancelled" else shop.methodLabel(e.methodId), e.owner, e.note).filter { it.isNotEmpty() }.joinToString(" · ")) }
            el("span", if (e.cancelled) "amount gone" else "amount", formatMoney(e.amount))
        }
    }
    if (!all && list.size > 20) button("Show all ${list.size}", "link") { expenses(all = true) }
}

private fun expenseDetails(e: Expense): Unit = sheet(e.category) { close ->
    val (date, time) = localDateTime(e.at)
    el("p", "change", formatMoney(e.amount))
    el("p", "note", listOf("$date ${time.take(5)}", shop.methodLabel(e.methodId), e.owner, if (e.cancelled) "Cancelled" else "").filter { it.isNotEmpty() }.joinToString(" · "))
    if (e.note.isNotEmpty()) el("p", text = e.note)
    if (!e.cancelled && till.isAdmin) button("Cancel this expense", "link wide") { act { till.cancelExpense(e.id); close(); render(); toast("Expense cancelled") } }
    else if (!e.cancelled) el("p", "note", "Wrong? An admin can cancel it.")
}
