package mii

/**
 * Sharing one shop between phones. Every phone keeps its own full copy and works on it with or without a connection.
 * Each record (a sale, an item and so on) has a revision on the server. A phone sends what it changed together with
 * the revision it started from. When another phone was first, the two versions are joined here and sent again.
 */
data class Key(val kind: String, val id: String)

/** A record as plain values, ready for JSON. */
typealias Doc = Map<String, Any?>

/**
 * A record that this phone changed. [base] is how it was before, or null when it is new. [sent] is what went out under
 * the id [change] and has not been answered yet. The answer can get lost, so the same thing is sent until there is one.
 */
data class Pending(val key: Key, val base: Doc?, val sent: Doc? = null, val change: String? = null)

/** A record as the server has it. [yours] is the last change from this phone that is part of it. */
data class Remote(val key: Key, val rev: String, val doc: Doc, val yours: String? = null)

/** One change on its way to the server, which refuses it unless [rev] is still the latest revision of the record. */
data class Outgoing(val key: Key, val rev: String?, val change: String, val doc: Doc)

/** Where this phone is with the server: what it still has to send, the revisions it has, and up to where it has read. */
data class SyncState(val pending: Map<Key, Pending> = emptyMap(), val revs: Map<Key, String> = emptyMap(), val cursor: String = "0") {
    /** True when the server has this sale as it is on this phone, which is as good as a backup of it. */
    fun hasSale(id: String): Boolean = Key("sale", id).let { it in revs && it !in pending }

    /** Notes what an action on this phone changed. */
    fun noting(old: Shop, new: Shop): SyncState {
        val news = changedRecords(old, new).filter { it.key !in pending }
        return if (news.isEmpty()) this else copy(pending = pending + news.associateBy { it.key })
    }
}

/** An open walk-in sale stays on its phone until it is paid or gets a name: two phones serve two different walk-ins. */
private fun Shop.isHeld(key: Key) = key.kind == "sale" && sales[key.id]?.let { it.isOpen && it.customerId == WALK_IN } == true

/** The changes that can go to the server now. */
fun waiting(shop: Shop, state: SyncState): List<Pending> =
    state.pending.values.filter { it.sent != null || (!shop.isHeld(it.key) && outgoing(shop, it) != null) }

/** Picks up to [limit] changes to send. Save the new state before sending, or a lost answer could count a change twice. */
fun prepare(shop: Shop, state: SyncState, limit: Int, newId: () -> String): Pair<SyncState, List<Outgoing>> {
    val pending = state.pending.toMutableMap()
    for ((key, p) in state.pending) if (p.base == null && p.sent == null && outgoing(shop, p) == null) pending.remove(key)
    val out = waiting(shop, state).take(limit).map { p ->
        val ready = if (p.sent != null) p else p.copy(sent = outgoing(shop, p), change = newId()).also { pending[p.key] = it }
        Outgoing(p.key, state.revs[p.key], ready.change!!, ready.sent!!)
    }
    return state.copy(pending = pending) to out
}

/** Takes in the server's answer: the revisions of the changes it [accepted], and the records that are new to this phone. */
fun settle(shop: Shop, state: SyncState, accepted: Map<Key, String>, incoming: List<Remote>, cursor: String, newId: () -> String): Pair<Shop, SyncState> {
    val pending = state.pending.toMutableMap()
    for (key in accepted.keys) pending[key]?.let { p ->
        val now = outgoing(shop, p)
        if (p.sent == null || now == null || same(key, now, p.sent)) pending.remove(key) else pending[key] = Pending(key, p.sent)
    }
    val revs = state.revs + accepted
    val news = incoming.filter { revs[it.key] != it.rev }
    val received = receive(shop, pending, news, newId)
    return received.shop to SyncState(received.pending, revs + news.associate { it.key to it.rev }, cursor)
}

private fun Any?.text() = this as? String ?: ""
private fun Any?.long() = (this as Number).toLong()
private fun Any?.int() = (this as Number).toInt()

