package mii

enum class BillState { OPEN, UNPAID, PAID }

data class BillLine(val name: String, val qty: Int, val rate: Money) {
    val amount: Money get() = rate * qty
}

/** A tax on a bill. One that is [included] is in the total already. */
data class BillTax(val label: String, val amount: Money, val included: Boolean)

/**
 * What a customer gets to see of one sale: on paper, as a PDF and behind a link. It names no customer, because a link works
 * for whoever has it. The PDF adds the name when it is made for that person.
 */
data class Bill(
    /** The shop's name, or empty when it has none yet. */
    val shop: String,
    /** Short enough to read out, and the same on everything that is made of this sale. */
    val number: String,
    val state: BillState,
    /** When it was paid, closed or opened, as "2026-12-25 10:00". */
    val at: String,
    val lines: List<BillLine>,
    val taxes: List<BillTax>,
    val total: Money,
    val paidBy: List<Pair<String, Money>>,
    val currency: String,
    /** What was paid of a bill that is still owed. */
    val paid: Money = 0,
) {
    val due: Money get() = if (state == BillState.PAID) 0 else total - paid
    val title: String get() = if (state == BillState.PAID) "Receipt" else "Bill"
    val status: String get() = when {
        state == BillState.OPEN -> "Still open. More can be added."
        state == BillState.UNPAID -> if (paid > 0) "Partly paid" else "Not paid yet"
        paidBy.size > 1 -> "Paid"
        else -> "Paid by ${paidBy.firstOrNull()?.first ?: "a method that was not recorded"}"
    }
}

val Sale.number: String get() = id.filter { it.isLetterOrDigit() }.takeLast(6).uppercase()

fun Shop.bill(sale: Sale, shopName: String, dateTime: (Long) -> Pair<String, String>): Bill {
    val (date, time) = dateTime(sale.paidAt ?: sale.closedAt ?: sale.openedAt)
    return Bill(
        shopName, sale.number, if (sale.isOpen) BillState.OPEN else if (sale.isUnpaid) BillState.UNPAID else BillState.PAID, "$date ${time.take(5)}",
        sale.lines.map { BillLine(it.name, it.qty, it.rate) }, sale.taxes.map { (tax, sum) -> BillTax(tax.label, sum, tax.included) }, sale.total,
        sale.parts.map { receiptLabel(it.methodId) to it.amount }, currency, if (sale.isUnpaid) sale.received else 0,
    )
}

// What a link holds. As with reports, older links must keep opening, so nothing here may change its meaning.

fun Bill.toDoc(): Doc = mapOf(
    "kind" to "bill", "shop" to shop, "number" to number, "state" to state.name, "at" to at, "total" to total, "currency" to currency, "paid" to paid,
    "lines" to lines.map { mapOf("name" to it.name, "qty" to it.qty, "rate" to it.rate) },
    "taxes" to taxes.map { mapOf("name" to it.label, "sum" to it.amount, "included" to it.included) },
    "paidBy" to paidBy.map { (name, sum) -> mapOf("name" to name, "sum" to sum) },
)

@Suppress("UNCHECKED_CAST")
fun billFrom(doc: Doc): Bill {
    fun Doc.text(field: String) = this[field] as? String ?: ""
    fun Doc.whole(field: String) = (this[field] as? Number)?.toLong() ?: 0
    fun list(field: String) = (doc[field] as? List<Doc>).orEmpty()
    require(doc["kind"] == "bill") { "This is not a bill" }
    return Bill(
        doc.text("shop"), doc.text("number"), BillState.entries.firstOrNull { it.name == doc["state"] } ?: BillState.OPEN, doc.text("at"),
        list("lines").map { BillLine(it.text("name"), it.whole("qty").toInt(), it.whole("rate")) },
        list("taxes").map { BillTax(it.text("name"), it.whole("sum"), it["included"] == true) },
        doc.whole("total"), list("paidBy").map { it.text("name") to it.whole("sum") }, doc.text("currency"), doc.whole("paid"),
    )
}

/** The size of a page in points, 72 to an inch. */
data class Paper(val width: Int, val height: Int) {
    val margin: Int get() = if (width < 260) 8 else if (width < 420) 20 else 48
}

/** The size of a phone screen, so that a PDF can be read in a chat without zooming. */
val PHONE = Paper(340, 736)

private fun Pdf.lines(bill: Bill) {
    for (l in bill.lines) {
        keep(40)
        line(l.name, formatMoney(l.amount))
        line("${l.qty} x ${formatMoney(l.rate)}", size = 11, quiet = true)
    }
}

private fun Pdf.sums(bill: Bill, size: Int) {
    val (inside, added) = bill.taxes.partition { it.included }
    if (added.isNotEmpty()) line("Before tax", formatMoney(bill.lines.sumOf { it.amount }))
    for (tax in added) line(tax.label, formatMoney(tax.amount))
    line("Total", formatMoney(bill.total), size = size, bold = true)
    for (tax in inside) line("${tax.label} in the total", formatMoney(tax.amount), size = 11, quiet = true)
    if (bill.paid > 0) { line("Paid so far", formatMoney(bill.paid)); line("Still to pay", formatMoney(bill.due), bold = true) }
}

private const val FOOT = "Made with Mii, the till on your phone. This is not a tax invoice."

