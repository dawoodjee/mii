package mii

/**
 * Sharing one shop between phones. Every phone keeps its own full copy and works on it with or without a connection.
 * Each record (a sale, an item and so on) has a revision on the server. A phone sends what it changed together with
 * the revision it started from. When another phone was first, the two versions are joined here and sent again.
 */
data class Key(val kind: String, val id: String)

/** A record as plain values, ready for JSON. */
typealias Doc = Map<String, Any?>

/** A record that this phone changed. [base] is how it was before, or null when it is new. */
data class Pending(val key: Key, val base: Doc?)

/** A record as the server has it. */
data class Remote(val key: Key, val rev: String, val doc: Doc)

private fun Any?.text() = this as? String ?: ""
private fun Any?.long() = (this as Number).toLong()
private fun Any?.int() = (this as Number).toInt()

private fun Customer.doc(): Doc = mapOf("name" to name)
private fun Item.doc(): Doc = mapOf("name" to name, "group" to group, "uom" to uom, "price" to price, "image" to image, "disabled" to disabled)
private fun PayMethod.doc(): Doc = mapOf("type" to type.name, "network" to network, "title" to title, "number" to number, "disabled" to disabled)
private fun Opening.doc(): Doc =
    mapOf("code" to code, "qty" to qty, "orderPrice" to orderPrice, "sellingPrice" to sellingPrice, "at" to at, "owner" to owner)
private fun Move.doc(): Doc = mapOf("code" to code, "qty" to qty, "at" to at)
private fun Line.doc(): Doc = mapOf("code" to code, "name" to name, "uom" to uom, "rate" to rate, "qty" to qty)
private fun Sale.doc(): Doc = mapOf(
    "customer" to customerId, "openedAt" to openedAt, "owner" to owner, "closedAt" to closedAt, "method" to methodId,
    "settledAt" to settledAt, "lines" to lines.map { it.doc() },
)

private fun saleFrom(id: String, d: Doc) = Sale(
    id, d["customer"].text(),
    (d["lines"] as List<*>).map { val l = it as Map<*, *>; Line(l["code"].text(), l["name"].text(), l["uom"].text(), l["rate"].long(), l["qty"].int()) },
    d["openedAt"].long(), d["owner"].text(), d["closedAt"]?.long(), d["method"] as String?, d["settledAt"]?.long(),
)

/** The record under [key], or null if this phone does not have it. */
fun Shop.doc(key: Key): Doc? = when (key.kind) {
    "customer" -> customers[key.id]?.doc()
    "item" -> items[key.id]?.doc()
    "sale" -> sales[key.id]?.doc()
    "opening" -> openings[key.id]?.doc()
    "move" -> moves[key.id]?.doc()
    "method" -> methods[key.id]?.doc()
    else -> null
}

/** Takes in many records at once. A sale with no lines is one that was removed. Kinds from newer versions are skipped. */
fun Shop.put(records: List<Pair<Key, Doc>>): Shop {
    if (records.isEmpty()) return this
    val customers = customers.toMutableMap()
    val items = items.toMutableMap()
    val sales = sales.toMutableMap()
    val openings = openings.toMutableMap()
    val moves = moves.toMutableMap()
    val methods = methods.toMutableMap()
    for ((key, d) in records) {
        val id = key.id
        when (key.kind) {
            "customer" -> customers[id] = Customer(id, d["name"].text(), customers[id]?.lastUsed ?: 0)
            "item" -> items[id] = Item(id, d["name"].text(), d["group"].text(), d["uom"].text(), d["price"].long(), d["image"].text(), d["disabled"] == true)
            "sale" -> saleFrom(id, d).let { if (it.lines.isEmpty()) sales.remove(id) else sales[id] = it }
            "opening" -> openings[id] =
                Opening(id, d["code"].text(), d["qty"].int(), d["orderPrice"].long(), d["sellingPrice"].long(), d["at"].long(), d["owner"].text())
            "move" -> moves[id] = Move(id, d["code"].text(), d["qty"].int(), d["at"].long())
            "method" -> methods[id] =
                PayMethod(id, PayType.valueOf(d["type"].text()), d["network"].text(), d["title"].text(), d["number"].text(), d["disabled"] == true)
        }
    }
    return Shop(customers, items, sales, openings, moves, methods)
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
    compare("opening", old.openings, new.openings) { it.doc() }
    compare("sale", old.sales, new.sales) { it.doc() }
    compare("move", old.moves, new.moves) { it.doc() }
}

/** What to send for a pending record. Null when there is nothing to tell: it was made and removed before it was ever sent. */
fun outgoing(shop: Shop, pending: Pending): Doc? =
    shop.doc(pending.key) ?: pending.base?.let { if (pending.key.kind == "sale") it + ("lines" to emptyList<Doc>()) else it }

/** The shop after taking in what the server has, and what this phone still has to send. */
data class Received(val shop: Shop, val pending: Map<Key, Pending>)

