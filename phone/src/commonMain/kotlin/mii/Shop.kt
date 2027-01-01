package mii

/** Money is in hundredths: ngwee, cents. It is a whole number, so totals never pick up rounding errors. */
typealias Money = Long

const val APP_VERSION = "0.15.0"

const val WALK_IN = "walk-in"

/** Stands in for a payment method on a sale that was closed while the money is still owed. */
const val UNPAID = "unpaid"

/** [phone] is their WhatsApp number as it was typed, see [whatsappNumber]. */
data class Customer(val id: String, val name: String, val lastUsed: Long = 0, val phone: String = "", val email: String = "")

data class Item(
    val code: String,
    val name: String,
    val group: String,
    val uom: String,
    val price: Money,
    val image: String = "",
    val disabled: Boolean = false,
    /** The id of its tax, [NO_TAX], or empty for the shop's usual one. */
    val tax: String = "",
    /** Several are separated by spaces: a maker may change the code while old packets are still on the shelf. */
    val barcode: String = "",
) {
    val barcodes: List<String> get() = barcode.split(" ").filter { it.isNotEmpty() }
}

data class Line(val code: String, val name: String, val uom: String, val rate: Money, val qty: Int, val tax: LineTax? = null) {
    val amount: Money get() = rate * qty
}

enum class PayType(val label: String, val erpnext: String) {
    CASH("Cash", "Cash"), MOBILE("Mobile money", "Phone"), BANK("Bank or card", "Bank")
}

/** A way to be paid. Mobile money has one entry per network and number, so each can be added up on its own. */
data class PayMethod(
    val id: String,
    val type: PayType,
    val network: String = "",
    val title: String = "",
    val number: String = "",
    val disabled: Boolean = false,
) {
    val label: String get() = if (type == PayType.CASH) type.label else listOf(network, number).filter { it.isNotEmpty() }.joinToString(" ")
}

/** A part of a sale's money that came in through one method. */
data class Payment(val methodId: String, val amount: Money)

data class Sale(
    val id: String,
    val customerId: String,
    val lines: List<Line>,
    val openedAt: Long,
    val owner: String,
    val closedAt: Long? = null,
    val methodId: String? = null,
    /** Set only when the money came after the sale was closed. */
    val settledAt: Long? = null,
    /** Who took the money, for their shift. Empty on sales from before there were shifts. */
    val cashier: String = "",
    /**
     * Only filled when one sale was paid in several ways. [methodId] is then the one that paid the most, which is all that
     * versions of the app before 0.13 know.
     */
    val payments: List<Payment> = emptyList(),
) {
    val isOpen: Boolean get() = closedAt == null
    val isUnpaid: Boolean get() = !isOpen && methodId == UNPAID
    val paidAt: Long? get() = if (isUnpaid) null else settledAt ?: closedAt
    /** The tax in this sale, for each kind of it. */
    val taxes: List<Pair<LineTax, Money>> get() =
        lines.filter { it.tax != null }.groupBy { it.tax!! }.map { (tax, lines) -> tax to tax.on(lines.sumOf { it.amount }) }
    val total: Money get() = lines.sumOf { it.amount } + taxes.sumOf { (tax, sum) -> if (tax.included) 0 else sum }
    /** What came in through each method, which is always the whole total. Empty while the money is still owed. */
    val parts: List<Payment> get() = when {
        isOpen || isUnpaid -> emptyList()
        payments.isNotEmpty() && payments.sumOf { it.amount } == total -> payments
        else -> listOf(Payment(methodId ?: "", total))
    }
    val isSplit: Boolean get() = parts.size > 1
    val takenBy: String get() = cashier.ifEmpty { owner }
}

/** A stock count: from [at] on, the item has [qty] on hand. */
data class Opening(
    val id: String,
    val code: String,
    val qty: Int,
    val orderPrice: Money,
    val sellingPrice: Money,
    val at: Long,
    val owner: String,
)

/** Stock leaving (negative) or coming back (positive) through a sale. */
data class Move(val id: String, val code: String, val qty: Int, val at: Long)