private fun Customer.doc(): Doc = mapOf("name" to name, "phone" to phone, "email" to email, "limit" to limit, "days" to days)
private fun Item.doc(): Doc = mapOf("name" to name, "group" to group, "uom" to uom, "price" to price, "image" to image, "disabled" to disabled, "tax" to tax, "barcode" to barcode,
    "low" to low, "orderQty" to orderQty)
private fun Tax.doc(): Doc = mapOf("name" to name, "rate" to rate, "included" to included, "usual" to usual, "disabled" to disabled)
private fun Shift.doc(): Doc = mapOf(
    "owner" to owner, "openedAt" to openedAt, "float" to float, "closedAt" to closedAt, "expected" to expected, "counted" to counted, "note" to note,
)
private fun PayMethod.doc(): Doc = mapOf("type" to type.name, "network" to network, "title" to title, "number" to number, "disabled" to disabled)
private fun Opening.doc(): Doc =
    mapOf("code" to code, "qty" to qty, "orderPrice" to orderPrice, "sellingPrice" to sellingPrice, "at" to at, "owner" to owner, "count" to count, "made" to made)
private fun Move.doc(): Doc = mapOf("code" to code, "qty" to qty, "at" to at)
private fun docs(lines: List<PurchaseLine>) = lines.map { mapOf("code" to it.code, "name" to it.name, "uom" to it.uom, "qty" to it.qty, "cost" to it.cost) }
private fun money(list: List<Installment>) = list.map { mapOf("id" to it.id, "method" to it.methodId, "amount" to it.amount, "at" to it.at, "by" to it.by, "cancelled" to it.cancelled) }
private fun Purchase.doc(): Doc = mapOf(
    "supplier" to supplier, "reference" to reference, "at" to at, "owner" to owner, "method" to methodId, "cancelled" to cancelled,
    "lines" to docs(lines), "installments" to money(installments),
)
private fun Count.doc(): Doc = mapOf(
    "owner" to owner, "madeAt" to madeAt, "at" to at, "state" to state.name, "note" to note, "decidedBy" to decidedBy, "decidedAt" to decidedAt,
    "lines" to lines.map { mapOf("code" to it.code, "qty" to it.qty, "at" to it.at) },
)
private fun Loss.doc(): Doc = mapOf(
    "code" to code, "name" to name, "qty" to qty, "reason" to reason, "note" to note, "cost" to cost, "at" to at, "owner" to owner, "cancelled" to cancelled,
)
private fun Return.doc(): Doc =
    mapOf("purchase" to purchase, "supplier" to supplier, "lines" to docs(lines), "at" to at, "owner" to owner, "method" to methodId, "cancelled" to cancelled)
private fun Supplier.doc(): Doc = mapOf("name" to name, "phone" to phone, "email" to email, "note" to note)
private fun CashMove.doc(): Doc = mapOf("amount" to amount, "why" to why, "note" to note, "at" to at, "owner" to owner, "cancelled" to cancelled)
private fun Photo.doc(): Doc = mapOf("of" to of, "image" to image, "at" to at)
private fun Expense.doc(): Doc =
    mapOf("category" to category, "note" to note, "amount" to amount, "at" to at, "owner" to owner, "method" to methodId, "cancelled" to cancelled)
/** Only a line with tax says so: ERPNext's invoice of a sale is made again when the lines look different. */
private fun Line.doc(): Doc = mapOf("code" to code, "name" to name, "uom" to uom, "rate" to rate, "qty" to qty) +
    if (tax == null) emptyMap() else mapOf("tax" to mapOf("name" to tax.name, "rate" to tax.rate, "included" to tax.included))

/**
 * [Sale.taxes] added up is "tax", also when it is 0. The server knows by it that the phone's version of Mii has taxes, and
 * by "payments", also when there are none, that it knows sales that were paid in several ways.
 */
