package mii

import kotlin.js.Date
import kotlinx.browser.window
import org.w3c.dom.*

/** What the person wrote last, until the app is closed, so that it need not be typed for each bill. */
private val written = mutableMapOf<BillState, String>()

private fun Element.messageField(state: BillState): () -> String {
    val input = field("Message", written[state] ?: usualMessage(state))
    input.maxLength = 300
    return { input.value.trim().ifEmpty { usualMessage(state) }.also { written[state] = it } }
}

private const val REMINDER = "A friendly reminder: this is still to be paid. Thank you."

/** Starts something that may take a while, without holding up the taps that come after it. */
private fun go(block: suspend () -> Unit) = launch({ e -> note("error"); toast(e.message ?: "That did not work") }, block)

/** Browsers only open another page or app right after a tap. When that time has passed, this asks for one more. */
private fun tapAgain(title: String, what: String, action: suspend () -> Unit) = sheet(title) { close ->
    button(what, "pill strong wide") { go { action() }; close() }
}

private fun openTab(url: String, title: String, what: String) {
    if (window.open(url, "_blank") == null) tapAgain(title, what) { window.open(url, "_blank") }
}

/** WhatsApp in a browser or as an app, in the chat with [number], with [text] ready to be sent. */
private fun openChat(number: String?, text: String) =
    openTab("https://wa.me/${number ?: ""}?text=${js("encodeURIComponent")(text)}", "Message is ready", "Open WhatsApp")

/** A PDF with a message, for the app and the person that the phone's share sheet offers. */
private class Parcel(val name: String, val pdf: ByteArray, val text: String, val customer: Customer?, val subject: String) {
    val number get() = customer?.let { whatsappNumber(it.phone) }

    /** Calls [other] where the phone or computer can't share a file with a message. */
    private suspend fun share(other: suspend () -> Unit) {
        when (shareFile(name, "application/pdf", pdf, text, subject)) {
            Shared.TAP_AGAIN -> tapAgain("The bill is ready", "Send") { share(other) }
            Shared.NOT_HERE -> other()
            else -> {}
        }
    }

    suspend fun whatsapp() = share {
        saveFile(name, "application/pdf", pdf)
        openChat(number, text)
        toast("The PDF is in your downloads. Add it to the chat.")
    }

    suspend fun email() = share {
        saveFile(name, "application/pdf", pdf)
        window.location.href = "mailto:${customer?.email ?: ""}?subject=${js("encodeURIComponent")(subject)}&body=${js("encodeURIComponent")(text)}"
        toast("The PDF is in your downloads. Add it to the e-mail.")
    }
}

private fun parcel(sale: Sale, text: String, link: String?): Parcel {
    val bill = till.billOf(sale)
    val customer = shop.customers[sale.customerId]?.takeIf { it.id != WALK_IN }
    return Parcel(
        "${bill.title.lowercase()}-${bill.number}.pdf", bill.asPdf(customer?.name ?: ""), bill.message(customer, text, link), customer,
        listOf("${bill.title} ${bill.number}", bill.shop).filter { it.isNotEmpty() }.joinToString(", "),
    )
}

