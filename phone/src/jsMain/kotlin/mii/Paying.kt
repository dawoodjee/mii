package mii

import org.w3c.dom.*

/** Asks how it was paid. There is no default, so a sale is never recorded under the wrong method by accident. */
private fun askMethod(
    sale: Sale,
    unpaid: (() -> Unit)?,
    title: String = "How was ${formatMoney(sale.owing)} paid?",
    part: Boolean = false,
    then: (List<Payment>, change: Money) -> Unit,
): Unit = sheet(title) { close ->
    var target = sale.owing
    val cash = shop.activeMethods.any { it.type == PayType.CASH }
    val received = if (cash) field("Cash received (optional)", mode = "decimal", hint = "To work out the change") else null
    if (received != null) {
        val change = el("p", "change") { setAttribute("role", "status"); hidden = true }
        received.oninput = {
            val back = parseMoney(received.value)?.minus(target)
            change.hidden = back == null
            if (back != null) change.textContent = if (back < 0) "${formatMoney(-back)} short" else "Change ${formatMoney(back)}"
            null
        }
    }
    /** The change to give back, or null when the cash is not enough. */
    fun changeFor(m: PayMethod): Money? {
        if (m.type != PayType.CASH || received == null || received.value.isBlank()) return 0
        val given = parseMoney(received.value)
        if (given == null) toast("Enter the cash received, like 25.50") else if (given < target) toast("${formatMoney(target - given)} short")
        return given?.minus(target)?.takeIf { it >= 0 }
    }
    var wrong = false
    if (part) fold("Only a part now") {
        val amount = field("Amount now", mode = "decimal")
        el("p", "note", "The rest stays owed.")
        amount.oninput = {
            val sum = parseMoney(amount.value)
            wrong = amount.value.isNotBlank() && (sum == null || sum !in 1..sale.owing)
            target = sum?.takeIf { !wrong } ?: sale.owing
            received?.let { it.oninput?.invoke(js("null")) }
            null
        }
    }
    el("div", "list") {
        for (m in shop.activeMethods) methodRow(m) {
            if (wrong) toast("Enter a part of ${formatMoney(sale.owing)}") else changeFor(m)?.let { close(); then(listOf(Payment(m.id, target)), it) }
        }
        if (shop.activeMethods.size > 1) button("", "item") { split(sale, then) }.apply {
            el("span", "name") { el("b", text = "Split"); el("small", text = "Pay with more than one method") }
            el("span", "go", "›")
        }
        if (unpaid != null) button("", "item") { close(); unpaid() }.el("span", "name") {
            el("b", text = "Unpaid")
            el("small", text = "Still owed")
        }
    }
    button("Add payment method", "link wide") { editMethod(null) { askMethod(sale, unpaid, title, part, then) } }
}

/** What is asked for now: what is left of a bill that is owed, and otherwise all of it. */
private val Sale.owing: Money get() = if (isUnpaid) due else total

/** Takes one amount after the other until the whole bill is paid. */
private fun split(sale: Sale, then: (List<Payment>, change: Money) -> Unit): Unit = sheet("Split ${formatMoney(sale.owing)}") { close ->
    val parts = mutableListOf<Payment>()
    val said = el("p", "change") { setAttribute("role", "status") }
    val done = el("div", "list")
    val amount = field("Amount", mode = "decimal")
    fun left() = sale.owing - parts.sumOf { it.amount }
    fun show() {
        said.textContent = "${formatMoney(left())} left to pay"
        amount.value = priceText(left())
        done.textContent = ""
        parts.forEachIndexed { i, p ->
            done.el("div", "item") {
                el("span", "name", shop.methodLabel(p.methodId))
                el("span", "amount", formatMoney(p.amount))
                button("Remove", "link", "Remove ${shop.methodLabel(p.methodId)} ${formatMoney(p.amount)}") { parts.removeAt(i); show() }
            }
        }
    }
    show()
    el("p", "note", "Enter a part, then tap how it was paid.")
    el("div", "list") {
        for (m in shop.activeMethods) methodRow(m) {
            val given = parseMoney(amount.value)
            val left = left()
            when {
                given == null || given == 0L -> toast("Enter the amount, like 25.50")
                given > left && m.type != PayType.CASH -> toast("Only ${formatMoney(left)} is left to pay")
                given >= left -> { close(); then(parts + Payment(m.id, left), given - left) }
                else -> { parts += Payment(m.id, given); show() }
            }
        }
    }
}