private fun Sale.doc(): Doc = mapOf(
    "customer" to customerId, "openedAt" to openedAt, "owner" to owner, "closedAt" to closedAt, "method" to methodId,
    "settledAt" to settledAt, "lines" to lines.map { it.doc() }, "cashier" to cashier, "tax" to taxes.sumOf { it.second }, "total" to total,
    "payments" to payments.map { mapOf("method" to it.methodId, "amount" to it.amount) }, "installments" to money(installments),
)

private fun installmentsFrom(d: Doc) = (d["installments"] as List<*>?).orEmpty().map {
    val p = it as Map<*, *>
    Installment(p["id"].text(), p["method"].text(), p["amount"].long(), p["at"].long(), p["by"].text(), p["cancelled"] == true)
}.inOrder()

private fun linesFrom(d: Doc) = (d["lines"] as List<*>).map { val l = it as Map<*, *>; PurchaseLine(l["code"].text(), l["name"].text(), l["uom"].text(), l["qty"].int(), l["cost"].long()) }

private fun purchaseFrom(id: String, d: Doc) = Purchase(
    id, d["supplier"].text(), d["reference"].text(), linesFrom(d), d["at"].long(), d["owner"].text(), d["method"].text(), d["cancelled"] == true, installmentsFrom(d),
)

private fun countFrom(id: String, d: Doc) = Count(
    id, d["owner"].text(), d["madeAt"].long(), d["at"]?.long(), (d["lines"] as List<*>).map { val l = it as Map<*, *>; Counted(l["code"].text(), l["qty"].int(), l["at"].long()) },
    CountState.valueOf(d["state"].text()), d["note"].text(), d["decidedBy"].text(), d["decidedAt"]?.long(),
)

private fun saleFrom(id: String, d: Doc) = Sale(
    id, d["customer"].text(),
    (d["lines"] as List<*>).map {
        val l = it as Map<*, *>
        val tax = (l["tax"] as Map<*, *>?)?.let { t -> LineTax(t["name"].text(), t["rate"].int(), t["included"] == true) }
        Line(l["code"].text(), l["name"].text(), l["uom"].text(), l["rate"].long(), l["qty"].int(), tax)
    },
    d["openedAt"].long(), d["owner"].text(), d["closedAt"]?.long(), d["method"] as String?, d["settledAt"]?.long(), d["cashier"].text(),
    (d["payments"] as List<*>?).orEmpty().map { val p = it as Map<*, *>; Payment(p["method"].text(), p["amount"].long()) }, installmentsFrom(d),
)

/** The record under [key], or null if this phone does not have it. */
fun Shop.doc(key: Key): Doc? = when (key.kind) {
    "customer" -> customers[key.id]?.doc()
    "item" -> items[key.id]?.doc()
    "sale" -> sales[key.id]?.doc()
    "opening" -> openings[key.id]?.doc()
    "move" -> moves[key.id]?.doc()
    "method" -> methods[key.id]?.doc()
    "tax" -> taxes[key.id]?.doc()
    "shift" -> shifts[key.id]?.doc()
    "purchase" -> purchases[key.id]?.doc()
    "expense" -> expenses[key.id]?.doc()
    "count" -> counts[key.id]?.doc()
    "loss" -> losses[key.id]?.doc()
    "return" -> returns[key.id]?.doc()
    "supplier" -> suppliers[key.id]?.doc()
    "photo" -> photos[key.id]?.doc()
    "cash" -> cash[key.id]?.doc()
    else -> null
}

/** True for a record that was deleted on the server, where test data can be cleaned up. */
private val Doc.isDeleted get() = this["deleted"] == true

