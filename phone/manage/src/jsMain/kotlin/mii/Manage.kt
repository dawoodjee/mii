package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.*

/** The management app for whoever runs the server: who the shops are, who pays, what is offered, and how Mii is used. */

private enum class Page(val title: String) { Today("Today"), Shops("Shops"), Subscribers("Subscribers"), Insights("Insights"), Settings("Settings") }

private val root get() = document.getElementById("app") as HTMLElement
/** The same picture on every page, so that it does not load again and blink. */
private val logo by lazy { document.createElement("img").apply { setAttribute("src", "/manage/icon.png"); setAttribute("alt", "") } }
private var toastTimer = 0
/** Counts the pages that were opened, so that a slow answer for an earlier one is not shown. */
private var opened = 0
private var search = ""
private var kind = "All"
private var period = 90

fun main() {
    window.addEventListener("hashchange", { show() })
    show()
}

private fun go(where: String) { if (window.location.hash == "#$where") show() else window.location.hash = where }

/** The address says what is open, so that Back works and a shop can be linked to. */
private fun show() {
    val where = window.location.hash.removePrefix("#").ifEmpty { "Today" }
    val shop = where.substringAfter("shop/", "").ifEmpty { null }
    val page = if (shop != null) Page.Shops else Page.entries.firstOrNull { it.name == where } ?: Page.Today
    document.querySelector(".sheet")?.remove()
    root.textContent = ""
    root.className = "manage"
    root.el("nav") {
        setAttribute("aria-label", "Pages")
        appendChild(logo)
        for (p in Page.entries) button(p.title, if (p == page) "on" else "") { go(p.name) }.apply { if (p == page) setAttribute("aria-current", "page") }
    }
    val main = root.el("main", "page")
    document.title = "${page.title}, Mii Manage"
    load(main) {
        when {
            shop != null -> { val it = ask("shop", "team" to shop); { shop(it) } }
            page == Page.Today -> { val it = ask("today"); { today(it) } }
            page == Page.Shops -> { val it = ask("shops"); { shops(list(it)) } }
            page == Page.Subscribers -> { val it = ask("subscribers"); { subscribers(it) } }
            page == Page.Insights -> { val it = ask("insights", "days" to period); { insights(it, period, ::choosePeriod) } }
            else -> { val it = ask("settings"); { settings(it) } }
        }
    }
}

private fun choosePeriod(days: Int) { period = days; show() }

private fun load(place: Element, get: suspend () -> (Element.() -> Unit)) {
    val mine = ++opened
    place.textContent = ""
    place.el("p", "note", "Loading.")
    launch({ e ->
        if (mine == opened) {
            place.textContent = ""
            place.el("p", text = e.message ?: "That did not work")
            place.button("Try again") { show() }
        }
    }) {
        val build = get()
        if (mine == opened) {
            place.textContent = ""
            place.build()
        }
    }
}

private fun toast(text: String) {
    document.querySelector(".toast")?.remove()
    window.clearTimeout(toastTimer)
    val e = document.querySelector(".sheet")?.let { sheet ->
        sheet.el("div", "toast").also { sheet.prepend(it) }
    } ?: root.el("div", "toast")
    e.setAttribute("role", "status")
    e.el("span", text = text)
    toastTimer = window.setTimeout({ e.remove() }, 4000)
}

/** A panel over the page. [build] gets a function that closes it. */
private fun sheet(title: String, build: HTMLElement.(close: () -> Unit) -> Unit) {
    document.querySelector(".sheet")?.remove()
    val before = document.activeElement as? HTMLElement
    document.body!!.el("div", "sheet") {
        val shade = this
        fun close() {
            shade.querySelector(".toast")?.let { root.append(it) }
            shade.remove()
            before?.focus()
        }
        onclick = { if (it.target == shade) close() }
        onkeydown = { if (it.key == "Escape") close() }
        el("form", "panel") {
            setAttribute("role", "dialog")
            setAttribute("aria-label", title)
            setAttribute("aria-modal", "true")
            tabIndex = -1
            onsubmit = { it.preventDefault() }
            focus()
            el("div", "row") { el("h2", text = title); button("Close", "link") { close() } }
            build(::close)
        }
    }
}

