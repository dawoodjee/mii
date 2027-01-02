package mii

import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import kotlin.js.Date

private fun now() = Date.now().toLong()

// What was earned, the cash in the drawer, and Fi

private fun Element.rows(list: List<SumRow>) = el("table") {
    for (r in list) if (r.text == null) amounts(r.label, r.sum).apply { if (r.bold) className = "sum" } else el("tr") { el("td", text = r.label); el("td", text = r.text) }
}

/** The report's page for an admin: gross profit first, and the rest behind its name. */
internal fun Element.profitPage(span: Span) {
    if (rules.stock) {
        el("p", "note", "ERPNext keeps your stock and what it cost, so look there for the profit and the stock value.")
        cashFold(shop.cashBook(span.from, span.until))
        return
    }
    val f = shop.finances(span)
    val p = f.profit
    if (p.items.isEmpty() && p.missing.isEmpty()) el("p", "note", "Nothing sold.") else {
        rows(p.rows())
        if (p.missing.isNotEmpty()) el("p", "note", "Mii did not know what ${countOf(p.missing.sumOf { it.qty }, "piece")} cost when they were sold, so they are not in the profit.")
        if (p.missing.isNotEmpty()) fold("Sold without a known cost") {
            el("table") { for (i in p.missing) el("tr") { el("td") { el("span", text = i.name); el("small", text = " × ${i.qty}") }; el("td", text = formatMoney(i.sales)) } }
            el("p", "note", "Record what you buy, or add the order price when you count. It counts from then on.")
        }
        if (p.items.isNotEmpty()) fold("By item") {
            el("table") {
                el("tr") { for (h in listOf("", "Profit", "Margin")) el("th", text = h) }
                for (i in p.items) el("tr") {
                    el("td") { el("span", text = i.name); el("small", text = " × ${i.qty}") }
                    el("td", text = formatMoney(i.gross))
                    el("td", text = marginText(i.gross, i.sales) ?: "–")
                }
            }
        }
    }
    fold("After expenses") {
        rows(p.afterwards())
        if (p.unvalued > 0) el("p", "note", "Lost or miscounted stock without a known cost is not in this.")
        el("p", "note", "Stock you buy is no expense here. It counts when you sell it.")
    }
    fold("Stock value") {
        el("p", "change", formatMoney(f.stockValue))
        el("p", "note", "What the stock cost you, ${if (span.until > now()) "now" else "at the end of this time"}.")
        if (f.uncosted.isNotEmpty()) el("p", "note", "Not in it, because nobody entered what they cost: ${f.uncosted.take(10).joinToString { it.item.name }}${if (f.uncosted.size > 10) " and ${f.uncosted.size - 10} more" else ""}.")
        el("table") {
            for (w in f.stock.filter { it.value != null }.take(50)) el("tr") { el("td") { el("span", text = w.item.name); el("small", text = " × ${w.qty}") }; el("td", text = formatMoney(w.value!!)) }
        }
    }
    cashFold(f.cash)
    fold("How this is worked out") {
        el("p", "note", p.moneyText())
        el("p", "note", "A sale counts on the day it was closed, paid or not. Each item costs the average of what you paid for the stock you had then.")
    }
}

private fun Element.cashFold(cash: CashBook) = fold("Cash") {
    if (cash.isEmpty) el("p", "note", "No cash came in or went out.") else rows(cash.rows())
}

/** Change that goes in, or money that goes to the bank. */
internal fun moveCash(): Unit = sheet("Cash in or out") { close ->
    val mine = shop.openShift(user?.name ?: "") ?: return@sheet close()
    var out = true
    var why = ""
    val reasons by lazy { el("div", "pills wrap") }
    lateinit var ways: HTMLElement
    fun show() {
        ways.textContent = ""
        for ((label, value) in listOf("Take out" to true, "Put in" to false)) ways.button(label, if (out == value) "pill on" else "pill") { out = value; why = ""; show() }.setAttribute("aria-pressed", "${out == value}")
        reasons.textContent = ""
        for (r in if (out) CASH_OUT else CASH_IN) reasons.button(r, if (r == why) "pill on" else "pill") { why = r; show() }.setAttribute("aria-pressed", "${r == why}")
    }
    el("p", "note", "For money you did not spend, like change or cash for the bank. Expenses go under More, Petty cash.")
    ways = el("div", "pills wrap")
    val amount = field("Amount", mode = "decimal")
    show()
    val note = field("Note (optional)")
    val moves = shop.cashMoves(mine)
    if (moves.isNotEmpty()) fold("This shift") { cashMoves(moves, close) }
    submit("Save") {
        val sum = price(amount, "amount")
        till.moveCash(if (out) -sum else sum, why, note.value)
        close()
        render()
        toast("${formatMoney(sum)} ${if (out) "taken out" else "put in"}")
    }
}