/** Takes in many records at once. A sale with no lines is one that was removed. Kinds from newer versions are skipped. */
fun Shop.put(records: List<Pair<Key, Doc>>): Shop {
    if (records.isEmpty()) return this
    val customers = customers.toMutableMap()
    val items = items.toMutableMap()
    val sales = sales.toMutableMap()
    val openings = openings.toMutableMap()
    val moves = moves.toMutableMap()
    val methods = methods.toMutableMap()
    val taxes = taxes.toMutableMap()
    val shifts = shifts.toMutableMap()
    val purchases = purchases.toMutableMap()
    val expenses = expenses.toMutableMap()
    val counts = counts.toMutableMap()
    val losses = losses.toMutableMap()
    val returns = returns.toMutableMap()
    val suppliers = suppliers.toMutableMap()
    val photos = photos.toMutableMap()
    val cash = cash.toMutableMap()
    for ((key, d) in records) {
        val id = key.id
        if (d.isDeleted) {
            when (key.kind) {
                "customer" -> customers; "item" -> items; "sale" -> sales; "opening" -> openings; "move" -> moves; "method" -> methods
                "tax" -> taxes; "shift" -> shifts; "purchase" -> purchases; "expense" -> expenses; "count" -> counts; "loss" -> losses
                "return" -> returns; "supplier" -> suppliers; "photo" -> photos; "cash" -> cash
                else -> continue
            }.remove(id)
            continue
        }
        when (key.kind) {
            "customer" -> customers[id] = Customer(id, d["name"].text(), customers[id]?.lastUsed ?: 0, d["phone"].text(), d["email"].text(), d["limit"]?.long(), d["days"]?.int())
            "item" -> items[id] =
                Item(id, d["name"].text(), d["group"].text(), d["uom"].text(), d["price"].long(), d["image"].text(), d["disabled"] == true, d["tax"].text(), d["barcode"].text(),
                    d["low"]?.int(), d["orderQty"]?.int() ?: 0)
            "sale" -> saleFrom(id, d).let { if (it.lines.isEmpty()) sales.remove(id) else sales[id] = it }
            "opening" -> openings[id] =
                Opening(id, d["code"].text(), d["qty"].int(), d["orderPrice"].long(), d["sellingPrice"].long(), d["at"].long(), d["owner"].text(), d["count"].text(), (d["made"] ?: d["at"]).long())
            "move" -> moves[id] = Move(id, d["code"].text(), d["qty"].int(), d["at"].long())
            "method" -> methods[id] =
                PayMethod(id, PayType.valueOf(d["type"].text()), d["network"].text(), d["title"].text(), d["number"].text(), d["disabled"] == true)
            "tax" -> taxes[id] = Tax(id, d["name"].text(), d["rate"].int(), d["included"] == true, d["usual"] == true, d["disabled"] == true)
            "shift" -> shifts[id] = Shift(
                id, d["owner"].text(), d["openedAt"].long(), d["float"].long(), d["closedAt"]?.long(), d["expected"].long(), d["counted"].long(), d["note"].text(),
            )
            "purchase" -> purchases[id] = purchaseFrom(id, d)
            "expense" -> expenses[id] =
                Expense(id, d["category"].text(), d["note"].text(), d["amount"].long(), d["at"].long(), d["owner"].text(), d["method"].text(), d["cancelled"] == true)
            "count" -> counts[id] = countFrom(id, d)
            "loss" -> losses[id] = Loss(
                id, d["code"].text(), d["name"].text(), d["qty"].int(), d["reason"].text(), d["note"].text(), d["cost"].long(), d["at"].long(), d["owner"].text(), d["cancelled"] == true,
            )
            "return" -> returns[id] =
                Return(id, d["purchase"].text(), d["supplier"].text(), linesFrom(d), d["at"].long(), d["owner"].text(), d["method"].text(), d["cancelled"] == true)
            "supplier" -> suppliers[id] = Supplier(id, d["name"].text(), d["phone"].text(), d["email"].text(), d["note"].text())
            "photo" -> photos[id] = Photo(id, d["of"].text(), d["image"].text(), d["at"].long())
            "cash" -> cash[id] = CashMove(id, d["amount"].long(), d["why"].text(), d["note"].text(), d["at"].long(), d["owner"].text(), d["cancelled"] == true)
        }
    }
    return Shop(customers, items, sales, openings, moves, methods, taxes, shifts, purchases, expenses, counts, losses, returns, suppliers, photos, cash)
}

