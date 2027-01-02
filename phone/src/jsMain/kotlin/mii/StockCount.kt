package mii

import kotlin.js.Date
import org.w3c.dom.*

private fun now() = Date.now().toLong()

internal fun whenText(at: Long): String = localDateTime(at).let { (date, time) -> "${shortDate(date, localDateTime(startOfToday()).first)}, ${time.take(5)}" }

/** What is waiting for someone, above the items on the Stock page. */
internal fun Element.stockNews() {
    val low = shop.lowStock()
    if (low.isNotEmpty()) el("div", "row remind") {
        el("span", text = if (low.size == 1) "${low[0].item.name} is running low." else "${low.size} items are running low.")
        button("Shopping list", "pill") { shoppingList() }
    }
    val mine = shop.openCounts.filter { it.state == CountState.DRAFT && it.owner == user?.name && it.lines.isNotEmpty() }
    for (c in mine) el("div", "row remind") {
        el("span", text = "Your count of ${countOf(c.lines.size, "item")} is not finished.")
        button("Go on", "pill") { countStock(c) }
    }
    for (c in shop.openCounts.filter { it.state == CountState.WAITING }) el("div", "row remind") {
        el("span", text = if (c.owner == user?.name) "Your count waits for an admin." else "${c.owner} counted ${countOf(c.lines.size, "item")}.")
        button(if (till.isAdmin) "Check it" else "See it", "pill") { countDetails(c.id) }
    }
    el("div", "pills wrap") {
        button("Count stock") { shop.openCounts.firstOrNull { it.state == CountState.DRAFT && it.owner == user?.name }.let { countStock(it ?: Count(stamp().id, user?.name ?: "", now())) } }
        button("Lost stock") { lostStock() }
        button("Look back") { lookBack() }
    }
}

private fun Element.timeFields(at: Long?): Pair<HTMLInputElement, HTMLInputElement> {
    val box = el("div", "two even")
    val (date, time) = localDateTime(at ?: now())
    val day = box.field("Day", date).apply { type = "date"; max = localDateTime(now()).first; value = date }
    val clock = box.field("Time", time.take(5)).apply { type = "time"; value = time.take(5) }
    // A day that is over was counted after its last sale, unless someone says otherwise.
    day.onchange = { clock.value = if (day.value == localDateTime(now()).first) localDateTime(now()).second.take(5) else "23:59"; null }
    return day to clock
}

private fun momentIn(fields: Pair<HTMLInputElement, HTMLInputElement>): Long =
    requireNotNull(momentOf(fields.first.value, fields.second.value, now(), ::startOfDay, ::localDateTime)) { "Choose a day and a time" }.also { require(it <= now()) { "That moment is still to come" } }

