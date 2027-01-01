package mii

import org.w3c.dom.Element
import org.w3c.dom.HTMLElement

internal fun Element.amounts(name: String, vararg sums: Money): HTMLElement = el("tr") {
    el("td", text = name)
    for (sum in sums) el("td", text = if (sum == 0L) "–" else formatMoney(sum))
}

/** True when the amounts are too long for three columns. */
private val Summary.isWide get() = listOf(all.paid, all.unpaid, all.total).any { formatMoney(it).length > 9 }

/** What was paid by whom, how and when, for the till and for whoever gets a link. [openDay] is only there where the days can be opened. */
internal fun Element.summary(r: Summary, openDay: ((Part) -> Unit)? = null) {
    // Long amounts get a line of their own, below the name.
    val wide = r.isWide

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

    parts("Sales people", r.people)
    if (r.methods.isNotEmpty()) {
        el("h2", text = "Paid by")
        el("table") {
            for ((label, sum) in r.methods) amounts(label, sum)
            if (r.methods.size > 1) amounts("Total", r.all.paid).className = "sum"
        }
    }
    if (r.spent.isNotEmpty()) {
        el("h2", text = "Money out")
        el("table") {
            for ((label, sum) in r.spent) amounts(label, sum)
            if (r.spent.size > 1) amounts("Total", r.spent.sumOf { it.second }).className = "sum"
        }
    }
    parts(if (r.isByMonth) "Months" else "Days", r.days, openDay)
    if (r.taxes.isNotEmpty()) {
        el("h2", text = "Tax in these sales")
        el("table") { for ((label, sum) in r.taxes) amounts(label, sum) }
    }
}

/** The cards at the top: paid, unpaid and both together. */
internal fun Element.totals(r: Summary) {
    el("div", if (r.isWide) "cards wide" else "cards") {
        for ((title, sum, count) in listOf(Triple("Paid", r.all.paid, r.paidCount), Triple("Unpaid", r.all.unpaid, r.all.count - r.paidCount), Triple("Total", r.all.total, r.all.count))) el("div") {
            el("small", text = title)
            el("strong", text = formatMoney(sum))
            el("small", text = countOf(count, "sale"))
        }
    }
    if (r.open.count > 0) el("p", "note", "Still open: ${countOf(r.open.count, "sale")}, ${formatMoney(r.open.total)}, not counted.")
    if (r.owed.count > 0) el("p", "note", "Owed from other days: ${countOf(r.owed.count, "sale")}, ${formatMoney(r.owed.total)}.")
}

/** The items sold, all of them or only the best sellers with a button for the rest. */
internal fun Element.itemsSold(r: Summary, all: Boolean, showItems: (() -> Unit)? = null) {
    el("table") {
        for (i in if (all) r.items else r.items.take(TOP_ITEMS)) el("tr") {
            el("td") { el("span", text = i.name); el("small", text = " × ${i.qty}") }
            el("td", text = formatMoney(i.amount))
        }
    }
    if (showItems != null && r.items.size > TOP_ITEMS) button(if (all) "Show fewer" else "Show all ${r.items.size}", "link more", action = showItems)
}