/** The records that differ between two states of the shop, with how each was before. */
fun changedRecords(old: Shop, new: Shop): List<Pending> = buildList {
    fun <T> compare(kind: String, a: Map<String, T>, b: Map<String, T>, doc: (T) -> Doc) {
        if (a === b) return
        for ((id, value) in b) {
            val before = a[id]
            if (before === value) continue
            val base = before?.let(doc)
            if (base != doc(value)) add(Pending(Key(kind, id), base))
        }
        for ((id, value) in a) if (id !in b) add(Pending(Key(kind, id), doc(value)))
    }
    compare("customer", old.customers, new.customers) { it.doc() }
    compare("item", old.items, new.items) { it.doc() }
    compare("method", old.methods, new.methods) { it.doc() }
    compare("tax", old.taxes, new.taxes) { it.doc() }
    compare("shift", old.shifts, new.shifts) { it.doc() }
    compare("opening", old.openings, new.openings) { it.doc() }
    compare("sale", old.sales, new.sales) { it.doc() }
    compare("purchase", old.purchases, new.purchases) { it.doc() }
    compare("expense", old.expenses, new.expenses) { it.doc() }
    compare("count", old.counts, new.counts) { it.doc() }
    compare("loss", old.losses, new.losses) { it.doc() }
    compare("return", old.returns, new.returns) { it.doc() }
    compare("supplier", old.suppliers, new.suppliers) { it.doc() }
    compare("photo", old.photos, new.photos) { it.doc() }
    compare("cash", old.cash, new.cash) { it.doc() }
    compare("move", old.moves, new.moves) { it.doc() }
}

/** What to send for a pending record. Null when there is nothing to tell: it was made and removed before it was ever sent. */
fun outgoing(shop: Shop, pending: Pending): Doc? =
    shop.doc(pending.key) ?: (pending.sent ?: pending.base)?.let { if (pending.key.kind == "sale") it + ("lines" to emptyList<Doc>()) else it }

/** The shop after taking in what the server has, and what this phone still has to send. */
private data class Received(val shop: Shop, val pending: Map<Key, Pending>)

/**
 * Takes in records from the server. A record that this phone also changed is joined with the server's version, and stays
 * pending unless the result is what the server already has. [newId] names the records a join may have to add.
 */
private fun receive(shop: Shop, pending: Map<Key, Pending>, incoming: List<Remote>, newId: () -> String): Received {
    val puts = mutableListOf<Pair<Key, Doc>>()
    val left = pending.toMutableMap()
    val (deleted, there) = incoming.partition { it.doc.isDeleted }
    for (remote in there) {
        val mine = pending[remote.key]
        val local = mine?.let { outgoing(shop, it) }
        // What this phone sent is already part of the server's version, so only what came after it still has to be added.
        val base = if (mine?.change != null && mine.change == remote.yours) mine.sent else mine?.base
        if (mine == null || local == null) {
            puts += remote.key to remote.doc
            left.remove(remote.key)
            continue
        }
        val (doc, extra) = join(remote.key, base, local, remote.doc, newId)
        puts += remote.key to doc
        if (same(remote.key, doc, remote.doc)) left.remove(remote.key) else left[remote.key] = Pending(remote.key, remote.doc)
        for ((key, added) in extra) {
            puts += key to added
            left[key] = Pending(key, null)
        }
    }
    var next = shop.put(puts)
    // Sales first, because an item only stays when a sale that stays needs it.
    for (remote in deleted.sortedByDescending { it.key.kind == "sale" }) {
        val key = remote.key
        val base = pending[key]?.let { if (it.change != null && it.change == remote.yours) it.sent else it.base }
        val local = next.doc(key)
        val stays = local != null && when (key.kind) {
            "sale" -> base != null && !same(key, local, base) // sold or paid on this phone since: real money, so it comes back
            "customer" -> next.sales.values.any { it.customerId == key.id }
            "item" -> next.sales.values.any { sale -> sale.lines.any { it.code == key.id } }
            "method" -> next.sales.values.any { sale -> sale.methodId == key.id || sale.payments.any { it.methodId == key.id } || sale.installments.any { it.methodId == key.id } }
            else -> false
        }
        if (stays) left[key] = Pending(key, remote.doc)
        else {
            left.remove(key)
            next = next.put(listOf(key to remote.doc))
        }
    }
    return Received(next, left)
}