/** Sends, prints or shows the bill of one sale, whether it is open, owed or paid. */
internal fun shareBill(shown: Sale): Unit = sheet(if (shown.parts.isEmpty()) "Share bill" else "Send receipt") { close ->
    val customer = shop.customers[shown.customerId]?.takeIf { it.id != WALK_IN }
    val state = till.billOf(shown).state
    /** The sale as it is at the moment of the tap. */
    fun sale() = shop.sales[shown.id] ?: throw IllegalArgumentException("This bill is no longer here")
    el("p", "note", listOf(customer?.name ?: "Walk-in", formatMoney(if (shown.isUnpaid) shown.due else shown.total), "No. ${shown.number}").joinToString(" · "))
    val text = messageField(state)
    val live = check("Add a live link", "Opens without Mii and follows this bill, also after you add to it. Anyone who has the link can see it.", window.localStorage["mii-bill-link"] != "0")
    suspend fun link(): String = window.location.origin + checkNotNull(till.liveLink(sale())) { "This phone can't make a link" }.path
    /** Without internet the bill can still go out, only without its link. */
    suspend fun linkIfWanted(): String? {
        window.localStorage["mii-bill-link"] = if (live.checked) "1" else "0"
        if (!live.checked) return null
        note("link")
        return try { link() } catch (e: Refused) { toast("Without the link: ${e.message}"); null }
    }
    fun Element.way(title: String, about: String, action: suspend () -> Unit) = button("", "item") { go(action) }.apply {
        el("span", "name") { el("b", text = title); el("small", text = about) }
        el("span", "go", "›")
    }
    val number = customer?.let { whatsappNumber(it.phone) }
    el("div", "list") {
        way("WhatsApp", "The PDF with your message. You choose the chat.") {
            note("whatsapp")
            val made = linkIfWanted()
            parcel(sale(), text(), made).whatsapp()
        }
        if (number != null) way("Message to ${customer.name}", "Straight to +$number, with the link and without the PDF") {
            note("whatsapp")
            val made = linkIfWanted()
            openChat(number, parcel(sale(), text(), made).text)
        }
        val byServer = rules.email && team != null && !customer?.email.isNullOrEmpty()
        way("E-mail", if (byServer) "The PDF, to ${customer.email}" else "The PDF, with your own mail app") {
            note("email")
            if (!byServer) {
                val made = linkIfWanted()
                return@way parcel(sale(), text(), made).email()
            }
            val letter = Letter("bill-${stamp().id}", customer.id, listOf(shown.id), text(), till.billOf(sale()).asPdf(customer.name))
            close()
            sendLetters(listOf(customer.name to letter))
        }
        way("PDF", "To keep or send another way") { note("pdf"); parcel(sale(), text(), null).let { p -> saveFile(p.name, "application/pdf", p.pdf) { toast("PDF saved in your downloads") } } }
        way("Print", "On a printer that this phone knows") { note("print"); printBill(till.billOf(sale()), customer?.name ?: "") }
        way("Printable view", "The live bill, as your customer sees it") { note("link"); openTab(link(), "The bill is ready", "Open the bill") }
    }
    if (customer != null) button(if (customer.phone.isEmpty() && customer.email.isEmpty()) "Add a number or e-mail address" else "Change number or e-mail address", "link") {
        editContact(customer) { shareBill(sale()) }
    }
    val there = till.linkOf(shown)
    if (there != null) button("Stop the live link", "link") { go { till.stopLink(there); close(); toast("The link no longer opens") } }
}

/** Sends a customer all that they bought on credit and paid. */
internal fun Element.sendStatement(a: Account, on: String) {
    val name = team?.shop ?: ""
    fun made() = Parcel("statement-${a.customer.name.filter { it.isLetterOrDigit() }.ifEmpty { "customer" }}.pdf", a.asPdf(name, on, ::localDateTime), a.message(name), a.customer, listOf("Statement", name).filter { it.isNotEmpty() }.joinToString(", "))
    el("div", "pills wrap") {
        button("WhatsApp") { go { note("whatsapp"); made().whatsapp() } }
        button("E-mail") { go { note("email"); made().email() } }
        button("PDF") { go { note("pdf"); made().let { p -> saveFile(p.name, "application/pdf", p.pdf) { toast("PDF saved in your downloads") } } } }
    }
}

internal fun editContact(customer: Customer, then: () -> Unit) = sheet(customer.name) { close ->
    val phone = field("WhatsApp number (optional)", customer.phone, "tel", "+260 977 123456")
    val email = field("E-mail (optional)", customer.email, "email", "name@example.com")
    if (team != null) el("p", "note", "Your other phones and the server get these too.")
    submit("Save") { save(shop.saveContact(customer.id, phone.value, email.value)); close(); then() }
    phone.focus()
}

/** Has the server send these, and says for each customer what became of theirs. Trying again never sends one twice. */
private fun sendLetters(letters: List<Pair<String, Letter>>): Unit = sheet(if (letters.size == 1) "E-mail" else "${letters.size} e-mails") { close ->
    val said = el("p", "note", "Sending.") { setAttribute("role", "status") }
    val list = el("div", "list")
    val foot = el("div", "stack")
    go {
        val names = letters.associate { (name, letter) -> letter.key to name }
        val done = till.email(letters.map { it.second })
        val failed = done.filter { !it.sent }
        said.textContent = if (failed.isEmpty()) "On the way." else if (failed.size == done.size) "Nothing was sent." else "${done.size - failed.size} on the way, ${failed.size} not sent."
        for (one in failed + done.filter { it.sent }) list.el("div", "item") {
            el("span", "name") { el("b", text = names[one.key]); el("small", text = if (one.sent) "On the way" else one.problem) }
        }
        val again = failed.filter { it.wait }.map { it.key }.toSet()
        if (again.isNotEmpty()) foot.button("Try again", "pill wide") { sendLetters(letters.filter { it.second.key in again }) }
        foot.button("Done", "pill strong wide") { close() }
    }
}

