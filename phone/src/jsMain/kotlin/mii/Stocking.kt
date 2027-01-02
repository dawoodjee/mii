package mii

import org.w3c.dom.*

/** Pills to choose how something was paid, with [UNPAID] as the last one if [later]. Returns what was chosen. */
internal fun Element.methodPills(label: String, later: Boolean): () -> String {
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
internal fun withMethod(then: () -> Unit) = if (shop.activeMethods.isEmpty()) editMethod(null, then) else then()

private fun moment(at: Long): String = localDateTime(at).let { (date, time) -> if (at >= startOfToday()) time.take(5) else shortDate(date, localDateTime(startOfToday()).first) }

/** Goods that came in. They add to the stock, where a count replaces it. */
internal fun purchases(all: Boolean = false): Unit = sheet("Purchases") { close ->
    button("New purchase", "pill strong wide") { withMethod { newPurchase() } }
    el("div", "pills wrap") {
        if (shop.supplierNames.isNotEmpty()) button("Suppliers") { suppliers() }
        button("Shopping list") { shoppingList() }
    }
    val list = shop.purchases.values.sortedByDescending { it.at }
    if (list.isEmpty()) el("p", "note", "Record what you buy, and it is added to your stock.")
    el("div", "list") {
        for (p in if (all) list else list.take(10)) button("", "item") { purchaseDetails(p) }.apply {
            el("span", "name") {
                el("b", text = p.supplier.ifEmpty { "Purchase" })
                el("small", text = listOf(moment(p.at), if (p.cancelled) "Cancelled" else if (p.methodId == UNPAID && p.installments.active.isNotEmpty()) "${formatMoney(shop.leftOf(p))} left to pay" else shop.spendingLabel(p.methodId), p.lines.joinToString { "${it.qty} ${it.name}" }).joinToString(" · "))
            }
            el("span", if (p.cancelled) "amount gone" else "amount", formatMoney(p.total))
        }
    }
    if (!all && list.size > 10) button("Show all ${list.size}", "link") { purchases(all = true) }
}

private class Bought(val item: Item, val qty: HTMLInputElement, val cost: HTMLInputElement)

internal fun newPurchase(low: List<Low> = emptyList()): Unit = sheet("New purchase") { close ->
    if (shop.activeItems.isEmpty()) { el("p", text = "Add items first, then record what you buy."); submit("OK") { close() }; return@sheet }
    val supplier = field("Supplier (optional)", hint = "Shoprite")
    val known = shop.supplierNames.take(6)
    if (known.isNotEmpty()) el("div", "pills") { for (s in known) button(s) { supplier.value = s } }
    val reference = field("Invoice number (optional)")
    val rows = mutableListOf<Bought>()
    val list = el("div", "bought")
    val total = el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(0)) }
    fun sum() {
        total.lastElementChild!!.textContent = formatMoney(rows.sumOf { (it.qty.value.trim().toIntOrNull() ?: 0) * (parseMoney(it.cost.value) ?: 0) })
    }
    val paid: () -> String
    fun add(item: Item, many: Int? = null) {
        rows.firstOrNull { it.item.code == item.code }?.let { it.qty.focus(); return }
        list.el("section") {
            val place = this
            setAttribute("aria-label", item.name)
            el("div", "row") { el("b", text = item.name); button("Remove", "link", "Remove ${item.name}") { rows.removeAll { it.item.code == item.code }; place.remove(); sum() } }
            el("div", "two even") {
                val row = Bought(item, field("How many (${item.uom})", many?.toString() ?: "", "numeric"), field("Cost of one", shop.lastCost(item.code)?.let(::priceText) ?: "", "decimal"))
                rows += row
                for (f in listOf(row.qty, row.cost)) f.oninput = { sum() }
                if (many == null) row.qty.focus()
            }
            shop.offerText(item.code).let { if (it.isNotEmpty()) el("p", "note", it) }
        }
    }
    itemPicker("Add what you bought") { add(it) }
    for (l in low) add(l.item, l.qty)
    sum()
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
    el("p", "note", listOf("$date ${time.take(5)}", p.reference, p.owner, if (p.cancelled) "Cancelled" else if (shop.leftOf(p).let { it > 0 && it < p.total }) "Partly paid" else shop.spendingLabel(p.methodId)).filter { it.isNotEmpty() }.joinToString(" · "))
    el("div", "list") {
        for (l in p.lines) el("div", "item") {
            el("span", "name") { el("span", text = l.name); el("small", text = "${l.qty} × ${formatMoney(l.cost)}") }
            el("span", "amount", formatMoney(l.amount))
        }
    }
    el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(p.total)) }
    val back = shop.returns.values.filter { it.purchase == p.id }.sortedBy { it.at }
    val money = p.installments.active
    if (money.isNotEmpty() || back.isNotEmpty()) el("div", "list") {
        for (m in money) button("", "item") { paidDetails(m) { purchaseDetails(shop.purchases.getValue(p.id)) } }.apply {
            el("span", "name") { el("span", text = "Paid, ${shop.methodLabel(m.methodId)}"); el("small", text = listOf(whenText(m.at), m.by).filter { it.isNotEmpty() }.joinToString(" · ")) }
            el("span", "amount", formatMoney(m.amount))
        }
        for (r in back) button("", "item") { returnDetails(r) }.apply {
            el("span", "name") { el("span", text = "Returned" + if (r.cancelled) ", cancelled" else ""); el("small", text = "${whenText(r.at)} · ${r.lines.joinToString { "${it.qty} ${it.name}" }}") }
            el("span", if (r.cancelled) "amount gone" else "amount", formatMoney(r.total))
        }
    }
    val photos = shop.photosOf(p.id)
    if (photos.isNotEmpty()) el("div", "pills wrap") {
        for (photo in photos) button("", "shot", "Open the photo") { photoDetails(photo, p) }.el("img") { setAttribute("src", photo.image); setAttribute("alt", "") }
    }
    if (p.cancelled) return@sheet
    val left = shop.leftOf(p)
    if (left > 0) {
        if (left != p.total) el("div", "row total") { el("span", text = "Still to pay"); el("strong", text = formatMoney(left)) }
        val paid = methodPills("Paid since then?", later = false)
        lateinit var amount: HTMLInputElement
        fold("Only a part") { amount = field("Amount", mode = "decimal") }
        button("Mark as paid", "pill strong wide") {
            act {
                val sum = if (amount.value.isBlank()) left else price(amount, "amount")
                till.payPurchase(p.id, paid(), sum)
                close()
                render()
                toast("Paid ${formatMoney(sum)}" + if (sum < left) ". ${formatMoney(left - sum)} left" else "")
            }
        }
    }
    choosePhoto(if (photos.isEmpty()) "Add a photo of the receipt" else "Add another photo") { till.attach(p.id, it); purchaseDetails(p) }
    if (!rules.stock && shop.returnable(p).isNotEmpty()) button("Return goods", "link wide") { returnGoods(p) }
    button("Cancel this purchase", "link wide") {
        sheet("Cancel this purchase?") { done ->
            el("p", text = "Its items leave your stock again. It stays in the list as cancelled.")
            submit("Cancel purchase") { till.cancelPurchase(p.id); done(); render(); toast("Purchase cancelled") }
        }
    }
}