/** Type how many there are. What is left empty is not counted, and 0 is a count. */
internal fun countStock(from: Count): Unit = sheet("Count stock") { close ->
    if (shop.activeItems.isEmpty()) { el("p", text = "Add items first, then count them."); submit("OK") { close() }; return@sheet }
    var count = from
    var group: String? = null
    el("p", "note", "Enter how many there are. Leave empty what you did not count.")
    lateinit var moment: Pair<HTMLInputElement, HTMLInputElement>
    val earlier = fold("Counted at another time", count.at != null) {
        moment = timeFields(count.at)
        el("p", "note", "Everything sold or bought after that is taken into account.")
    }
    val find = field("Find an item", hint = "Name or barcode")
    val tools = el("div", "pills")
    val list = el("div", "list counting")
    val said = mutableMapOf<String, HTMLElement>()
    fun whole() = count.copy(at = if (earlier.asDynamic().open as Boolean) momentIn(moment) else null)
    fun tell() {
        val found = try { shop.variances(whole()).associateBy { it.code } } catch (e: IllegalArgumentException) { emptyMap() }
        for ((code, place) in said) place.textContent = found[code]?.let { "Expected ${it.expected} · ${varianceText(it.difference)}" } ?: ""
    }
    /** Kept at once, so that nothing is lost when the phone is locked or put away. */
    fun keep() = act { if (count.lines.isNotEmpty() || count.id in shop.counts) { count = whole(); till.saveCount(count) } }
    fun show() {
        tools.textContent = ""
        tools.button("Scan") { scanOne { code -> shop.scanned(code).let { i -> countStock(count); if (i == null) toast("No item has this barcode") else (document(i.code))?.focus() } } }
        if (shop.groups.size > 1) for (g in listOf(null) + shop.groups) tools.button(g ?: "All", if (g == group) "pill on" else "pill") { group = g; show() }.setAttribute("aria-pressed", "${g == group}")
        list.textContent = ""
        said.clear()
        val text = find.value.trim()
        for (i in shop.activeItems.filter { (group == null || it.group == group) && (it.name.contains(text, true) || (text.isNotEmpty() && it.barcode.contains(text))) }) list.el("label", "item") {
            el("span", "name") { el("b", text = i.name); said[i.code] = el("small", text = "") }
            val input = el("input") as HTMLInputElement
            input.setAttribute("inputmode", "numeric")
            input.setAttribute("aria-label", "How many ${i.name}")
            input.setAttribute("data-code", i.code)
            input.autocomplete = "off"
            input.placeholder = i.uom
            input.value = count.lines.firstOrNull { it.code == i.code }?.qty?.toString() ?: ""
            input.oninput = {
                val qty = input.value.trim().toIntOrNull()?.takeIf { it >= 0 }
                count = count.copy(lines = count.lines.filter { it.code != i.code } + listOfNotNull(qty?.let { Counted(i.code, it, now()) }))
                tell()
            }
            input.onchange = { if (input.value.isNotBlank() && count.lines.none { it.code == i.code }) toast("Enter a whole number"); keep(); null }
        }
        tell()
    }
    find.oninput = { show() }
    // Enter would finish the count before it is done.
    find.onkeydown = { if (it.key == "Enter") { it.preventDefault(); (list.querySelector("input") as? HTMLElement)?.focus() } }
    for (f in listOf(moment.first, moment.second)) f.addEventListener("input", { tell() })
    earlier.addEventListener("toggle", { tell() })
    show()
    submit("Check the count") {
        count = whole()
        require(count.lines.isNotEmpty()) { "Count at least one item" }
        till.saveCount(count)
        checkCount(count)
    }
    if (from.id in shop.counts) button("Throw this count away", "link wide") { act { till.cancelCount(count.id); close(); render() } }
}

private fun document(code: String): HTMLElement? {
    val all = kotlinx.browser.document.querySelectorAll(".counting input")
    return (0 until all.length).map { all.item(it) as HTMLElement }.firstOrNull { it.getAttribute("data-code") == code }
}

/** What was expected, what is there, and what that does to the stock of this moment. */
private fun Element.variances(count: Count) {
    val found = shop.variances(count)
    el("table") {
        el("tr") { for (h in listOf("Item", "Expected", "Counted", "")) el("th", text = h) }
        for (v in found.sortedBy { it.difference == 0 }) el("tr") {
            el("td") {
                el("span", text = v.name)
                if (!count.isOver && v.after != v.before) el("small", "under", "In stock now ${v.before}, then ${v.after}")
            }
            for (t in listOf("${v.expected}", "${v.counted}", varianceText(v.difference))) el("td", text = t)
        }
    }
    val (short, over) = found.values()
    if (till.isAdmin && found.any { it.difference != 0 }) el("p", "note", if (short == 0L && over == 0L) "Nobody entered what these items cost, so there is no value." else "At cost: ${formatMoney(-short)} short, ${formatMoney(over)} over.")
}

private fun checkCount(count: Count): Unit = sheet("Check the count") { close ->
    el("p", "note", if (count.at == null) "Counted just now." else "Counted ${whenText(count.at)}. What moved after that is taken into account.")
    variances(count)
    val note = field("Note (optional)", count.note)
    submit(if (till.isAdmin) "Save this count" else "Send to an admin") {
        till.finishCount(count.copy(note = note.value.trim()))
        note("count")
        close()
        render()
        toast(if (till.isAdmin) "${countOf(count.lines.size, "item")} counted" else "An admin has to approve it")
    }
    button("Go on counting", "link wide") { countStock(count) }
}