/**
 * Takes in records from the server. A record that this phone also changed is joined with the server's version, and stays
 * pending unless the result is what the server already has. [newId] names the records a join may have to add.
 */
fun receive(shop: Shop, pending: Map<Key, Pending>, incoming: List<Remote>, newId: () -> String): Received {
    val puts = mutableListOf<Pair<Key, Doc>>()
    val left = pending.toMutableMap()
    for (remote in incoming) {
        val mine = pending[remote.key]
        val local = mine?.let { outgoing(shop, it) }
        if (mine == null || local == null) {
            puts += remote.key to remote.doc
            left.remove(remote.key)
            continue
        }
        val (doc, extra) = join(remote.key, mine.base, local, remote.doc, newId)
        puts += remote.key to doc
        if (same(remote.key, doc, remote.doc)) left.remove(remote.key) else left[remote.key] = Pending(remote.key, remote.doc)
        for ((key, added) in extra) {
            puts += key to added
            left[key] = Pending(key, null)
        }
    }
    return Received(shop.put(puts), left)
}

/** Compares records by meaning: the numbers of a record that came through JSON have another type. */
private fun same(key: Key, a: Doc, b: Doc): Boolean =
    if (key.kind == "sale") saleFrom(key.id, a) == saleFrom(key.id, b) else Shop().put(listOf(key to a)) == Shop().put(listOf(key to b))

private data class Joined(val doc: Doc, val extra: List<Pair<Key, Doc>> = emptyList())

private fun join(key: Key, base: Doc?, local: Doc, remote: Doc, newId: () -> String): Joined = when (key.kind) {
    "sale" -> joinSale(key.id, base?.let { saleFrom(key.id, it) }, saleFrom(key.id, local), saleFrom(key.id, remote), newId)
    // Counts and stock movements never change once made.
    "opening", "move" -> Joined(remote)
    // Each field keeps the change this phone made. A field both changed takes this phone's, which was sent last.
    else -> {
        val before = base?.let { Shop().put(listOf(key to it)).doc(key) }
        Joined(remote.mapValues { (field, theirs) ->
            if (before != null && field in local && local[field] != before[field]) local[field] else theirs
        })
    }
}

private typealias LineKey = Pair<String, Money>

private fun quantities(lines: List<Line>): Map<LineKey, Int> = lines.groupBy { it.code to it.rate }.mapValues { (_, same) -> same.sumOf { it.qty } }

private fun difference(from: List<Line>, to: List<Line>): Map<LineKey, Int> {
    val a = quantities(from)
    val b = quantities(to)
    return (a.keys + b.keys).associateWith { (b[it] ?: 0) - (a[it] ?: 0) }.filterValues { it != 0 }
}

/**
 * Joins two versions of one sale. While it is open, what each phone added or took off counts. Once a phone has closed it,
 * those lines are what the customer paid for and stay as they are; anything the other phone added becomes a sale of its own.
 */
private fun joinSale(id: String, base: Sale?, local: Sale, remote: Sale, newId: () -> String): Joined {
    fun state(s: Sale) = Triple(s.closedAt, s.methodId, s.settledAt)
    val start = base ?: remote.copy(lines = emptyList())
    val localChangedState = state(local) != state(start)
    val remoteChangedState = state(remote) != state(start)
    val winner = if (localChangedState && !remoteChangedState) local else remote
    val other = if (winner === local) remote else local
    val customer = if (local.customerId != start.customerId) local.customerId else remote.customerId
    val names = (local.lines + remote.lines + start.lines).associateBy { it.code to it.rate }
    val change = difference(start.lines, other.lines)
    val extra = mutableListOf<Pair<Key, Doc>>()
    val lines: List<Line>
    val leftOver: Map<LineKey, Int>
    if (winner.isOpen) {
        val sum = quantities(winner.lines).toMutableMap()
        for ((line, qty) in change) sum[line] = (sum[line] ?: 0) + qty
        lines = sum.filterValues { it > 0 }.map { (line, qty) -> names.getValue(line).copy(qty = qty) }
        leftOver = sum.filterValues { it < 0 }
    } else {
        lines = winner.lines
        leftOver = change.filterValues { it < 0 }
        val more = change.filterValues { it > 0 }.map { (line, qty) -> names.getValue(line).copy(qty = qty) }
        if (more.isNotEmpty()) "S-${newId()}".let { extra += Key("sale", it) to other.copy(id = it, customerId = customer, lines = more).doc() }
    }
    // Both phones gave the same thing back, or one gave back something the other was paid for. The stock got it once too often.
    for ((line, qty) in leftOver) newId().let { extra += Key("move", it) to Move(it, line.first, qty, maxOf(local.openedAt, remote.openedAt)).doc() }
    return Joined(winner.copy(id = id, customerId = customer, openedAt = remote.openedAt, owner = remote.owner, lines = lines).doc(), extra)
}