/** What happens by itself after a payment. A browser prints and opens WhatsApp only with its own question, so a person always sees it. */
internal fun sendReceipt(sale: Sale) {
    val r = till.receipts
    val customer = shop.customers[sale.customerId]?.takeIf { it.id != WALK_IN }
    val byServer = rules.email && team != null
    if (r.emails && byServer && !customer?.email.isNullOrEmpty()) go { note("email"); till.mailReceipt(sale) }
    val chat = r.whatsapps && customer?.let { whatsappNumber(it.phone) } != null
    val mail = r.emails && !byServer && !customer?.email.isNullOrEmpty()
    if (chat || mail) sheet("Receipt for ${customer.name}") { close ->
        el("p", "note", "${formatMoney(sale.total)} · ${shop.methodLabel(sale)}")
        val text = messageField(BillState.PAID)
        if (chat) button("Send on WhatsApp", "pill strong wide") { go { note("whatsapp"); val p = parcel(sale, text(), null); close(); p.whatsapp() } }
        if (mail) button("Send by e-mail", if (chat) "pill wide" else "pill strong wide") { go { note("email"); val p = parcel(sale, text(), null); close(); p.email() } }
        button("Not now", "link wide") { close() }
    }
    // Last, because a computer waits here until the print window is closed.
    if (r.prints) { note("print"); window.setTimeout({ printBill(till.billOf(sale), customer?.name ?: "") }, 100) }
}

/** On the report: who owes, with everything that can be done about it. */
internal fun Element.billsToSend() {
    val owed = shop.statements()
    val late = Date.now().toLong().let { now -> owed.sumOf { shop.overdue(it, now) } }
    if (owed.isNotEmpty()) el("div", "row remind") {
        el("span", text = "${countOf(owed.size, "customer")} ${if (owed.size == 1) "owes" else "owe"} ${formatMoney(owed.sumOf { it.total })}" + if (late > 0) ", ${formatMoney(late)} overdue." else ".")
        button("Unpaid bills", "pill") { unpaidBills() }
    }
}

/** Every customer who owes, to open and edit their bills, or to send all of them one after the other. */
private fun unpaidBills(ticked: Set<String>? = null): Unit = sheet("Unpaid bills") { close ->
    val all = shop.statements()
    if (all.isEmpty()) { el("p", "note", "Nobody owes anything."); return@sheet }
    val today = localDateTime(startOfToday()).first
    val now = Date.now().toLong()
    val late = all.filter { shop.overdue(it, now) > 0 }.map { it.customer.id }.toSet()
    if (late.isNotEmpty() && late.size < all.size) button("Only who is overdue", "pill") { written[BillState.UNPAID] = REMINDER; unpaidBills(late) }
    val boxes = mutableMapOf<String, HTMLInputElement>()
    fun chosen() = all.filter { boxes.getValue(it.customer.id).checked }
    el("div", "debts") {
        for (s in all) el("section") {
            val c = s.customer
            val reach = listOfNotNull(whatsappNumber(c.phone)?.let { "+$it" }, c.email.ifEmpty { null }).joinToString(" · ").ifEmpty { "No number or e-mail address" }
            boxes[c.id] = check("${c.name} · ${formatMoney(s.total)}", if (c.id in late) "Overdue · $reach" else reach, ticked == null || c.id in ticked)
            el("div", "pills wrap") {
                for (sale in s.sales) button("${shortDate(localDateTime(sale.closedAt!!).first, today)} · ${formatMoney(sale.due)}", label = "Open the bill of ${formatMoney(sale.due)} of ${c.name}") { saleDetails(sale) }
                button("Contact", "link", "Contact of ${c.name}") { val kept = chosen().map { it.customer.id }.toSet(); editContact(c) { unpaidBills(kept) } }
                button("Account", "link", "Account of ${c.name}") { customer(c.id) }
            }
        }
    }
    val text = messageField(BillState.UNPAID)
    el("p", "note", "Each customer gets a PDF with only their own bills.")
    fun some(list: List<Statement>, why: String): List<Statement>? = list.ifEmpty { toast(why); null }
    button(if (rules.email && team != null) "E-mail all" else "E-mail, one by one", "pill wide") {
        val to = some(chosen().filter { it.customer.email.isNotEmpty() }, "None of them has an e-mail address") ?: return@button
        note("email")
        val said = text()
        if (!rules.email || team == null) return@button oneByOne(to, said, "E-mail") { it.email() }
        val key = stamp().id
        sendLetters(to.map { it.customer.name to Letter("$key-${it.customer.id}", it.customer.id, it.sales.map { s -> s.id }, said, it.asPdf(shop, team!!.shop, ::localDateTime)) })
    }
    submit("WhatsApp, one by one") { some(chosen(), "Tick who should get their bills")?.let { note("whatsapp"); oneByOne(it, text(), "WhatsApp") { p -> p.whatsapp() } } }
}