/** The balance goes below zero when more is sold than was counted or bought. */
data class StockLine(val item: Item, val opening: Int, val sold: Int, val bought: Int = 0) {
    val balance: Int get() = opening + bought - sold
}

/** Who did something, when, and an id for the record it creates. */
data class Stamp(val id: String, val at: Long, val user: String)

/**
 * What was sold, with the paid and the unpaid sales next to each other. Every sale counts once: on the day its money came
 * in, or while it is owed, on the day it was closed.
 */
data class Sold(val paid: List<Sale>, val unpaid: List<Sale>) {
    val all: List<Sale> get() = paid + unpaid
    val paidTotal: Money get() = paid.sumOf { it.total }
    val unpaidTotal: Money get() = unpaid.sumOf { it.total }
    val total: Money get() = paidTotal + unpaidTotal

    /** Each sales person's part, the largest first. */
    fun byPerson(): List<Pair<String, Sold>> = all.map { it.owner }.distinct()
        .map { who -> who.ifEmpty { "No name" } to Sold(paid.filter { it.owner == who }, unpaid.filter { it.owner == who }) }
        .sortedWith(compareBy({ -it.second.total }, { it.first }))
}

/** Everything the till knows. Each action returns a new Shop and leaves this one untouched. */
data class Shop(
    val customers: Map<String, Customer> = emptyMap(),
    val items: Map<String, Item> = emptyMap(),
    val sales: Map<String, Sale> = emptyMap(),
    val openings: Map<String, Opening> = emptyMap(),
    val moves: Map<String, Move> = emptyMap(),
    val methods: Map<String, PayMethod> = emptyMap(),
    val taxes: Map<String, Tax> = emptyMap(),
    val shifts: Map<String, Shift> = emptyMap(),
    val purchases: Map<String, Purchase> = emptyMap(),
    val expenses: Map<String, Expense> = emptyMap(),
) {
    val openSales: List<Sale> get() = sales.values.filter { it.isOpen }

    /** The customer's oldest open sale. There can be a second one when two phones served the same customer at once. */
    fun openSale(customerId: String): Sale? =
        sales.values.filter { it.isOpen && it.customerId == customerId }.minWithOrNull(compareBy({ it.openedAt }, { it.id }))

    /** Walk-in first, then customers with an open sale, then the most recently served. */
    fun customerPills(): List<Customer> {
        val open = openSales.map { it.customerId }.toSet()
        return customers.values.sortedWith(
            compareByDescending<Customer> { it.id == WALK_IN }
                .thenByDescending { it.id in open }
                .thenByDescending { it.lastUsed }
                .thenBy { it.name.lowercase() },
        )
    }

    val activeItems: List<Item> get() = items.values.filter { !it.disabled }.sortedBy { it.name.lowercase() }

    val groups: List<String> get() = activeItems.map { it.group }.distinct().sortedBy { it.lowercase() }

    /**
     * The best sellers of each category, best first. Only sales closed before [today] count, so that the tiles keep their
     * places while people are selling. On the first day there are none, so then all of them do.
     */
    fun popular(today: Long, each: Int = 4, days: Int = 30): Map<String, List<Item>> {
        val closed = sales.values.filter { it.closedAt != null }
        val before = closed.filter { it.closedAt!! in (today - days * 86_400_000L)..<today }
        val sold = before.ifEmpty { closed }.flatMap { it.lines }.groupBy { it.code }.mapValues { (_, lines) -> lines.sumOf { it.qty } }
        val byGroup = activeItems.groupBy { it.group }
        return groups.associateWith { g -> byGroup.getValue(g).sortedByDescending { sold[it.code] ?: 0 }.take(each) }
    }

    fun addCustomer(name: String, stamp: Stamp): Shop {
        val clean = name.trim()
        require(clean.isNotEmpty()) { "Enter a name" }
        require(findCustomer(clean) == null) { "$clean is already a customer" }
        return copy(customers = customers + (stamp.id to Customer(stamp.id, clean, stamp.at)))
    }

    /** How a customer can be reached. Both may be empty. */
    fun saveContact(customerId: String, phone: String, email: String): Shop {
        require(customerId != WALK_IN) { "A walk-in has no number. Choose a name first." }
        require(phone.isBlank() || whatsappNumber(phone) != null) { "Enter the number with its country code, like +260 977 123456" }
        require(email.isBlank() || isEmail(email.trim())) { "Enter an e-mail address, like name@example.com" }
        return copy(customers = customers + (customerId to customers.getValue(customerId).copy(phone = phone.trim(), email = email.trim())))
    }

    /** What a new item starts with when it is like [item]. Its barcode stays behind, because that belongs to one item only. */
    fun copyOf(item: Item): Item = item.copy(code = "", barcode = "", disabled = false)

    fun findCustomer(name: String): Customer? =
        customers.values.firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }

    /**
     * Adds [delta] of an item to the customer's open sale, opening one if needed. A sale can hold an item
     * at two prices after two sales are joined; [rate] says which of the two to change.
     */
    fun change(customerId: String, code: String, delta: Int, stamp: Stamp, rate: Money? = null): Shop {
        val item = items.getValue(code)
        val customer = customers.getValue(customerId)
        val sale = openSale(customerId) ?: Sale("S-" + stamp.id, customerId, emptyList(), stamp.at, stamp.user)
        val line = sale.lines.firstOrNull { it.code == code && (rate == null || it.rate == rate) }
        val before = line?.qty ?: 0
        val after = maxOf(0, before + delta)
        if (after == before) return this
        val lines = when {
            line == null -> sale.lines + lineOf(item, after)
            after == 0 -> sale.lines - line
            else -> sale.lines.map { if (it === line) it.copy(qty = after) else it }
        }
        return copy(
            sales = if (lines.isEmpty()) sales - sale.id else sales + (sale.id to sale.copy(lines = lines)),
            moves = moves + (stamp.id to Move(stamp.id, code, before - after, stamp.at)),
            customers = customers + (customerId to customer.copy(lastUsed = stamp.at)),
        )
    }

    /** A line of a sale at today's price and tax. */
    fun lineOf(item: Item, qty: Int): Line = Line(item.code, item.name, item.uom, item.price, qty, taxOf(item)?.onLine())

    /** Adds one of [item] to [lines], next to what is there at another price. */
    fun addTo(lines: List<Line>, item: Item): List<Line> = join(lines, listOf(lineOf(item, 1)))

    /** Two phones may each have set up the same method, so each label shows once. */
    val activeMethods: List<PayMethod> get() = methods.values.filter { !it.disabled }.sortedWith(compareBy({ it.type }, { it.label.lowercase() })).distinctBy { it.label.lowercase() }

    fun saveMethod(method: PayMethod): Shop {
        val clean = if (method.type == PayType.CASH) method.copy(network = "", title = "", number = "")
        else method.copy(network = method.network.trim(), title = method.title.trim(), number = method.number.trim())
        if (clean.type != PayType.CASH) {
            require(clean.network.isNotEmpty()) { if (clean.type == PayType.MOBILE) "Enter the network" else "Enter the bank" }
            require(clean.number.isNotEmpty()) { if (clean.type == PayType.MOBILE) "Enter the phone number" else "Enter the account number" }
        }
        require(methods.values.none { it.id != clean.id && it.label.equals(clean.label, ignoreCase = true) }) {
            "${clean.label} is already set up"
        }
        return copy(methods = methods + (clean.id to clean))
    }

    fun pay(saleId: String, methodId: String, at: Long, by: String = ""): Shop {
        val sale = sales.getValue(saleId)
        if (methodId != UNPAID) return pay(saleId, listOf(Payment(methodId, sale.total)), at, by)
        require(sale.isOpen) { "This sale is already closed" }
        require(sale.customerId != WALK_IN) { "Choose who owes this" }
        return copy(sales = sales + (saleId to sale.copy(closedAt = at, methodId = UNPAID, cashier = "", payments = emptyList())))
    }

    /** Closes a sale that was paid in one or several ways. */
    fun pay(saleId: String, paid: List<Payment>, at: Long, by: String = ""): Shop {
        val sale = sales.getValue(saleId)
        require(sale.isOpen) { "This sale is already closed" }
        return copy(sales = sales + (saleId to paidWith(sale, paid).copy(closedAt = at, cashier = by)))
    }

    /** The sale with these payments, which have to be exactly its total. */
    private fun paidWith(sale: Sale, paid: List<Payment>): Sale {
        // The same method twice is one payment: it is also one amount to look for in that account.
        val parts = paid.groupBy { it.methodId }.map { (id, list) -> Payment(id, list.sumOf { it.amount }) }
        require(parts.isNotEmpty() && parts.all { methods[it.methodId]?.disabled == false }) { "Choose how it was paid" }
        require(parts.size == 1 || parts.all { it.amount > 0 }) { "Enter an amount for each payment" }
        val left = sale.total - parts.sumOf { it.amount }
        require(left == 0L) { if (left > 0) "${formatMoney(left)} is not paid yet" else "${formatMoney(-left)} too much" }
        return sale.copy(methodId = parts.maxBy { it.amount }.methodId, payments = if (parts.size == 1) emptyList() else parts)
    }

    /** Records the money for a sale that was closed unpaid. */
    fun settle(saleId: String, methodId: String, at: Long, by: String = ""): Shop = settle(saleId, listOf(Payment(methodId, sales.getValue(saleId).total)), at, by)

    fun settle(saleId: String, paid: List<Payment>, at: Long, by: String = ""): Shop {
        val sale = sales.getValue(saleId)
        require(sale.isUnpaid) { "This sale is already paid" }
        return copy(sales = sales + (saleId to paidWith(sale, paid).copy(settledAt = at, cashier = by)))
    }

    /** Undoes [settle]. */
    fun unsettle(saleId: String): Shop =
        copy(sales = sales + (saleId to sales.getValue(saleId).copy(methodId = UNPAID, settledAt = null, cashier = "", payments = emptyList())))

    /** Corrects how a paid sale was paid. The time it was paid stays the same. */
    fun changeMethod(saleId: String, methodId: String): Shop = changeMethod(saleId, listOf(Payment(methodId, sales.getValue(saleId).total)))

    fun changeMethod(saleId: String, paid: List<Payment>): Shop {
        val sale = sales.getValue(saleId)
        require(!sale.isOpen && !sale.isUnpaid) { "This sale is not paid yet" }
        return copy(sales = sales + (saleId to paidWith(sale, paid)))
    }

    /**
     * Changes what is on a bill that is still owed. It stays on the day it was closed. What was added leaves the stock, and
     * what was taken off comes back to it. The stamp's id begins the ids of those movements.
     */
    fun editBill(saleId: String, lines: List<Line>, stamp: Stamp): Shop {
        val sale = sales.getValue(saleId)
        require(sale.isUnpaid) { "This bill is not open to changes" }
        val clean = lines.filter { it.qty > 0 }
        require(clean.isNotEmpty()) { "Leave at least one item on the bill" }
        fun count(list: List<Line>) = list.groupBy { it.code }.mapValues { (_, same) -> same.sumOf { it.qty } }
        val before = count(sale.lines)
        val after = count(clean)
        val changed = (before.keys + after.keys).map { it to (before[it] ?: 0) - (after[it] ?: 0) }.filter { it.second != 0 }
        val back = changed.mapIndexed { i, (code, qty) -> Move("${stamp.id}-$i", code, qty, stamp.at) }
        return copy(sales = sales + (saleId to sale.copy(lines = clean)), moves = moves + back.associateBy { it.id })
    }

    /** Every sale still owed, oldest first. */
    val unpaidSales: List<Sale> get() = sales.values.filter { it.isUnpaid }.sortedBy { it.closedAt }

    fun methodLabel(methodId: String?): String = methods[methodId]?.label ?: "Method not recorded"

    fun methodLabel(sale: Sale): String =
        if (sale.isUnpaid) "Unpaid" else if (sale.isOpen) methodLabel(null) else sale.parts.joinToString(" + ") { methodLabel(it.methodId) }

    /** Without the shop's own number, which a customer could take for theirs. */
    fun receiptLabel(methodId: String): String = methods[methodId]?.let { if (it.type == PayType.CASH) it.label else it.network } ?: methodLabel(methodId)

    fun receiptLabel(sale: Sale): String = if (sale.parts.isEmpty()) methodLabel(sale) else sale.parts.joinToString(" + ") { receiptLabel(it.methodId) }

    /** The method, with the amount of each when there are several. */
    private fun paidText(sale: Sale) = if (sale.isSplit) sale.parts.map { "${methodLabel(it.methodId)} ${it.amount}" }.sorted().joinToString() else methodLabel(sale)

    /**
     * Sales that were paid in this shop with one method, and in [next] with another: two phones took money for the same
     * sale, or one of them corrected it.
     */
    fun paidDifferentlyIn(next: Shop): List<Sale> = next.sales.values.filter { now ->
        val before = sales[now.id]
        before?.closedAt != null && now.closedAt != null && paidText(before) != next.paidText(now)
    }

    /** What came in through each method, largest first. */
    fun paidByMethod(paid: List<Sale>): List<Pair<String, Money>> =
        paid.flatMap { it.parts }.groupBy { methodLabel(it.methodId) }.map { (label, list) -> label to list.sumOf { it.amount } }.sortedByDescending { it.second }

    /** Undoes [pay]. If the customer has started another sale since, the two are joined. */
    fun reopen(saleId: String): Shop {
        val sale = sales.getValue(saleId)
        val newer = openSale(sale.customerId)
        val open = sale.copy(closedAt = null, methodId = null, settledAt = null, cashier = "", payments = emptyList())
        if (newer == null || newer.id == saleId) return copy(sales = sales + (saleId to open))
        return copy(sales = sales - newer.id + (saleId to open.copy(lines = join(sale.lines, newer.lines))))
    }

    /** Puts an open sale under another customer, joining that customer's open sale if there is one. */
    fun assign(saleId: String, customerId: String): Shop {
        val sale = sales.getValue(saleId)
        require(sale.isOpen) { "This sale is already closed" }
        if (sale.customerId == customerId) return this
        val theirs = openSale(customerId)
            ?: return copy(sales = sales + (saleId to sale.copy(customerId = customerId)))
        return copy(sales = sales - saleId + (theirs.id to theirs.copy(lines = join(theirs.lines, sale.lines))))
    }

    private fun join(a: List<Line>, b: List<Line>): List<Line> {
        val out = a.toMutableList()
        for (line in b) {
            val i = out.indexOfFirst { it.code == line.code && it.rate == line.rate && it.tax == line.tax }
            if (i >= 0) out[i] = out[i].copy(qty = out[i].qty + line.qty) else out += line
        }
        return out
    }

    /** A new item's code is its name, as in ERPNext. The code then stays the same if the name changes. */
    fun saveItem(item: Item): Shop {
        val clean = item.copy(
            code = item.code.ifEmpty { item.name.trim() },
            name = item.name.trim(),
            group = groups.firstOrNull { it.equals(item.group.trim(), ignoreCase = true) } ?: item.group.trim(),
            uom = item.uom.trim().ifEmpty { "Nos" },
            barcode = cleanBarcodes(item.barcode),
        )
        require(clean.name.isNotEmpty()) { "Enter an item name" }
        require(clean.group.isNotEmpty()) { "Enter a category" }
        require(clean.price >= 0) { "Enter a price" }
        if (item.code.isEmpty()) {
            require(items.keys.none { it.equals(clean.code, ignoreCase = true) }) { "${clean.code} is already an item" }
        }
        for (code in clean.barcodes) scanned(code)?.let { other ->
            require(other.code == clean.code) { "${other.name} already has the barcode $code" }
        }
        return copy(items = items + (clean.code to clean))
    }

    /** The item with this barcode. One that is hidden does not count. */
    fun scanned(barcode: String): Item? = cleanBarcodes(barcode).let { code ->
        if (code.isEmpty()) null else items.values.firstOrNull { !it.disabled && it.barcodes.any { b -> sameBarcode(b, code) } }
    }

    /** Records counted stock. The selling price becomes the item's price. */
    fun setOpening(code: String, qty: Int, orderPrice: Money, sellingPrice: Money, stamp: Stamp): Shop {
        require(qty >= 0) { "Enter a quantity" }
        require(orderPrice >= 0 && sellingPrice >= 0) { "Enter a price" }
        val item = items.getValue(code)
        return copy(
            items = items + (code to item.copy(price = sellingPrice)),
            openings = openings + (stamp.id to Opening(stamp.id, code, qty, orderPrice, sellingPrice, stamp.at, stamp.user)),
        )
    }

    /** What one of it cost last, from a stock count or a purchase, or null if nobody said. */
    fun lastCost(code: String): Money? = (
        openings.values.filter { it.code == code && it.orderPrice > 0 }.map { it.at to it.orderPrice } +
            purchases.values.filter { !it.cancelled }.flatMap { p -> p.lines.filter { it.code == code && it.cost > 0 }.map { p.at to it.cost } }
        ).maxByOrNull { it.first }?.second

    fun lastOpening(code: String): Opening? = openings.values.filter { it.code == code }.maxByOrNull { it.at }

    /** The items whose stock was ever counted. With ERPNext's stock, only what it keeps count of. */
    val counted: Set<String> get() = openings.values.map { it.code }.toSet()

    /**
     * Opening, bought, sold and balance per item. Bought and sold count from the last stock count. An item that was
     * never counted starts at 0. Open sales count as sold: the food has already left the kitchen.
     */
    fun stock(): List<StockLine> {
        val latest = openings.values.groupBy { it.code }.mapValues { (_, all) -> all.maxBy { it.at } }
        val sold = mutableMapOf<String, Int>()
        val bought = mutableMapOf<String, Int>()
        for (move in moves.values) {
            val from = latest[move.code]?.at ?: 0
            if (move.at < from) continue
            if (move.isPurchase) bought[move.code] = (bought[move.code] ?: 0) + move.qty
            else sold[move.code] = (sold[move.code] ?: 0) - move.qty
        }
        return items.values
            .filter { !it.disabled || (sold[it.code] ?: 0) != 0 || (bought[it.code] ?: 0) != 0 }
            .sortedWith(compareBy({ it.group.lowercase() }, { it.name.lowercase() }))
            .map { StockLine(it, latest[it.code]?.qty ?: 0, sold[it.code] ?: 0, bought[it.code] ?: 0) }
    }

    /** Sales whose money came in since [from] and before [until]. */
    fun paidSince(from: Long, until: Long = Long.MAX_VALUE): List<Sale> =
        sales.values.filter { (it.paidAt ?: -1) in from..<until }.sortedByDescending { it.paidAt }

    /** What was sold since [from] and before [until]. */
    fun sold(from: Long, until: Long = Long.MAX_VALUE) = Sold(paidSince(from, until), unpaidSales.filter { it.closedAt!! in from..<until })

    /** Sales closed since [from] and before [until], paid or not. */
    fun closedSince(from: Long, until: Long = Long.MAX_VALUE): List<Sale> = sales.values.filter { (it.closedAt ?: -1) in from..<until }

    /** True when a sale from before [today] was closed or settled after the last backup, and is not [safe] elsewhere. */
    fun needsBackup(lastBackup: Long, today: Long, safe: (saleId: String) -> Boolean = { false }): Boolean =
        sales.values.any { sale -> listOfNotNull(sale.closedAt, sale.settledAt).any { it in lastBackup..<today } && !safe(sale.id) }
}

fun formatMoney(m: Money): String {
    val abs = if (m < 0) -m else m
    val whole = (abs / 100).toString().reversed().chunked(3).joinToString(",").reversed()
    val cents = abs % 100
    return (if (m < 0) "-" else "") + moneySign + whole + if (cents == 0L) "" else "." + cents.toString().padStart(2, '0')
}

/** Reads "25", "25.5" or "1,250.00". Returns null for anything else, also for "2,5", which must not become 25. */
fun parseMoney(text: String): Money? {
    val clean = text.trim().removePrefix(moneySign.trim()).trim()
    if (!Regex("""(\d{1,9}|[1-9]\d{0,2}(,\d{3}){1,2})(\.\d{1,2})?""").matches(clean)) return null
    val parts = clean.replace(",", "").split(".")
    return parts[0].toLong() * 100 + (parts.getOrNull(1)?.padEnd(2, '0')?.toLong() ?: 0)
}