/** A button that waits for the server and can't be pressed twice. */
private fun Element.submit(text: String, cls: String = "pill strong wide", action: suspend () -> Unit) = el("button", cls, text) {
    val button = this as HTMLButtonElement
    setAttribute("type", "submit")
    onclick = {
        it.preventDefault()
        if (!button.disabled) {
            button.disabled = true
            launch({ e -> button.disabled = false; toast(e.message ?: "That did not work") }) { action(); button.disabled = false }
        }
    }
}

private fun ago(seconds: Int?) = when {
    seconds == null -> "never"
    seconds < 90 -> "now"
    seconds < 5400 -> "${seconds / 60} min ago"
    seconds < 2 * 86400 -> (seconds / 3600).let { if (it == 1) "1 hour ago" else "$it hours ago" }
    else -> "${seconds / 86400} days ago"
}

fun some(n: Int, one: String, more: String = one + "s") = if (n == 1) "1 $one" else "$n $more"

private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

/** "2026-12-26 09:55" as "26 Dec 2026, 09:55". */
private fun date(iso: String): String {
    val (y, m, d) = iso.take(10).split("-")
    return "${d.toInt()} ${MONTHS[m.toInt() - 1]} $y" + iso.drop(11).take(5).let { if (it.isEmpty()) "" else ", $it" }
}

/** What a shop's plan comes down to, in a few words. */
private fun status(s: dynamic): String = when (s.status as String) {
    "deleted" -> "Deleted"
    "none" -> "No plan yet"
    "free" -> s.plan as String
    "waiting" -> "${s.plan}, not paid"
    "ended" -> "${s.plan}, ended ${date(s.until as String)}"
    else -> "${s.plan}, " + if (s.until == null) "paid once" else "paid until ${date(s.until as String)}"
}

private fun Element.shopRow(s: dynamic, about: String) = button("", "item") { go("shop/${s.id}") }.apply {
    el("span", "name") { el("b", text = s.name as String); el("small", text = about) }
    if (s.status != null) el("span", "state ${s.status}", status(s))
}

private fun Element.tile(value: String, label: String, note: String = "") = el("section", "stat") {
    el("p", "note", label)
    el("strong", text = value)
    if (note.isNotEmpty()) el("small", text = note)
}

private fun Element.group(title: String, rows: List<dynamic>, about: (dynamic) -> String) {
    if (rows.isEmpty()) return
    el("h2", text = title)
    el("div", "list") { for (s in rows) shopRow(s, about(s)) }
}

private fun phonesAndSeen(s: dynamic) = "${some(s.phones as Int, "phone")}, last seen ${ago(s.seen as Int?)}"

private fun Element.today(t: dynamic) {
    el("h1", text = "Today")
    el("div", "stats") {
        tile("${t.shops}", "Shops", if (t.new as Int > 0) "${t.new} new this week" else "None new this week")
        tile("${t.active}", "Seen this week", "On ${some(t.phones as Int, "phone")} in all")
        tile("${t.paid}", "Paid", "${t.free} free, ${t.none} without a plan")
        if (t.places_left != null) tile("${t.places_left}", "Founder places left", "Of ${t.places}")
    }
    group("Waiting for payment", list(t.waiting), ::phonesAndSeen)
    group("Ending soon", list(t.ending), ::phonesAndSeen)
    group("Ended", list(t.ended)) { "Nothing of this shop is analysed until it chooses again" }
    group("ERPNext problems", list(t.erpnext)) { it.problem as String }
    if (t.ask != true || t.how_to_pay != true) {
        el("h2", text = "To set up")
        el("div", "list") {
            if (t.how_to_pay != true) todo("Say how to pay", "Shops that choose a paid plan see nothing to pay to")
            if (t.ask != true) todo("Shops are not asked to choose a plan", "Until they are, nothing is analysed and nobody pays")
        }
    }
    if (listOf(t.waiting, t.ending, t.ended, t.erpnext).all { list(it).isEmpty() }) el("p", "quiet", "No shop needs you now.")
}