/** [customer] is empty for a walk-in. */
fun Bill.asPdf(customer: String = "", paper: Paper = PHONE): ByteArray {
    val pdf = Pdf(paper)
    if (shop.isNotEmpty()) pdf.line(shop, bold = true)
    pdf.line(title, size = 22, bold = true)
    pdf.line(at, "No. $number", size = 11, quiet = true)
    if (customer.isNotEmpty()) pdf.line(customer)
    pdf.gap(10); pdf.rule(); pdf.gap(4)
    pdf.lines(this)
    pdf.gap(8); pdf.rule(); pdf.gap(4)
    pdf.sums(this, 17)
    pdf.line(status)
    if (paidBy.size > 1) for ((label, sum) in paidBy) pdf.line(label, formatMoney(sum), size = 11, quiet = true)
    pdf.gap(10)
    pdf.paragraph(FOOT)
    return pdf.bytes()
}

/** What one customer bought, to send to them. */
fun receipt(shop: Shop, sale: Sale, name: String = "", paper: Paper = PHONE, dateTime: (Long) -> Pair<String, String>): ByteArray =
    shop.bill(sale, name, dateTime).asPdf(if (sale.customerId == WALK_IN) "" else shop.customers[sale.customerId]?.name ?: "Customer", paper)

/** Everything that one customer still owes. Nobody else's bills are ever in it. */
data class Statement(val customer: Customer, val sales: List<Sale>) {
    val total: Money get() = sales.sumOf { it.due }
}

/** One for each customer who owes, the one who owes most first. */
fun Shop.statements(): List<Statement> = unpaidSales.groupBy { it.customerId }
    .map { (id, sales) -> Statement(customers[id] ?: Customer(id, "Customer"), sales) }
    .sortedWith(compareBy({ -it.total }, { it.customer.name.lowercase() }))

fun Statement.asPdf(shop: Shop, name: String, dateTime: (Long) -> Pair<String, String>, paper: Paper = PHONE): ByteArray {
    if (sales.size == 1) return receipt(shop, sales.single(), name, paper, dateTime)
    val pdf = Pdf(paper)
    if (name.isNotEmpty()) pdf.line(name, bold = true)
    pdf.line("Bills to pay", size = 22, bold = true)
    pdf.line(customer.name)
    pdf.line(countOf(sales.size, "bill"), formatMoney(total), size = 17, bold = true)
    for (sale in sales) {
        val bill = shop.bill(sale, name, dateTime)
        pdf.keep(110)
        pdf.gap(14)
        pdf.line(bill.at, "No. ${bill.number}", size = 11, quiet = true)
        pdf.rule(); pdf.gap(4)
        pdf.lines(bill)
        pdf.sums(bill, 13)
    }
    pdf.gap(14); pdf.rule(); pdf.gap(4)
    pdf.line("To pay", formatMoney(total), size = 17, bold = true)
    pdf.gap(10)
    pdf.paragraph(FOOT)
    return pdf.bytes()
}

/** What a message says when nobody wrote anything else. */
fun usualMessage(state: BillState): String = if (state == BillState.PAID) "Thank you. Here is your receipt." else "Here is your bill. Thank you."

private fun message(shop: String, customer: Customer?, text: String, amount: String, link: String?) = buildString {
    if (shop.isNotEmpty()) append("*${plainForChat(shop)}*\n")
    if (customer != null && customer.id != WALK_IN) append("Hello ${plainForChat(customer.name)},\n")
    append(text.trim().ifEmpty { "Here is your bill." })
    append("\n\n").append(amount)
    if (link != null) append("\n\nSee or print it:\n$link")
}

/** The message that goes with the PDF of a bill, or in place of it when there is a [link]. */
fun Bill.message(customer: Customer?, text: String, link: String?): String = message(
    shop, customer, text,
    when (state) { BillState.OPEN -> "So far: "; BillState.UNPAID -> "To pay: "; BillState.PAID -> "Paid: " } + formatMoney(if (state == BillState.UNPAID) due else total), link,
)

fun Statement.message(shop: String, text: String): String =
    message(shop, customer, text, "To pay: ${formatMoney(total)}" + if (sales.size > 1) " for ${countOf(sales.size, "bill")}" else "", null)

/** What happens by itself once a sale is paid. Null follows the kind of shop: on in a shop, where customers expect a receipt. */
data class Receipts(val retail: Boolean = false, val print: Boolean? = null, val whatsapp: Boolean? = null, val email: Boolean? = null) {
    val prints: Boolean get() = print ?: retail
    val whatsapps: Boolean get() = whatsapp ?: retail
    val emails: Boolean get() = email ?: retail

    /** For another kind of shop, its own usual settings count again. */
    fun forRetail(yes: Boolean) = if (yes == retail) this else Receipts(yes)

    fun text(): String = listOf(retail, print, whatsapp, email).joinToString(",") { if (it == null) "" else if (it) "1" else "0" }
}

fun receiptsFrom(text: String?): Receipts {
    val parts = text.orEmpty().split(",").map { when (it) { "1" -> true; "0" -> false; else -> null } }
    return Receipts(parts.getOrNull(0) ?: false, parts.getOrNull(1), parts.getOrNull(2), parts.getOrNull(3))
}

/**
 * The link to a live bill. [secret] opens it, and only this phone and the link have that. [shown] is what whoever opens it
 * sees now, as JSON. [customerId] is who it was made for: a bill that goes to somebody else must not show up behind it.
 */
data class BillLink(val saleId: String, val customerId: String, val id: String, val secret: String, val stop: String, val at: Long, val shown: String) {
    val path: String get() = "/b/$id#$secret"
}

/** A receipt that still has to be e-mailed. */
data class Mail(val key: String, val customerId: String, val sales: List<String>, val message: String, val at: Long)

/** One e-mail on its way to the server. The server sends a [key] only once, so that a lost answer can't make two. */
class Letter(val key: String, val customerId: String, val sales: List<String>, val message: String, val pdf: ByteArray)

/** What became of a [Letter]. [wait] is true when it may work later by itself. */
class Posted(val key: String, val sent: Boolean, val problem: String, val wait: Boolean = false)