internal fun pay(sale: Sale) = askMethod(sale, { closeUnpaid(sale) }, part = true) { parts, change ->
    if (parts.sumOf { it.amount } < sale.total) closeUnpaid(sale, parts, change) else act {
        val current = till.pay(sale, parts)
        // Another phone may have added to the sale, or closed it, while the payment was being chosen.
        if (current == null) changedElsewhere() else {
            if (parts.size > 1) note("split")
            closed(current)
            val now = shop.sales.getValue(current.id)
            toast("Paid ${formatMoney(now.total)}, ${shop.methodLabel(now)}" + changeText(change), "Undo") { reopen(current) }
            sendReceipt(now)
        }
    }
}

private fun changeText(change: Money) = if (change > 0) ". Change ${formatMoney(change)}" else ""

private fun changedElsewhere() {
    render()
    toast("Another phone changed this sale. Check it.")
}

private fun closed(sale: Sale) {
    if (customerId == sale.customerId) customerId = WALK_IN
    render()
}

private fun reopen(sale: Sale) = act { save(shop.reopen(sale.id)); customerId = sale.customerId; tab = Tab.Sell; render() }

/** Someone has to owe it, so a walk-in needs a name first. */
private fun closeUnpaid(sale: Sale, now: List<Payment> = emptyList(), change: Money = 0) {
    val rest = sale.total - now.sumOf { it.amount }
    fun close(shown: Sale) = act {
        val current = (if (now.isEmpty()) till.pay(shown, UNPAID) else till.payPart(shown, now)) ?: return@act changedElsewhere()
        closed(current)
        toast("Unpaid: ${formatMoney(rest)}, ${shop.customers.getValue(current.customerId).name}" + changeText(change), "Undo") { reopen(current) }
    }
    /** Over their limit, an admin decides. */
    fun finish(shown: Sale) {
        val why = shop.overLimit(shown.customerId, rest) ?: return close(shown)
        sheet("Over the limit") { done ->
            el("p", text = why)
            if (till.isAdmin) submit("Allow it this time") { done(); close(shown) } else { el("p", "note", "Ask an admin, or take a payment first."); submit("OK") { done() } }
        }
    }
    if (sale.customerId != WALK_IN) return finish(sale)
    pickName("Who owes this?") { id -> act { save(shop.assign(sale.id, id)); shop.openSale(id)?.let(::finish) } }
}

private fun settle(sale: Sale) = askMethod(sale, null, part = true) { parts, change ->
    act {
        val id = stamp().id
        if (!till.settle(sale, parts, id)) return@act changedElsewhere()
        val now = shop.sales.getValue(sale.id)
        render()
        val sum = parts.sumOf { it.amount }
        toast("Paid ${formatMoney(sum)}, ${parts.joinToString(" + ") { shop.methodLabel(it.methodId) }}" + (if (now.due > 0) ". ${formatMoney(now.due)} left" else "") + changeText(change), "Undo") { act { till.undoPayment(id); render() } }
        if (!now.isUnpaid) sendReceipt(now)
    }
}

/** A closed sale: what was on it, and what can still be done with it. */
internal fun saleDetails(sale: Sale): Unit = sheet(shop.customers[sale.customerId]?.name ?: "Sale") { close ->
    val (date, time) = localDateTime(sale.paidAt ?: sale.closedAt!!)
    el("p", "note", listOf("$date ${time.take(5)}", if (sale.isSplit) "" else shop.methodLabel(sale), sale.owner, "No. ${sale.number}").filter { it.isNotEmpty() }.joinToString(" · "))
    el("div", "list") {
        for (l in sale.lines) el("div", "item") {
            el("span", "name", "${l.qty} × ${l.name}")
            el("span", "amount", formatMoney(l.amount))
        }
    }
    for ((tax, sum) in sale.taxes) if (!tax.included) el("div", "row") { el("span", text = tax.label); el("span", "amount", formatMoney(sum)) }
    el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(sale.total)) }
    for ((tax, sum) in sale.taxes) if (tax.included) el("p", "note", "${tax.label} in the total: ${formatMoney(sum)}")
    val later = sale.installments.active
    if (later.isNotEmpty()) el("div", "list") {
        for (p in later) button("", "item") { paymentDetails(sale, p) }.apply {
            el("span", "name") { el("span", text = "Paid, ${shop.methodLabel(p.methodId)}"); el("small", text = listOf(whenText(p.at), p.by).filter { it.isNotEmpty() }.joinToString(" · ")) }
            el("span", "amount", formatMoney(p.amount))
        }
    }
    if (later.isNotEmpty() && sale.due > 0) el("div", "row total") { el("span", text = "Still to pay"); el("strong", text = formatMoney(sale.due)) }
    if (sale.over > 0) el("p", "wrong", "${formatMoney(sale.over)} was paid too much. Give it back, then take that payment off here.")
    if (sale.isSplit && later.isEmpty()) for (p in sale.parts) el("div", "row") { el("span", text = shop.methodLabel(p.methodId)); el("span", "amount", formatMoney(p.amount)) }
    if (sale.isUnpaid) {
        button("Take payment", "pill strong wide") { settle(sale) }
        button("Share bill", "pill wide") { shareBill(sale) }
        if (till.isAdmin) button("Edit bill", "pill wide") { editBill(sale) }
        return@sheet
    }
    button("Send receipt", "pill strong wide") { shareBill(sale) }
    if (later.size > 1) return@sheet
    button("Change payment method", "pill wide") {
        askMethod(sale, null, "What should it be?") { parts, _ ->
            act { save(shop.changeMethod(sale.id, parts)); render(); toast("Changed to ${shop.methodLabel(shop.sales.getValue(sale.id))}") }
        }
    }
    button("Open the sale again", "link wide") { close(); reopen(sale) }
}

