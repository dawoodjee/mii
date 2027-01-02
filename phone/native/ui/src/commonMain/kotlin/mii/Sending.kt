@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

@Composable
private fun App.messageField(state: BillState): () -> String {
    val text = rememberTextFieldState(written[state] ?: usualMessage(state))
    Field("Message", text, last = true, most = 300)
    return { text.value.trim().ifEmpty { usualMessage(state) }.also { written[state] = it } }
}

/** True when the server sends the e-mails of this shop, so that nobody has to tap Send. */
private val App.mailsItself get() = rules.email && team != null

private fun App.named(sale: Sale) = till.shop.customers[sale.customerId]?.takeIf { it.id != WALK_IN }

private fun App.parcel(sale: Sale, text: String, link: String?): Parcel {
    val bill = till.billOf(sale)
    val customer = named(sale)
    return Parcel(
        "${bill.title.lowercase()}-${bill.number}.pdf", bill.asPdf(customer?.name ?: ""), bill.message(customer, text, link),
        listOf("${bill.title} ${bill.number}", bill.shop).filter { it.isNotEmpty() }.joinToString(", "), customer?.email ?: "",
    )
}

/** The chat with [number] in WhatsApp, with [text] ready to be sent. */
private fun App.openChat(number: String, text: String): Boolean =
    phone.open("https://wa.me/$number?text=${forUrl(text)}").also { if (!it) say("WhatsApp can't be opened on this phone") }

private fun App.printBill(bill: Bill, customer: String) {
    till.note("print")
    if (!phone.print("${bill.title} ${bill.number}") { bill.asPdf(customer, it) }) say("This phone can't print")
}

/** Sends, prints or shows the bill of one sale, whether it is open, owed or paid. */
internal fun App.shareBill(shown: Sale): Unit = show(if (shown.parts.isEmpty()) "Share bill" else "Send receipt") { close ->
    val customer = shop.customers[shown.customerId]?.takeIf { it.id != WALK_IN }
    /** The sale as it is at the moment of the tap. */
    fun sale() = requireNotNull(till.shop.sales[shown.id]) { "This bill is no longer here" }
    Note(listOf(customer?.name ?: "Walk-in", formatMoney(shown.owing), "No. ${shown.number}").joinToString(" · "))
    val text = messageField(till.billOf(shown).state)
    var live by remember { mutableStateOf(withBillLink) }
    Check("Add a live link", "Opens without Mii and follows this bill, also after you add to it. Anyone who has the link can see it.", live) { live = it }
    suspend fun link() = SERVER + checkNotNull(till.liveLink(sale())) { "This phone can't make a link" }.path
    /** Without internet the bill can still go out, only without its link. */
    suspend fun linkIfWanted(): String? {
        wantBillLink(live)
        if (!live) return null
        till.note("link")
        return try { link() } catch (e: Refused) { say("Without the link: ${e.message}"); null }
    }
    val number = customer?.let { whatsappNumber(it.phone) }
    Column {
        Choice("WhatsApp", "The PDF with your message. You choose the chat.", "›") {
            go { till.note("whatsapp"); val made = linkIfWanted(); phone.send(parcel(sale(), text(), made), Chat.WHATSAPP) }
        }
        if (number != null) Choice("Message to ${customer.name}", "Straight to +$number, with the link and without the PDF", "›") {
            go { till.note("whatsapp"); val made = linkIfWanted(); openChat(number, till.billOf(sale()).message(customer, text(), made)) }
        }
        val byServer = mailsItself && !customer?.email.isNullOrEmpty()
        Choice("E-mail", if (byServer) "The PDF, to ${customer.email}" else "The PDF, with your own mail app", "›") {
            go {
                till.note("email")
                if (!byServer) {
                    val made = linkIfWanted()
                    return@go phone.send(parcel(sale(), text(), made), Chat.EMAIL)
                }
                val letter = Letter("bill-${till.stamp().id}", customer.id, listOf(shown.id), text(), till.billOf(sale()).asPdf(customer.name))
                sendLetters(listOf(customer.name to letter))
            }
        }
        Choice("PDF", "To keep or send another way", "›") { go { till.note("pdf"); parcel(sale(), text(), null).let { phone.share(it.name, "application/pdf", it.pdf) } } }
        Choice("Print", "On a printer that this phone knows", "›") { go { printBill(till.billOf(sale()), customer?.name ?: "") } }
        Choice("Printable view", "The live bill, as your customer sees it", "›") { go { till.note("link"); if (!phone.open(link())) say("This phone has no browser") } }
    }
    if (customer != null) Link(if (customer.phone.isEmpty() && customer.email.isEmpty()) "Add a number or e-mail address" else "Change number or e-mail address", Modifier.fillMaxWidth()) {
        editContact(customer) { shareBill(sale()) }
    }
    val there = till.linkOf(shown)
    if (there != null) Link("Stop the live link", Modifier.fillMaxWidth()) { go { till.stopLink(there); close(); say("The link no longer opens") } }
}