private fun Element.todo(title: String, about: String) = button("", "item") { go("Settings") }.apply {
    el("span", "name") { el("b", text = title); el("small", text = about) }
}

private val KINDS = listOf("All" to null, "Not paid" to "waiting", "Paid" to "paid", "Free" to "free", "No plan" to "none", "Ended" to "ended", "Deleted" to "deleted")

private fun Element.shops(all: List<dynamic>) {
    el("h1", text = "Shops")
    val field = field("Search", search, hint = "Name of the shop")
    val pills = el("div", "pills wrap")
    val place = el("div")
    fun fill() {
        pills.textContent = ""
        for ((title, status) in KINDS) {
            val n = all.count { if (status == null) it.status != "deleted" else it.status == status }
            if (status == null || n > 0) pills.button("$title $n", if (kind == title) "pill on" else "pill") { kind = title; fill() }.setAttribute("aria-pressed", "${kind == title}")
        }
        val wanted = KINDS.first { it.first == kind }.second
        val found = all.filter { (if (wanted == null) it.status != "deleted" else it.status == wanted) && search.trim().lowercase() in (it.name as String).lowercase() }
        place.textContent = ""
        if (found.isEmpty()) place.el("p", "note", if (all.isEmpty()) "No shop shares its sales here yet." else "No shop fits.")
        place.el("div", "list") { for (s in found.take(200)) shopRow(s, "${phonesAndSeen(s)}, since ${date(s.since as String)}") }
        if (found.size > 200) place.el("p", "note", "The newest 200 of ${found.size}. Search to find the others.")
    }
    field.oninput = { search = field.value; fill() }
    if (KINDS.none { (title, status) -> title == kind && (status == null || all.any { it.status == status }) }) kind = "All"
    fill()
}

/** Shows a shop again with what the server answered after a change. */
private fun Element.shop(s: dynamic) {
    val page = this
    fun again(new: dynamic) { page.textContent = ""; page.shop(new) }
    val id = s.id as String
    val name = s.name as String
    button("Shops", "link back") { go("Shops") }
    el("div", "row") { el("h1", text = name); el("span", "state ${s.status}", status(s)) }
    el("p", "note", "Since ${date(s.since as String)}, in ${s.currency}." + if (s.founder == true) " Has a founder place." else "")
    if (s.status == "deleted") {
        el("p", text = "This shop is deleted. Its phones keep what they have, but share nothing.")
    } else {
        el("div", "pills wrap") {
            if (s.status == "waiting" || s.status == "ended" || (s.status == "paid" && s.until != null)) button("Record a payment", "pill strong") { pay(s, ::again) }
            button("Let a phone in") { letIn(id, name) }
        }
    }

    el("h2", text = "Phones")
    val phones = list(s.list)
    if (phones.isEmpty()) el("p", "note", "No phone shares this shop now. Let one in to bring it back.")
    el("div", "list") {
        for (p in phones) el("div", "item") {
            el("span", "name") {
                el("b", text = p.name as String)
                el("small", text = listOf("Seen ${ago(p.seen as Int?)}", p.about as String).filter { it.isNotEmpty() }.joinToString(", "))
            }
            button("Cut off", "link", "Cut off ${p.name}") {
                sheet("Cut off ${p.name}?") { close ->
                    el("p", text = "It keeps its sales, but shares nothing any more. It can join again with a code.")
                    submit("Cut off") { val new = ask("cut_off", "phone" to p.id); close(); again(new); toast("${p.name} is cut off") }
                }
            }
        }
    }

    val payments = list(s.payments)
    el("h2", text = "Plan and payments")
    if (payments.isEmpty()) el("p", "note", if (s.plan == null) "This shop has not chosen a plan." else "No payment recorded.")
    paid(payments) { undo(it, ::again) }
    val agreed = list(s.agreed)
    if (agreed.isNotEmpty()) el("details") {
        el("summary", text = "What this shop agreed to")
        for (a in agreed) el("p") { el("b", text = "${a.plan}, by ${(a.who as String?).orEmpty().ifEmpty { "someone" }}, ${date(a.at as String)}"); el("br"); el("span", "note", a.words as String?) }
    }

    if (s.erpnext != null) {
        el("h2", text = "ERPNext")
        el("p", text = listOf(s.erpnext.company as String, (s.erpnext.site as String).substringAfter("//")).filter { it.isNotEmpty() }.joinToString(", "))
        el("p", "note", (s.erpnext.problem as String).ifEmpty { "No problem." })
    }

    val deleted = list(s.deleted)
    if (deleted.isNotEmpty()) {
        el("h2", text = "Deleted, can be put back")
        el("div", "list") {
            for (d in deleted) el("div", "item") {
                el("span", "name") { el("b", text = d.what as String); el("small", text = date(d.at as String)) }
                button("Put back", "link") {
                    sheet("Put this back?") { close ->
                        el("p", text = d.what as String)
                        el("p", "note", if (d.whole == true) "Its phones share again by themselves." else "It comes back on every phone of the shop.")
                        submit("Put back") { val new = ask("put_back", "deletion" to d.id); close(); again(new); toast("Put back") }
                    }
                }
            }
        }
    }
    if (s.status != "deleted") {
        el("h2", text = "Delete")
        el("div", "pills wrap") {
            el("a", "pill", "Delete some of its data") { setAttribute("href", "/app/mii-team/${js("encodeURIComponent")(id)}") }
            button("Delete this shop") {
                sheet("Delete $name?") { close ->
                    el("p", text = "All its phones are cut off. They keep what they have. You can put the shop back later.")
                    val typed = field("Type the shop's name to confirm", hint = name)
                    submit("Delete this shop") { val new = ask("delete_shop", "team" to id, "confirm" to typed.value); close(); again(new); toast("$name is deleted") }
                }
            }
        }
    }
}