/** One payment of a bill that was owed. */
private fun paymentDetails(sale: Sale, p: Installment): Unit = sheet("Payment") { close ->
    el("p", "change", formatMoney(p.amount))
    el("p", "note", listOf(whenText(p.at), shop.methodLabel(p.methodId), p.by).filter { it.isNotEmpty() }.joinToString(" · "))
    fun done(said: String) { close(); render(); shop.sales[sale.id]?.let(::saleDetails); toast(said) }
    el("p", "note", "Paid another way?")
    el("div", "list") { for (m in shop.activeMethods) if (m.id != p.methodId) methodRow(m) { act { save(shop.changeInstallment(sale.id, p.id, m.id)); done("Changed to ${m.label}") } } }
    if (till.isAdmin) button("Take this payment off", "link wide") { act { till.cancelInstallment(sale.id, p.id); done("${formatMoney(p.amount)} taken off") } }
    else el("p", "note", "Wrong? An admin can take it off.")
}

/** Changes what is on a bill that is still owed. It stays owed, and on its own day. */
private fun editBill(sale: Sale): Unit = sheet("Edit bill") { close ->
    var lines = sale.lines
    val list = el("ul", "lines-list")
    val total = el("div", "row total") { el("span", text = "Total"); el("strong") }
    fun show() {
        list.textContent = ""
        for (line in lines) list.el("li") {
            fun set(qty: Int) { lines = lines.map { if (it === line) it.copy(qty = qty) else it }.filter { it.qty > 0 }; show() }
            el("span", "name") { el("span", text = line.name); el("small", "under", formatMoney(line.rate)) }
            el("span", "step") {
                button("−", "", "One less ${line.name}") { set(line.qty - 1) }
                el("b", text = "${line.qty}")
                button("+", "", "One more ${line.name}") { set(line.qty + 1) }
            }
            el("span", "amount", formatMoney(line.amount))
        }
        if (lines.isEmpty()) list.el("li") { el("p", "note", "Nothing is left on it. Add an item.") }
        total.lastElementChild!!.textContent = formatMoney(sale.copy(lines = lines).total)
    }
    show()
    itemPicker("Add an item") { lines = shop.addTo(lines, it); show() }
    submit("Save changes") {
        val saved = till.editBill(sale, lines)
        close()
        render()
        val now = shop.sales[sale.id] ?: return@submit changedElsewhere()
        saleDetails(now)
        toast(if (saved) "The bill is now ${formatMoney(now.total)}" else "Another phone changed this bill. Check it.")
    }
}

/** A field that finds items by their name, and calls [then] for each one that is tapped. */
internal fun Element.itemPicker(label: String, then: (Item) -> Unit): HTMLInputElement {
    val name = field(label, hint = "Type a part of its name")
    val found = el("div", "pills wrap")
    fun suggest() {
        found.textContent = ""
        shop.activeItems.filter { it.name.contains(name.value.trim(), ignoreCase = true) }.take(8)
            .forEach { i -> found.button(i.name, label = "Add ${i.name}") { name.value = ""; suggest(); then(i) } }
    }
    name.oninput = { suggest() }
    // Enter would save the whole panel before it is finished.
    name.onkeydown = { if (it.key == "Enter") { it.preventDefault(); (found.firstElementChild as? HTMLElement)?.click() } }
    suggest()
    return name
}
