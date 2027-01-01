package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import kotlin.js.Promise

/** The same files serve the till, and the reports and bills that it sends as a link. */
fun main() {
    val path = window.location.pathname
    if (path.startsWith("/r/")) openSharedReport() else if (path.startsWith("/b/")) openSharedBill() else openTill()
}

private val page get() = document.getElementById("app")!!

/**
 * A report that someone got as a link: /r/<id>#<key>. The server only has it locked, and the key stays in this browser.
 * Nothing here may start the till, which has the phone's own sales.
 */
private fun openSharedReport() = launch({ gone("report", it.message ?: "Try again later.") }) {
    val (text) = read("read_report", "Links work for $REPORT_DAYS days, unless the shop stops them sooner.")!!
    val report = summaryFrom(docFrom(JSON.parse(text)))
    currency = report.currency
    show(report, false)
}

/** The link works, and says that it can't be opened any more. Everything else may be over in a moment. */
private class Gone(message: String) : Exception(message)

/** What the link of this page leads to, opened, with its version. Null when that is the one that the page shows already, [have]. */
private suspend fun read(method: String, gone: String, have: Int? = null): Pair<String, Int>? {
    val how: dynamic = js("({ method: 'POST', credentials: 'omit', headers: { 'Content-Type': 'application/json' } })")
    how.body = toJson(mapOf("id" to window.location.pathname.drop(3)) + if (have == null) emptyMap() else mapOf("have" to have))
    val response = try {
        (window.asDynamic().fetch("/api/method/mii.api.$method", how) as Promise<dynamic>).await()
    } catch (e: Throwable) {
        throw Exception("No connection.")
    }
    if (response.ok != true) throw Exception("Server problem. Try again later.")
    val answer = (response.json() as Promise<dynamic>).await().message
    if (answer.error != null) throw Gone(gone)
    if (answer.same == true) return null
    return try {
        unseal(answer.sealed as String, window.location.hash.removePrefix("#")) to (answer.version as? Int ?: 0)
    } catch (e: Throwable) {
        throw Gone("The link is not complete. Copy all of it.")
    }
}

private const val LOOK_AGAIN = 20_000

/** The bill of one sale, as it is now: /b/<id>#<key>. While the page is open, it follows what the shop adds to it. */
private fun openSharedBill() {
    var have: Int? = null
    var looking = false
    var over = false
    fun look() {
        if (looking || over || !Browser.visible) return
        looking = true
        launch({ e ->
            looking = false
            over = e is Gone
            // A connection that is away for a moment does not take the bill off the screen.
            if (over || have == null) gone("bill", e.message ?: "Try again later.")
        }) {
            read("read_report", "Links to a bill work until $REPORT_DAYS days after its last change, unless the shop stops them sooner.", have)?.let { (text, version) ->
                val bill = billFrom(docFrom(JSON.parse(text)))
                currency = bill.currency
                have = version
                show(bill)
            }
            looking = false
        }
    }
    look()
    window.setInterval({ look() }, LOOK_AGAIN)
    document.addEventListener("visibilitychange", { look() })
}

private fun show(bill: Bill) {
    val before = page.querySelector(".page")?.scrollTop ?: 0.0
    document.title = listOf("${bill.title} ${bill.number}", bill.shop).filter { it.isNotEmpty() }.joinToString(", ")
    page.textContent = ""
    page.el("main", "page") {
        setAttribute("aria-live", "polite")
        billView(bill)
        el("div", "row keep") {
            button("Print", "pill wide") { window.print() }
            button("PDF", "pill wide", "Get this bill as a PDF") { launch({}) { saveFile("${bill.title.lowercase()}-${bill.number}.pdf", "application/pdf", bill.asPdf()) } }
        }
        if (bill.state != BillState.PAID) el("p", "note keep-note", "This page follows the bill. What is added shows here by itself.")
        aboutMii()
        scrollTop = before
    }
}

private fun show(r: Summary, allItems: Boolean) {
    val before = page.querySelector(".page")?.scrollTop ?: 0.0
    page.textContent = ""
    page.el("main", "page report") {
        el("header") {
            el("div") {
                el("h1", text = r.shop.ifEmpty { "Sales report" })
                el("p", "note", r.title)
            }
        }
        totals(r)
        summary(r)
        if (r.items.isNotEmpty()) {
            el("h2", text = "Items sold")
            itemsSold(r, allItems) { show(r, !allItems) }
        }
        if (r.shifts.isNotEmpty()) {
            el("h2", text = "Shifts")
            el("table") { for (s in r.shifts) el("tr") { el("td") { el("span", text = s.owner); el("small", "under", s.time) }; el("td", text = differenceText(s.difference)) } }
        }
        el("div", "row keep") {
            button("PDF", "pill wide", "Get this report as a PDF") { launch({}) { saveFile("sales-${r.file}.pdf", "application/pdf", r.asPdf()) } }
            button("Excel", "pill wide", "Get this report as an Excel file") { launch({}) { saveFile("sales-${r.file}.xlsx", EXCEL, r.asExcel()) } }
        }
        el("p", "note", "Made ${r.made}.")
        aboutMii()
        scrollTop = before
    }
}

private fun gone(what: String, why: String) {
    page.textContent = ""
    page.el("main", "page report") {
        el("header") { el("h1", text = "This $what can't be opened") }
        el("p", text = why)
        aboutMii()
    }
}

private fun Element.aboutMii() = el("section", "about") {
    el("img") { setAttribute("src", "/r/files/mii-moss.webp"); setAttribute("alt", "Mii") }
    el("h3", text = "Your own till, on your phone")
    el("p", "note", "Mii sells without internet, counts your stock and makes reports like this one.")
    el("a", "pill strong", "Try Mii") { setAttribute("href", "https://mii.bantoo.app"); setAttribute("rel", "noopener") }
}
