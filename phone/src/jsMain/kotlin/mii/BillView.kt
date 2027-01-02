package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element

/** A bill as it is on paper, for the printer and for whoever opens its link. [customer] is only known on the till. */
internal fun Element.billView(bill: Bill, customer: String = "") = el("article", "bill") {
    if (bill.shop.isNotEmpty()) el("p", "shop", bill.shop)
    el("h1", text = bill.title)
    el("div", "row note") { el("span", text = bill.at); el("span", text = "No. ${bill.number}") }
    if (customer.isNotEmpty()) el("p", text = customer)
    el("table") {
        for (l in bill.lines) el("tr") {
            el("td") { el("span", text = l.name); el("small", "under", "${l.qty} × ${formatMoney(l.rate)}") }
            el("td", text = formatMoney(l.amount))
        }
        val (inside, added) = bill.taxes.partition { it.included }
        if (added.isNotEmpty()) amounts("Before tax", bill.lines.sumOf { it.amount })
        for (tax in added) amounts(tax.label, tax.amount)
        el("tr", "sum") { el("td", text = "Total"); el("td", text = formatMoney(bill.total)) }
        for (tax in inside) amounts("${tax.label} in the total", tax.amount)
    }
    if (bill.paid > 0) el("table") { amounts("Paid so far", bill.paid); amounts("Still to pay", bill.due).className = "sum" }
    el("p", "state", bill.status)
    if (bill.paidBy.size > 1) el("table") { for ((label, sum) in bill.paidBy) amounts(label, sum) }
    el("p", "note", "This is not a tax invoice.")
}

/**
 * Opens the phone's own print window, which is where the printer is chosen. What is printed stays on the page, hidden, until
 * the next one: some phones only read it after this has returned.
 */
internal fun printBill(bill: Bill, customer: String) {
    document.querySelector(".paper")?.remove()
    document.body!!.el("div", "paper") { billView(bill, customer) }
    window.print()
}