private fun pay(s: dynamic, done: (dynamic) -> Unit) = sheet("Record a payment") { close ->
    el("p", "note", "${s.name}, ${s.plan}. The plan starts as soon as you save this.")
    val amount = field("What came in", hint = "K5,600")
    val reference = field("Reference (optional)", hint = "The number in the MTN message")
    val until = field("Paid until (empty: paid once)")
    until.type = "date"
    submit("Save") {
        val new = ask("pay", "team" to s.id, "amount" to amount.value, "reference" to reference.value, "until" to until.value.ifEmpty { null })
        close()
        done(new)
        toast("${s.name} has paid")
    }
    amount.focus()
}

private fun letIn(id: String, name: String) = sheet("Let a phone in") { close ->
    el("p", text = "For a shop that lost all its phones. Whoever has the code gets all items and sales of $name, so be sure who asks.")
    submit("Make a code") {
        val code = ask("manage.join_code", "team" to id).code as String
        close()
        sheet("Code for $name") { closeCode ->
            el("p", "code", "${code.take(4)} ${code.drop(4)}")
            el("p", text = "On the phone: More, then Join with a code. It works once, for 10 minutes.")
            submit("Done") { closeCode() }
        }
    }
}

/** Payments, newest first. Only the last one of a shop that still counts can be undone. */
private fun Element.paid(payments: List<dynamic>, withShop: Boolean = false, undo: ((dynamic) -> Unit)? = null) = el("div", "list") {
    val last = payments.firstOrNull { it.undone != true }
    for (p in payments) el("div", if (p.undone == true) "item undone" else "item") {
        el("span", "name") {
            el("b", text = if (withShop) "${p.shop}: ${p.amount}" else p.amount as String)
            el("small", text = listOf(p.plan as String, date(p.at as String), p.reference as String, (p.until as String?)?.let { "until ${date(it)}" } ?: "", if (p.undone == true) "undone" else "").filter { it.isNotEmpty() }.joinToString(", "))
        }
        if (undo != null && p === last) button("Undo", "link", "Undo the payment of ${p.amount}") { undo(p) }
    }
}