/** Sends a customer all that they bought on credit and paid. Without [how] it is a file to keep. */
internal fun App.sendStatement(a: Account, on: String, how: Chat?) = go {
    val name = team?.shop ?: ""
    till.note(when (how) { null -> "pdf"; Chat.WHATSAPP -> "whatsapp"; Chat.EMAIL -> "email" })
    val file = "statement-${a.customer.name.filter { it.isLetterOrDigit() }.ifEmpty { "customer" }}.pdf"
    val pdf = a.asPdf(name, on, phone::dateTime)
    if (how == null) phone.share(file, "application/pdf", pdf)
    else phone.send(Parcel(file, pdf, a.message(name), listOf("Statement", name).filter { it.isNotEmpty() }.joinToString(", "), a.customer.email), how)
}

private const val REMINDER = "A friendly reminder: this is still to be paid. Thank you."

internal fun App.editContact(customer: Customer, then: () -> Unit): Unit = show(customer.name) { close ->
    val number = rememberTextFieldState(customer.phone)
    val email = rememberTextFieldState(customer.email)
    Field("WhatsApp number (optional)", number, hint = "+260 977 123456", keyboard = KeyboardType.Phone, focus = true)
    Field("E-mail (optional)", email, hint = "name@example.com", keyboard = KeyboardType.Email, last = true)
    if (team != null) Note("Your other phones and the server get these too.")
    Submit("Save", this@editContact) { save(till.shop.saveContact(customer.id, number.value, email.value)); close(); then() }
}

