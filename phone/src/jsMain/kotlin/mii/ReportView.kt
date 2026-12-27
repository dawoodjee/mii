package mii

import org.w3c.dom.Element
import org.w3c.dom.HTMLElement

private const val TOP_ITEMS = 5

/** True when [Summary.days] holds months. */
val Summary.isByMonth: Boolean get() = days.isNotEmpty() && days.none { it.name.take(4).endsWith(" ") }

internal fun Element.amounts(name: String, vararg sums: Money): HTMLElement = el("tr") {
    el("td", text = name)
    for (sum in sums) el("td", text = if (sum == 0L) "–" else formatMoney(sum))
}

/** The report as the till shows it, and as whoever gets a link sees it. [openDay] is only there where the days can be opened. */
internal fun Element.summary(r: Summary, allItems: Boolean, showItems: () -> Unit, openDay: ((Part) -> Unit)? = null) {
    // Amounts too long for three columns get a line of their own, below the name.
    val wide = listOf(r.all.paid, r.all.unpaid, r.all.total).any { formatMoney(it).length > 9 }

    fun parts(title: String, list: List<Part>, open: ((Part) -> Unit)? = null) {
        if (list.isEmpty()) return
        el("h2", text = title)
        el("table") {
            fun line(p: Part, last: Boolean = false) {
                fun Element.name() { if (open == null || last) textContent = p.name else button(p.name, "day") { open(p) } }
                if (wide) el("tr", "who") { el("th") { setAttribute("colspan", "4"); name() } }
                amounts("", p.paid, p.unpaid, p.total).apply {
                    if (last) className = "sum"
                    if (!wide) firstElementChild!!.name()
                }
            }
            el("tr") { for (h in listOf("", "Paid", "Unpaid", "Total")) el("th", text = h) }
            for (p in list) line(p)
            if (list.size > 1) line(r.all, last = true)
        }
    }

    el("div", if (wide) "cards wide" else "cards") {
        for ((title, sum, count) in listOf(Triple("Paid", r.all.paid, r.paidCount), Triple("Unpaid", r.all.unpaid, r.all.count - r.paidCount), Triple("Total", r.all.total, r.all.count))) el("div") {
            el("small", text = title)
            el("strong", text = formatMoney(sum))
            el("small", text = countOf(count, "sale"))
        }
    }
    if (r.open.count > 0) el("p", "note", "Still open: ${countOf(r.open.count, "sale")}, ${formatMoney(r.open.total)}, not counted.")
    if (r.owed.count > 0) el("p", "note", "Owed from other days: ${countOf(r.owed.count, "sale")}, ${formatMoney(r.owed.total)}.")
    parts("Sales people", r.people)
    if (r.methods.isNotEmpty()) {
        el("h2", text = "Paid by")
        el("table") {
            for ((label, sum) in r.methods) amounts(label, sum)
            if (r.methods.size > 1) amounts("Total", r.all.paid).className = "sum"
        }
    }
    parts(if (r.isByMonth) "Months" else "Days", r.days, openDay)
    if (r.items.isNotEmpty()) {
        el("h2", text = "Items sold")
        el("table") {
            for (i in if (allItems) r.items else r.items.take(TOP_ITEMS)) el("tr") {
                el("td") { el("span", text = i.name); el("small", text = " × ${i.qty}") }
                el("td", text = formatMoney(i.amount))
            }
        }
        if (r.items.size > TOP_ITEMS) button(if (allItems) "Show fewer" else "Show all ${r.items.size}", "link more", action = showItems)
    }
    if (r.taxes.isNotEmpty()) {
        el("h2", text = "Tax in these sales")
        el("table") { for ((label, sum) in r.taxes) amounts(label, sum) }
    }
}