private fun undo(p: dynamic, done: (dynamic) -> Unit) = sheet("Undo this payment?") { close ->
    el("p", text = "${p.amount}, ${date(p.at as String)}. The shop goes back to what it had before. No money is sent.")
    submit("Undo") { val new = ask("undo_payment", "payment" to p.id); close(); done(new); toast("Undone") }
}

private fun Element.subscribers(all: dynamic) {
    el("h1", text = "Subscribers")
    val shops = list(all.shops)
    val payments = list(all.payments)
    el("div", "stats") {
        tile("${shops.count { it.status == "paid" }}", "Paid")
        tile("${shops.count { it.status == "waiting" }}", "Waiting for payment")
        if (all.places_left != null) tile("${all.places_left}", "Founder places left", "Of ${all.places}")
    }
    if (shops.isEmpty() && payments.isEmpty()) el("p", "note", "No shop has chosen a paid plan yet.")
    group("Waiting for payment", shops.filter { it.status == "waiting" }, ::phonesAndSeen)
    group("Paid", shops.filter { it.status == "paid" }) { phonesAndSeen(it) + if (it.founder == true) ", founder place" else "" }
    group("Ended", shops.filter { it.status == "ended" }, ::phonesAndSeen)
    if (payments.isNotEmpty()) {
        el("h2", text = "Payments")
        paid(payments, withShop = true)
        if (payments.size >= 500) el("p", "note", "The newest 500.")
    }
}

private fun Element.settings(s: dynamic) {
    val page = this
    el("h1", text = "Settings")
    el("p", "note", "What shops see when they choose a plan. A shop keeps what it already agreed to.")
    el("form", "stack") {
        onsubmit = { it.preventDefault() }
        val offers = list(s.plans).map { p ->
            lateinit var price: HTMLInputElement
            lateinit var support: HTMLInputElement
            el("section", "offer") {
                setAttribute("aria-label", p.title as String)
                el("h2", text = p.title as String)
                el("p", "note", p.words as String)
                price = field("Price", p.price as String, hint = if (p.free == true) "Free" else "Empty: not offered")
                support = field("Support", p.support as String)
            }
            Triple(p.title as String, price, support)
        }
        el("h2", text = "Payment")
        lateinit var how: HTMLTextAreaElement
        el("label", "field") {
            el("span", text = "How to pay")
            how = el("textarea") as HTMLTextAreaElement
            how.rows = 5
            how.value = s.how_to_pay as String
        }
        val contact = field("Contact for shops", s.contact as String)
        val places = field("Founder places (0: no limit)", "${s.places}", "numeric")
        el("p", "note", "${s.taken} taken. The paid plans are no longer offered once all are.")
        el("h2", text = "Asking")
        lateinit var ask: HTMLInputElement
        el("label", "check") {
            ask = el("input") as HTMLInputElement
            ask.type = "checkbox"
            ask.checked = s.ask as Boolean
            el("span", text = "Ask shops to choose a plan")
        }
        el("p", "note", "Off: nobody is asked, nobody can pay, and nothing is analysed.")
        suspend fun save() {
            val new = ask(
                "save_settings", "modified" to s.modified, "how_to_pay" to how.value, "contact" to contact.value, "places" to places.value.trim().ifEmpty { "0" },
                "offers" to offers.map { (title, price, support) -> kotlin.js.json("title" to title, "price" to price.value, "support" to support.value) }.toTypedArray(),
                "ask" to if (ask.checked) 1 else 0,
            )
            page.textContent = ""
            page.settings(new)
            toast("Saved")
        }
        submit("Save") {
            require(Regex("\\d{0,6}").matches(places.value.trim())) { "Founder places must be a whole number" }
            if (ask.checked && s.ask != true) sheet("Start asking shops?") { close ->
                el("p", text = "Every shop that shares its sales here is asked to choose a plan the next time it opens Mii.")
                if (how.value.isBlank()) el("p", text = "\"How to pay\" is still empty, so a shop that chooses a paid plan can't pay yet.")
                submit("Start asking") { save(); close() }
            } else save()
        }
    }
}