private fun Element.choosePhoto(label: String, then: suspend (String) -> Unit) {
    val file = kotlinx.browser.document.createElement("input") as HTMLInputElement
    file.type = "file"
    file.accept = "image/*"
    button(label, "link wide") { file.click() }
    file.onchange = { file.files?.item(0)?.let { f -> act { then(paperPhoto(f)) } } }
}

private fun photoDetails(photo: Photo, p: Purchase): Unit = sheet("Photo") { _ ->
    el("img", "paperphoto") { setAttribute("src", photo.image); setAttribute("alt", "Photo of the receipt") }
    button("Remove this photo", "link wide") { act { till.detach(photo.id); purchaseDetails(p) } }
}

/** A payment to a supplier. One amount can be for several purchases, and is taken back as one. */
private fun paidDetails(m: Installment, then: () -> Unit): Unit = sheet("Payment") { _ ->
    val all = shop.purchases.values.flatMap { it.installments.active }.filter { it.id == m.id }
    el("p", "change", formatMoney(all.sumOf { it.amount }))
    el("p", "note", listOf(whenText(m.at), shop.methodLabel(m.methodId), m.by).filter { it.isNotEmpty() }.joinToString(" · "))
    if (all.size > 1) el("p", "note", "For ${all.size} purchases together.")
    button("Take this payment off", "link wide") { act { till.cancelSupplierPayment(m.id); render(); then(); toast("Taken off") } }
}