/** Has the server send these, and says for each customer what became of theirs. Trying again never sends one twice. */
private fun App.sendLetters(letters: List<Pair<String, Letter>>) {
    // Not a part of the panel: closing it must not stop half of them.
    val answer = mutableStateOf<List<Posted>?>(null)
    go { answer.value = till.email(letters.map { it.second }) }
    show(if (letters.size == 1) "E-mail" else "${letters.size} e-mails") { close ->
        val done = answer.value
        val failed = done.orEmpty().filter { !it.sent }
        Note(
            when { done == null -> "Sending."; failed.isEmpty() -> "On the way."; failed.size == done.size -> "Nothing was sent."; else -> "${done.size - failed.size} on the way, ${failed.size} not sent." },
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
        if (done == null) return@show
        val names = letters.associate { (name, letter) -> letter.key to name }
        Column {
            for (one in failed + done.filter { it.sent }) Column(Modifier.padding(top = 8.dp)) {
                Say(names[one.key] ?: "", bold = true)
                Note(if (one.sent) "On the way" else one.problem, Modifier.padding(bottom = 8.dp))
                Line()
            }
        }
        val again = failed.filter { it.wait }.map { it.key }.toSet()
        if (again.isNotEmpty()) Pill("Try again", Modifier.fillMaxWidth()) { sendLetters(letters.filter { it.second.key in again }) }
        Pill("Done", Modifier.fillMaxWidth(), strong = true) { close() }
    }
}

/** What happens by itself after a payment. Phones print and open WhatsApp only with their own question, so a person always sees it. */
internal fun App.sendReceipt(sale: Sale) {
    val r = till.receipts
    val customer = named(sale)
    val hasMail = !customer?.email.isNullOrEmpty()
    if (r.emails && mailsItself && hasMail) go { till.note("email"); till.mailReceipt(sale) }
    val chat = r.whatsapps && customer?.let { whatsappNumber(it.phone) } != null
    val mail = r.emails && !mailsItself && hasMail
    if (chat || mail) show("Receipt for ${customer?.name}") { close ->
        Note("${formatMoney(sale.total)} · ${shop.methodLabel(sale)}")
        val text = messageField(BillState.PAID)
        fun send(app: Chat, what: String) = go { till.note(what); val p = parcel(sale, text(), null); close(); phone.send(p, app) }
        if (chat) Pill("Send on WhatsApp", Modifier.fillMaxWidth(), strong = true) { send(Chat.WHATSAPP, "whatsapp") }
        if (mail) Pill("Send by e-mail", Modifier.fillMaxWidth(), strong = !chat) { send(Chat.EMAIL, "email") }
        Link("Not now", Modifier.fillMaxWidth()) { close() }
    }
    if (r.prints) printBill(till.billOf(sale), customer?.name ?: "")
}

/** Every customer who owes, to open and edit their bills, or to send all of them one after the other. */
internal fun App.unpaidBills(ticked: Set<String>? = null): Unit = show("Unpaid bills") { _ ->
    val all = shop.statements()
    if (all.isEmpty()) return@show Note("Nobody owes anything.")
    var off by remember { mutableStateOf(if (ticked == null) emptySet() else all.map { it.customer.id }.toSet() - ticked) }
    val late = phone.now().let { now -> all.filter { shop.overdue(it, now) > 0 } }.map { it.customer.id }.toSet()
    if (late.isNotEmpty() && late.size < all.size) Pill("Only who is overdue") { written[BillState.UNPAID] = REMINDER; unpaidBills(late) }
    fun chosen() = all.filter { it.customer.id !in off }
    for (s in all) Column(Modifier.fillMaxWidth().border(1.dp, Moss.line, RoundedCornerShape(14.dp)).padding(14.dp, 8.dp), Arrangement.spacedBy(4.dp)) {
        val c = s.customer
        val reach = listOfNotNull(whatsappNumber(c.phone)?.let { "+$it" }, c.email.ifEmpty { null }).joinToString(" · ").ifEmpty { "No number or e-mail address" }
        Check("${c.name} · ${formatMoney(s.total)}", if (c.id in late) "Overdue · $reach" else reach, c.id !in off) { off = if (it) off - c.id else off + c.id }
        Pills {
            for (sale in s.sales) Pill(
                "${shortDate(phone.dateTime(sale.closedAt!!).first, phone.dateTime(today).first)} · ${formatMoney(sale.due)}", label = "Open the bill of ${formatMoney(sale.due)} of ${c.name}",
            ) { saleDetails(sale) }
            Link("Contact", label = "Contact of ${c.name}") { val now = chosen().map { it.customer.id }.toSet(); editContact(c) { unpaidBills(now) } }
            Link("Account", label = "Account of ${c.name}") { customer(c.id) }
        }
    }
    val text = messageField(BillState.UNPAID)
    Note("Each customer gets a PDF with only their own bills.")
    Pill(if (mailsItself) "E-mail all" else "E-mail, one by one", Modifier.fillMaxWidth()) {
        val to = chosen().filter { it.customer.email.isNotEmpty() }
        if (to.isEmpty()) return@Pill say("None of them has an e-mail address")
        till.note("email")
        if (!mailsItself) return@Pill oneByOne(to, text(), Chat.EMAIL)
        val key = till.stamp().id
        sendLetters(to.map { it.customer.name to Letter("$key-${it.customer.id}", it.customer.id, it.sales.map { s -> s.id }, text(), it.asPdf(shop, team!!.shop, phone::dateTime)) })
    }
    Pill("WhatsApp, one by one", Modifier.fillMaxWidth(), strong = true) {
        val to = chosen()
        if (to.isEmpty()) return@Pill say("Tick who should get their bills")
        till.note("whatsapp")
        oneByOne(to, text(), Chat.WHATSAPP)
    }
}

/** WhatsApp takes one chat at a time, so this goes through the customers, and never has two of them on one screen. */
private fun App.oneByOne(list: List<Statement>, text: String, app: Chat, at: Int = 0, opened: List<String> = emptyList()) {
    val title = if (app == Chat.WHATSAPP) "WhatsApp" else "E-mail"
    fun next(names: List<String>) = oneByOne(list, text, app, at + 1, names)
    val s = list.getOrNull(at) ?: return show("Done") { close ->
        Say(if (opened.isEmpty()) "Nobody was sent anything." else "$title was opened for ${opened.joinToString(", ")}.")
        if (opened.isNotEmpty()) Note("Mii can't see whether you tapped Send there.")
        Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
    }
    val name = team?.shop ?: ""
    val said = s.message(name, text)
    show(s.customer.name) { _ ->
        var gone by remember { mutableStateOf(false) }
        Note("${at + 1} of ${list.size} · ${countOf(s.sales.size, "bill")} · ${formatMoney(s.total)}")
        Say(said, Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Moss.side).padding(14.dp))
        Pill("Open $title", Modifier.fillMaxWidth(), strong = !gone, label = "Open $title for ${s.customer.name}") {
            go {
                val file = "bills-${s.customer.name.filter { it.isLetterOrDigit() }.ifEmpty { "customer" }}.pdf"
                phone.send(Parcel(file, s.asPdf(till.shop, name, phone::dateTime), said, listOf("Bills to pay", name).filter { it.isNotEmpty() }.joinToString(", "), s.customer.email), app)
                gone = true
            }
        }
        val number = whatsappNumber(s.customer.phone)
        if (app == Chat.WHATSAPP && number != null) Pill("Only the message, to +$number", Modifier.fillMaxWidth()) { if (openChat(number, said)) gone = true }
        if (gone) {
            Note("$title was opened.", Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Pill("Next customer", Modifier.fillMaxWidth(), strong = true) { next(opened + s.customer.name) }
        }
        Link("Skip", Modifier.fillMaxWidth(), label = "Skip ${s.customer.name}") { next(opened) }
    }
}

// What happens by itself once a sale is paid, on this phone.

@Composable
internal fun ReceiptSettings(app: App) = Section("Receipts") {
    val r = app.receipts
    val on = listOfNotNull("Print".takeIf { r.prints }, "WhatsApp".takeIf { r.whatsapps }, "E-mail".takeIf { r.emails })
    Choice(if (r.retail) "Retail" else "Restaurant", if (on.isEmpty()) "Nothing happens by itself when a sale is paid" else "When a sale is paid: ${on.joinToString(", ")}", "›") {
        if (app.isAdmin) app.editReceipts() else app.say("Only an admin can change this")
    }
}

private fun App.editReceipts(): Unit = show("Receipts") { close ->
    var now by remember { mutableStateOf(receipts) }
    Pills { for ((label, retail) in listOf("Restaurant" to false, "Retail" to true)) Pill(label, on = now.retail == retail) { now = now.forRetail(retail) } }
    Note("When a sale is paid on this phone:")
    Check("Print", "Opens the print window. Phones don't print without it.", now.prints) { now = now.copy(print = it) }
    Check("WhatsApp", "For customers with a number. You tap Send there.", now.whatsapps) { now = now.copy(whatsapp = it) }
    Check("E-mail", if (mailsItself) "For customers with an address. Goes by itself, 10 seconds after the payment." else "For customers with an address. Opens your mail app.", now.emails) { now = now.copy(email = it) }
    Submit("Save", this@editReceipts) { till.setReceipts(now); close() }
}