private fun Element.cashMoves(moves: List<CashMove>, close: () -> Unit) = el("div", "list") {
    for (m in moves) el("div", "item") {
        el("span", "name") { el("b", text = "${m.why}, ${formatMoney(m.amount)}"); el("small", text = listOf(localDateTime(m.at).second.take(5), m.note).filter { it.isNotEmpty() }.joinToString(" · ")) }
        val mine = shop.openShift(user?.name ?: "")?.let { m in shop.cashMoves(it) } == true
        if (mine || till.isAdmin) button("Cancel", "link", "Cancel ${m.why}, ${formatMoney(m.amount)}") { act { till.cancelCash(m.id); close(); render(); toast("Cancelled") } }
    }
}

/** What belongs to the cash of a shift, below its sums. */
internal fun Element.shiftCash(s: Shift, close: () -> Unit) {
    val moves = shop.cashMoves(s)
    if (moves.isNotEmpty()) fold("Cash put in and taken out") { cashMoves(moves, close) }
    val changed = shop.changedSince(s)
    if (changed != 0L) el("p", "note", "Something of this shift was corrected or came in after it was closed. There should now have been ${formatMoney(s.expected + changed)}: ${differenceText(s.counted - s.expected - changed)}.")
}

// Fi

internal fun Element.fiPart() {
    if (!till.isAdmin) return
    el("h2", text = "Fi")
    val place = el("section", "erp") { setAttribute("aria-label", "Fi"); el("p", "note", "Connecting.") }
    fun show(fi: Fi) { place.textContent = ""; place.fi(fi, ::show) }
    launch({ e -> place.textContent = ""; place.el("p", "note", e.message ?: "That did not work") }) { show(till.fiStatus()) }
}

private fun Element.fi(fi: Fi, show: (Fi) -> Unit) {
    if (!fi.connected) {
        el("p", "note", "Send your expenses and purchases to your own Fi.")
        button("Connect Fi") { connectFi(show) }
        return
    }
    el("p") { el("b", text = fi.name) }
    el("p", "note", fi.site.substringAfter("//"))
    val sending = fi.waiting - fi.failed.size
    el("p", "note", when {
        fi.problem != null -> "${fi.problem} It will retry."
        sending > 0 -> "Sending. $sending waiting."
        fi.failed.isNotEmpty() -> "Fi refused ${fi.failed.size}."
        else -> "Up to date."
    }).setAttribute("role", "status")
    if (fi.failed.isNotEmpty()) el("div", "list") {
        for ((error, records) in fi.failed.groupBy { it.error }) el("div", "item") { el("span", "name") { el("b", text = records.joinToString(", ") { shop.spentName(it) }); el("small", text = error) } }
    }
    el("div", "pills wrap") {
        button("What is sent") {
            sheet("What is sent") { close ->
                val (expenses, purchases) = fiChoice(fi.expenses, fi.purchases)
                el("p", "note", "What is in Fi already stays there.")
                submit("Save") { show(till.fiUse(expenses.checked, purchases.checked)); close() }
            }
        }
        if (fi.failed.isNotEmpty() || fi.problem != null) button("Try again") {
            act { show(till.fiRetry()) }
            kotlinx.browser.window.setTimeout({ if (isConnected) launch({}) { show(till.fiStatus()) } }, 4000)
        }
        button("Disconnect") {
            sheet("Disconnect Fi?") { close ->
                el("p", text = "Nothing more is sent. What is in Fi stays there.")
                submit("Disconnect") { show(till.fiDisconnect()); close() }
            }
        }
    }
}

private fun Element.fiChoice(expenses: Boolean, purchases: Boolean) = Pair(
    check("Expenses", "What for, the note, amount and day", expenses),
    check("Purchases", "Supplier, items, and what was paid on them", purchases),
)

private fun connectFi(show: (Fi) -> Unit): Unit = sheet("Connect Fi") { close ->
    el("p", "note", "In Fi, choose Link Device and copy the link. It works once, for 10 minutes. Anyone who has it can use your Fi, so paste it only here.")
    val link = field("Link from Fi", mode = "url", hint = "fi://link?site=…")
    val (expenses, purchases) = fiChoice(true, true)
    val past = check("Also what is here already", "Otherwise only what you record from now on", false)
    submit("Connect") {
        val fi = till.fiConnect(link.value, expenses.checked, purchases.checked, past.checked)
        close()
        show(fi)
        toast("Connected to ${fi.name}")
    }
    link.focus()
}