private fun returnGoods(p: Purchase): Unit = sheet("Return goods") { close ->
    el("p", "note", "Enter how many go back. They leave your stock.")
    val rows = shop.returnable(p).map { l -> l to field("${l.name} (${l.qty} at most)", mode = "numeric") }
    val owed = shop.leftOf(p) > 0
    var how = if (owed) UNPAID else ""
    el("p", "note", "How do you get the money back?")
    val pills = el("div", "pills wrap") { setAttribute("role", "group"); setAttribute("aria-label", "How do you get the money back?") }
    fun show() {
        pills.textContent = ""
        for ((id, name) in listOf(UNPAID to if (owed) "Off what I owe" else "Later") + shop.activeMethods.map { it.id to it.label }) pills.button(name, if (id == how) "pill on" else "pill") { how = id; show() }.setAttribute("aria-pressed", "${id == how}")
    }
    show()
    submit("Return them") {
        till.returnGoods(p.id, rows.filter { it.second.value.isNotBlank() }.map { (l, f) -> l.copy(qty = count(f.value)) }.filter { it.qty > 0 }, how)
        note("return")
        close()
        render()
        toast("Returned. They left your stock.")
    }
}

private fun returnDetails(r: Return): Unit = sheet("Returned goods") { close ->
    el("p", "note", listOf(whenText(r.at), if (r.methodId == UNPAID) "Off what you owe" else shop.methodLabel(r.methodId), r.owner, if (r.cancelled) "Cancelled" else "").filter { it.isNotEmpty() }.joinToString(" · "))
    for (l in r.lines) el("div", "row") { el("span", text = "${l.qty} × ${l.name}"); el("span", "amount", formatMoney(l.amount)) }
    if (!r.cancelled) button("Cancel this return", "link wide") { act { till.cancelReturn(r.id); close(); render(); toast("Return cancelled") } }
}

// Suppliers

internal fun suppliers(): Unit = sheet("Suppliers") { _ ->
    val all = shop.supplierAccounts()
    val owed = all.sumOf { it.owed }
    el("p", "change", if (owed > 0) "You owe ${formatMoney(owed)}" else "You owe nothing")
    el("div", "list") {
        for (a in all) button("", "item") { supplier(a.name) }.apply {
            el("span", "name") { el("b", text = a.name); el("small", text = shop.supplier(a.name)?.phone ?: "") }
            el("span", "amount", if (a.owed > 0) formatMoney(a.owed) else "")
        }
    }
    button("Add supplier", "link wide") { editSupplier("") }
}

private fun supplier(name: String): Unit = sheet(name) { _ ->
    val a = shop.supplierAccount(name)
    val about = shop.supplier(name)
    el("p", "change", if (a.owed > 0) "You owe ${formatMoney(a.owed)}" else if (a.credit > 0) "They owe you ${formatMoney(a.credit)}" else "You owe nothing")
    el("p", "note", listOfNotNull(about?.phone, about?.email, about?.note).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { "No number or e-mail address" })
    if (a.owed > 0) button("Pay ${a.name}", "pill strong wide") { withMethod { paySupplier(a) } }
    button("Change details", "pill wide") { editSupplier(name) }
    val bought = shop.purchases.values.filter { it.supplier.equals(name, ignoreCase = true) }.sortedByDescending { it.at }
    el("div", "list") {
        for (p in bought.take(30)) button("", "item") { purchaseDetails(p) }.apply {
            val left = shop.leftOf(p)
            el("span", "name") { el("b", text = whenText(p.at)); el("small", text = listOf(if (p.cancelled) "Cancelled" else if (left > 0) "${formatMoney(left)} left to pay" else "", p.lines.joinToString { "${it.qty} ${it.name}" }).filter { it.isNotEmpty() }.joinToString(" · ")) }
            el("span", if (p.cancelled) "amount gone" else "amount", formatMoney(p.total))
        }
    }
}

private fun paySupplier(a: SupplierAccount): Unit = sheet("Pay ${a.name}") { _ ->
    val amount = field("Amount", priceText(a.owed), "decimal")
    val paid = methodPills("How did you pay?", later = false)
    if (a.left.size > 1) el("p", "note", "The oldest purchase is paid first.")
    submit("Save payment") {
        val sum = price(amount, "amount")
        till.paySupplier(a.name, sum, paid())
        render()
        supplier(a.name)
        toast("Paid ${formatMoney(sum)}")
    }
}

private fun editSupplier(old: String): Unit = sheet(if (old.isEmpty()) "New supplier" else old) { _ ->
    val now = shop.supplier(old)
    val name = field("Name", old)
    val phone = field("Phone (optional)", now?.phone ?: "", "tel")
    val email = field("E-mail (optional)", now?.email ?: "", "email")
    val about = field("Note (optional)", now?.note ?: "", hint = "Delivers on Mondays")
    submit("Save") { till.saveSupplier(old, name.value, phone.value, email.value, about.value); render(); supplier(name.value.trim()) }
    if (old.isEmpty()) name.focus()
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