internal fun countDetails(id: String): Unit = sheet("Stock count") { close ->
    val c = shop.counts.getValue(id)
    el("p", "note", "Counted ${whenText(c.countedAt)} by ${c.owner}." + (c.decidedAt?.let { " ${if (c.state == CountState.APPROVED) "Approved" else "Cancelled"} ${whenText(it)} by ${c.decidedBy}." } ?: ""))
    if (c.note.isNotEmpty()) el("p", text = c.note)
    variances(c)
    if (c.state == CountState.WAITING && till.isAdmin) {
        submit("Approve") { till.approveCount(id); close(); render(); toast("${countOf(c.lines.size, "item")} counted") }
        button("Give it back to ${c.owner}", "pill wide") { act { till.returnCount(id); close(); render() } }
    }
    button("Save as PDF", "pill wide") { act { saveFile("stock-count-${localDateTime(c.countedAt).first}.pdf", "application/pdf", shop.countPdf(c, team?.shop ?: "", ::localDateTime)) } }
    if (c.state != CountState.CANCELLED && till.isAdmin) button("Cancel this count", "link wide") {
        sheet("Cancel this count?") { done ->
            el("p", text = "Your stock goes back to what it was without it.")
            submit("Cancel count") { till.cancelCount(id); done(); render(); toast("Count cancelled") }
        }
    }
}

// Lost stock

private fun lostStock(code: String? = null): Unit = sheet("Lost stock") { close ->
    var item = code?.let { shop.items[it] }
    var reason = ""
    el("p", "note", "For what is damaged, expired or wasted. It leaves your stock.")
    val chosen = el("p", "change", item?.name ?: "")
    val qty: HTMLInputElement
    val pick = el("div", "stack")
    val reasons: HTMLElement
    qty = field("How many", mode = "numeric")
    reasons = el("div", "pills wrap") { setAttribute("role", "group"); setAttribute("aria-label", "What happened") }
    fun show() {
        reasons.textContent = ""
        for (r in LOSS_REASONS) reasons.button(r, if (r == reason) "pill on" else "pill") { reason = r; show() }.setAttribute("aria-pressed", "${r == reason}")
    }
    show()
    if (item == null) pick.itemPicker("Which item") { item = it; chosen.textContent = it.name; pick.textContent = ""; qty.focus() }
    val note = field("Note (optional)")
    submit("Take it off the stock") {
        val it = requireNotNull(item) { "Choose an item" }
        till.lose(it.code, count(qty.value), reason, note.value)
        note("loss")
        close()
        render()
        toast("${qty.value.trim()} ${it.name} taken off")
    }
}

// Looking back

private fun lookBack(): Unit = sheet("Look back") { _ ->
    fun Element.way(title: String, about: String, action: () -> Unit) = button("", "item", action = action).apply { el("span", "name") { el("b", text = title); el("small", text = about) }; el("span", "go", "›") }
    val counts = shop.pastCounts
    val lost = shop.losses.values.sortedByDescending { it.at }
    el("div", "list") {
        way("Stock on a past day", "What you had, and what it was worth") { stockOn() }
        way("Counts", if (counts.isEmpty()) "None yet" else "Last ${whenText(counts[0].countedAt)}") { pastCounts() }
        way("Lost stock", if (lost.isEmpty()) "Nothing yet" else countOf(lost.size, "entry").replace("entrys", "entries")) { losses() }
    }
}

private fun stockOn(): Unit = sheet("Stock on a past day") { _ ->
    val fields = timeFields(startOfToday() - 1)
    val list = el("div", "list")
    val worth = el("p", "change")
    fun show() {
        list.textContent = ""
        worth.textContent = ""
        val until = momentOf(fields.first.value, fields.second.value, now(), ::startOfDay, ::localDateTime) ?: return
        for (l in shop.stock(until + 1)) list.el("div", "item") { el("span", "name", l.item.name); el("span", "amount", "${l.balance}") }
        if (till.isAdmin) worth.textContent = "Worth ${formatMoney(shop.stockValue(until + 1))} at cost"
    }
    val before = fields.first.onchange
    fields.first.onchange = { before?.invoke(it); show(); null }
    fields.second.onchange = { show(); null }
    show()
}

private fun pastCounts(): Unit = sheet("Counts") { _ ->
    val list = shop.pastCounts
    if (list.isEmpty()) el("p", "note", "Your counts are kept here.")
    el("div", "list") {
        for (c in list.take(60)) button("", "item") { countDetails(c.id) }.apply {
            val (short, over) = shop.variances(c).values()
            el("span", "name") { el("b", text = whenText(c.countedAt)); el("small", text = listOf(countOf(c.lines.size, "item"), c.owner, if (c.state == CountState.CANCELLED) "Cancelled" else "").filter { it.isNotEmpty() }.joinToString(" · ")) }
            if (till.isAdmin) el("span", if (c.state == CountState.CANCELLED) "amount gone" else "amount", formatMoney(short + over))
        }
    }
}