/** WhatsApp takes one chat at a time, so this goes through the customers, and never has two of them on one screen. */
private fun oneByOne(list: List<Statement>, text: String, app: String, at: Int = 0, opened: List<String> = emptyList(), send: suspend (Parcel) -> Unit) {
    fun next(names: List<String>) = oneByOne(list, text, app, at + 1, names, send)
    val s = list.getOrNull(at) ?: return sheet("Done") { close ->
        el("p", text = if (opened.isEmpty()) "Nobody was sent anything." else "$app was opened for ${opened.joinToString(", ")}.")
        if (opened.isNotEmpty()) el("p", "note", "Mii can't see whether you tapped Send there.")
        submit("OK") { close() }
    }
    sheet(s.customer.name) { _ ->
        val name = team?.shop ?: ""
        val p = Parcel("bills-${s.customer.name.filter { it.isLetterOrDigit() }.ifEmpty { "customer" }}.pdf", s.asPdf(shop, name, ::localDateTime), s.message(name, text), s.customer, listOf("Bills to pay", name).filter { it.isNotEmpty() }.joinToString(", "))
        el("p", "note", "${at + 1} of ${list.size} · ${countOf(s.sales.size, "bill")} · ${formatMoney(s.total)}")
        el("p", "lines quote", p.text)
        val went = el("p", "note") { setAttribute("role", "status"); hidden = true }
        val after = el("button", "pill strong wide", "Next customer") { setAttribute("type", "button"); hidden = true; onclick = { next(opened + s.customer.name) } }
        fun gone() { went.hidden = false; went.textContent = "$app was opened."; after.hidden = false }
        button("Open $app", "pill wide", "Open $app for ${s.customer.name}") { go { send(p); gone() } }
        val number = p.number
        if (app == "WhatsApp" && number != null) button("Only the message, to +$number", "pill wide") { openChat(number, p.text); gone() }
        button("Skip", "link wide", "Skip ${s.customer.name}") { next(opened) }
    }
}

/** What happens by itself once a sale is paid, on this phone. */
internal fun Element.receiptSettings() {
    val r = till.receipts
    val on = listOfNotNull("Print".takeIf { r.prints }, "WhatsApp".takeIf { r.whatsapps }, "E-mail".takeIf { r.emails })
    el("h2", text = "Receipts")
    el("div", "list") {
        button("", "item") { if (till.isAdmin) editReceipts() else toast("Only an admin can change this") }.apply {
            el("span", "name") { el("b", text = if (r.retail) "Retail" else "Restaurant"); el("small", text = if (on.isEmpty()) "Nothing happens by itself when a sale is paid" else "When a sale is paid: ${on.joinToString(", ")}") }
            el("span", "go", "›")
        }
    }
}

private fun editReceipts() = sheet("Receipts") { close ->
    var now = till.receipts
    val kinds = el("div", "pills wrap") { setAttribute("role", "group"); setAttribute("aria-label", "Kind of shop") }
    el("p", "note", "When a sale is paid on this phone:")
    val print = check("Print", "Opens the print window. Browsers don't print without it.", now.prints)
    val chat = check("WhatsApp", "For customers with a number. You tap Send there.", now.whatsapps)
    val mail = check("E-mail", if (rules.email && team != null) "For customers with an address. Goes by itself, 10 seconds after the payment." else "For customers with an address. Opens your mail app.", now.emails)
    fun show() {
        kinds.textContent = ""
        for ((label, retail) in listOf("Restaurant" to false, "Retail" to true)) kinds.button(label, if (now.retail == retail) "pill on" else "pill") {
            now = now.forRetail(retail)
            print.checked = now.prints; chat.checked = now.whatsapps; mail.checked = now.emails
            show()
        }.setAttribute("aria-pressed", "${now.retail == retail}")
    }
    show()
    print.onchange = { now = now.copy(print = print.checked); null }
    chat.onchange = { now = now.copy(whatsapp = chat.checked); null }
    mail.onchange = { now = now.copy(email = mail.checked); null }
    submit("Save") { till.setReceipts(now); close(); render() }
}