/** Compares records by meaning: the numbers of a record that came through JSON have another type. */
private fun same(key: Key, a: Doc, b: Doc): Boolean =
    if (key.kind == "sale") saleFrom(key.id, a) == saleFrom(key.id, b) else Shop().put(listOf(key to a)) == Shop().put(listOf(key to b))

private data class Joined(val doc: Doc, val extra: List<Pair<Key, Doc>> = emptyList())

private fun join(key: Key, base: Doc?, local: Doc, remote: Doc, newId: () -> String): Joined = when (key.kind) {
    "sale" -> joinSale(key.id, base?.let { saleFrom(key.id, it) }, saleFrom(key.id, local), saleFrom(key.id, remote), newId)
    // Counts and stock movements never change once made. Only a part of a count that was cancelled is taken back.
    "opening" -> Joined(if (Shop().put(listOf(key to local)).openings.getValue(key.id).isVoid) local else remote)
    "move" -> Joined(remote)
    "count" -> Joined(joinCount(base?.let { countFrom(key.id, it) }, countFrom(key.id, local), countFrom(key.id, remote)).doc())
    "purchase" -> joinPurchase(key, base, local, remote)
    else -> Joined(joinFields(key, base, local, remote))
}

/** Each field keeps the change this phone made. A field both changed takes this phone's, which was sent last. */
private fun joinFields(key: Key, base: Doc?, local: Doc, remote: Doc): Doc {
    val before = base?.let { Shop().put(listOf(key to it)).doc(key) }
    // A field that only this phone knows is from a newer version of the app than the other phone's.
    return (remote.keys + local.keys).associateWith { field ->
        if (field !in remote || (before != null && field in local && local[field] != before[field])) local[field] else remote[field]
    }
}

/** What two phones paid a supplier counts together. */
private fun joinPurchase(key: Key, base: Doc?, local: Doc, remote: Doc): Joined {
    val fields = purchaseFrom(key.id, joinFields(key, base, local, remote))
    val (before, mine, theirs) = listOf(base, local, remote).map { d -> d?.let { purchaseFrom(key.id, it).withInstallments().installments }.orEmpty() }
    val cancelled = local["cancelled"] == true || remote["cancelled"] == true
    return Joined(fields.copy(installments = joinInstallments(before, mine, theirs), cancelled = cancelled).balanced().doc())
}

/**
 * The same sale from two phones that have not shared it before, such as after leaving and joining again. Nobody knows what
 * changed since, so nothing is added up: a closed sale stands, and of two open ones the larger number of each item does.
 */
private fun joinUnrelated(local: Sale, remote: Sale): Joined {
    if (!local.isOpen && !remote.isOpen && (local.installments + remote.installments).isNotEmpty()) return Joined(joinMoney(null, local, remote, remote).doc())
    if (!local.isOpen || !remote.isOpen) return Joined((if (remote.isOpen) local else remote).doc())
    val mine = quantities(local.lines)
    val theirs = quantities(remote.lines)
    val names = (remote.lines + local.lines).associateBy { it.code to it.rate }
    return Joined(remote.copy(lines = names.map { (line, it) -> it.copy(qty = maxOf(mine[line] ?: 0, theirs[line] ?: 0)) }).doc())
}

private typealias LineKey = Pair<String, Money>

private fun quantities(lines: List<Line>): Map<LineKey, Int> = lines.groupBy { it.code to it.rate }.mapValues { (_, same) -> same.sumOf { it.qty } }

private fun difference(from: List<Line>, to: List<Line>): Map<LineKey, Int> {
    val a = quantities(from)
    val b = quantities(to)
    return (a.keys + b.keys).associateWith { (b[it] ?: 0) - (a[it] ?: 0) }.filterValues { it != 0 }
}

