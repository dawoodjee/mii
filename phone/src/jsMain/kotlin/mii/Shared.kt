package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.Element
import kotlin.js.Promise

/** The same files serve the till and the reports that it sends as a link. */
fun main() {
    if (window.location.pathname.startsWith("/r/")) openSharedReport() else openTill()
}

private val page get() = document.getElementById("app")!!

/**
 * A report that someone got as a link: /r/<id>#<key>. The server only has it locked, and the key stays in this browser.
 * Nothing here may start the till, which has the phone's own sales.
 */
private fun openSharedReport() = launch({ gone(it.message ?: "Try again later.") }) {
    val id = window.location.pathname.removePrefix("/r/")
    val how: dynamic = js("({ method: 'POST', credentials: 'omit', headers: { 'Content-Type': 'application/json' } })")
    how.body = toJson(mapOf("id" to id))
    val response = try {
        (window.asDynamic().fetch("/api/method/mii.api.read_report", how) as Promise<dynamic>).await()
    } catch (e: Throwable) {
        throw Exception("No connection.")
    }
    if (response.ok != true) throw Exception("Server problem. Try again later.")
    val answer = (response.json() as Promise<dynamic>).await().message
    if (answer.error != null) throw Exception("Links work for $REPORT_DAYS days, unless the shop stops them sooner.")
    val text = try {
        unseal(answer.sealed as String, window.location.hash.removePrefix("#"))
    } catch (e: Throwable) {
        throw Exception("The link is not complete. Copy all of it.")
    }
    val report = summaryFrom(docFrom(JSON.parse(text)))
    currency = report.currency
    show(report, false)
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

private fun gone(why: String) {
    page.textContent = ""
    page.el("main", "page report") {
        el("header") { el("h1", text = "This report can't be opened") }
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