private fun losses(): Unit = sheet("Lost stock") { _ ->
    val list = shop.losses.values.sortedByDescending { it.at }
    if (list.isEmpty()) el("p", "note", "Nothing was lost.")
    else if (till.isAdmin) el("p", "note", "Last 30 days: ${formatMoney(list.filter { !it.cancelled && it.at >= startOfDay(now(), -30) }.sumOf { it.value })} at cost")
    el("div", "list") {
        for (l in list.take(100)) button("", "item") { lossDetails(l) }.apply {
            el("span", "name") { el("b", text = "${l.qty} ${l.name}"); el("small", text = listOf(l.reason, whenText(l.at), l.owner, if (l.cancelled) "Cancelled" else "").filter { it.isNotEmpty() }.joinToString(" · ")) }
            if (till.isAdmin) el("span", if (l.cancelled) "amount gone" else "amount", formatMoney(l.value))
        }
    }
}

private fun lossDetails(l: Loss): Unit = sheet("${l.qty} ${l.name}") { close ->
    el("p", "note", listOf(l.reason, whenText(l.at), l.owner, if (l.cancelled) "Cancelled" else "").filter { it.isNotEmpty() }.joinToString(" · "))
    if (l.note.isNotEmpty()) el("p", text = l.note)
    if (!l.cancelled && till.isAdmin) button("It was not lost", "link wide") { act { till.cancelLoss(l.id); close(); render(); toast("${l.qty} ${l.name} put back") } }
    else if (!l.cancelled) el("p", "note", "Wrong? An admin can put it back.")
}

internal fun itemHistory(item: Item, all: Boolean = false): Unit = sheet("${item.name}: history") { _ ->
    val list = shop.historyOf(item.code) { localDateTime(it).first }
    if (list.isEmpty()) el("p", "note", "Nothing happened to it yet.")
    el("div", "list") {
        for (e in if (all) list else list.take(40)) el("div", "item") {
            el("span", "name") { el("b", text = e.what); el("small", text = listOf(if (e.what == "Sold") shortDate(localDateTime(e.at).first, localDateTime(startOfToday()).first) else whenText(e.at), e.by, if (e.change > 0) "+${e.change}" else "${e.change}").filter { it.isNotEmpty() }.joinToString(" · ")) }
            el("span", "amount", "${e.balance}")
        }
    }
    if (!all && list.size > 40) button("Show all ${list.size}", "link") { itemHistory(item, all = true) }
}

/** When to warn about an item, and how many to buy then. */
internal fun Element.lowStockFields(item: Item): suspend () -> Unit {
    lateinit var low: HTMLInputElement
    lateinit var order: HTMLInputElement
    fold("Low stock warning", item.low != null) {
        el("div", "two even") {
            low = field("Warn at", item.low?.toString() ?: "", "numeric", "No warning")
            order = field("Buy this many", item.orderQty.takeIf { it > 0 }?.toString() ?: "", "numeric", "Mii decides")
        }
    }
    return {
        val at = if (low.value.isBlank()) null else count(low.value)
        val qty = if (order.value.isBlank()) 0 else count(order.value)
        if (at != item.low || qty != item.orderQty) till.saveLow(item.code, at, qty)
    }
}

internal fun shoppingList(): Unit = sheet("Shopping list") { _ ->
    val low = shop.lowStock()
    if (low.isEmpty()) { el("p", "note", "Nothing is running low. Tap an item under Stock to set when to warn you."); return@sheet }
    el("div", "list") {
        for (l in low) el("div", "item") {
            el("span", "name") { el("b", text = "${l.qty} × ${l.item.name}"); el("small", text = listOf("${l.balance} left", shop.offerText(l.item.code)).filter { it.isNotEmpty() }.joinToString(" · ")) }
            if (l.cost != null) el("span", "amount", formatMoney(l.cost * l.qty))
        }
    }
    button("Send the list", "pill strong wide") { act { note("list"); if (!sendText("shopping-list.txt", shoppingList(low, team?.shop ?: ""))) toast("Not sent") } }
    if (till.isAdmin) button("Record it as bought", "pill wide") { withMethod { newPurchase(low) } }
}