/** [sale] with all the money that came in for it on either phone. Nothing that was taken is ever dropped, also when it is too much. */
private fun joinMoney(base: Sale?, local: Sale, remote: Sale, sale: Sale): Sale =
    sale.copy(installments = joinInstallments(base?.withInstallments()?.installments.orEmpty(), local.withInstallments().installments, remote.withInstallments().installments)).balanced()

/**
 * Joins two versions of one sale. While it is open, what each phone added or took off counts, and also on a bill that is owed
 * and that an admin changed on each. Once a phone has closed or settled it, those lines are what the customer paid for and
 * stay as they are; anything the other phone added becomes a sale of its own.
 */
private fun joinSale(id: String, base: Sale?, local: Sale, remote: Sale, newId: () -> String): Joined {
    fun state(s: Sale) = listOf(s.closedAt, s.methodId, s.settledAt, s.payments)
    if (base == null) return joinUnrelated(local, remote)
    val start = base
    val localChangedState = state(local) != state(start)
    val remoteChangedState = state(remote) != state(start)
    // A bill that is owed can be paid on both phones, and of one that both just closed, one may be owed and the other paid.
    val bothClosed = !local.isOpen && !remote.isOpen
    val isMoneyJoined = bothClosed && (!start.isOpen || local.isUnpaid != remote.isUnpaid || (local.installments + remote.installments).any { !it.cancelled })
    val bothOwed = start.isUnpaid && local.isUnpaid && remote.isUnpaid
    val winner = when {
        local.isOpen != remote.isOpen && (if (local.isOpen) remote else local).installments.any { it !in start.installments } -> if (local.isOpen) remote else local
        localChangedState && !remoteChangedState -> local
        else -> remote
    }
    val other = if (winner === local) remote else local
    val customer = if (local.customerId != start.customerId) local.customerId else remote.customerId
    val names = (local.lines + remote.lines + start.lines).associateBy { it.code to it.rate }
    val change = difference(start.lines, other.lines)
    val extra = mutableListOf<Pair<Key, Doc>>()
    val lines: List<Line>
    val leftOver: Map<LineKey, Int>
    if (winner.isOpen || bothOwed) {
        val sum = quantities(winner.lines).toMutableMap()
        for ((line, qty) in change) sum[line] = (sum[line] ?: 0) + qty
        lines = sum.filterValues { it > 0 }.map { (line, qty) -> names.getValue(line).copy(qty = qty) }
        leftOver = sum.filterValues { it < 0 }
    } else {
        lines = winner.lines
        leftOver = change.filterValues { it < 0 }
        val more = change.filterValues { it > 0 }.map { (line, qty) -> names.getValue(line).copy(qty = qty) }
        if (more.isNotEmpty()) "S-${newId()}".let { extra += Key("sale", it) to separate(other, it, customer, more, isMoneyJoined).doc() }
    }
    // Both phones gave the same thing back, or one gave back something the other was paid for. The stock got it once too often.
    for ((line, qty) in leftOver) newId().let { extra += Key("move", it) to Move(it, line.first, qty, maxOf(local.openedAt, remote.openedAt)).doc() }
    val joined = winner.copy(id = id, customerId = customer, openedAt = remote.openedAt, owner = remote.owner, lines = lines)
    return Joined((if (isMoneyJoined) joinMoney(start, local, remote, joined) else joined).doc(), extra)
}

/** What is left over as a sale of its own. Money that already counts for the first one does not count here again. */
private fun separate(from: Sale, id: String, customerId: String, lines: List<Line>, isPaidThere: Boolean): Sale {
    val new = from.copy(id = id, customerId = customerId, lines = lines, installments = emptyList())
    return if (from.isOpen || (!isPaidThere && from.installments.active.isEmpty())) new else new.copy(methodId = UNPAID, settledAt = null, cashier = "", payments = emptyList())
}
