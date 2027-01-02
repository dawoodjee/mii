package mii

/** One SQL statement with its values. [table] is only for reading and testing. */
data class Sql(val table: String, val text: String, val args: List<Any?> = emptyList())

/** What to run to bring storage up to each version. Never edit an entry that has been released: phones hold that version. */
val MIGRATIONS = listOf(
    listOf(
        "CREATE TABLE IF NOT EXISTS user (id TEXT PRIMARY KEY, name TEXT NOT NULL, salt TEXT NOT NULL, pin_hash TEXT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS customer (id TEXT PRIMARY KEY, customer_name TEXT NOT NULL, last_used INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS item (item_code TEXT PRIMARY KEY, item_name TEXT NOT NULL, item_group TEXT NOT NULL, " +
            "stock_uom TEXT NOT NULL, standard_rate INTEGER NOT NULL, image TEXT NOT NULL, disabled INTEGER NOT NULL)",
        "CREATE TABLE IF NOT EXISTS sale (id TEXT PRIMARY KEY, customer TEXT NOT NULL, opened_at INTEGER NOT NULL, " +
            "closed_at INTEGER, owner TEXT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS sale_item (sale TEXT NOT NULL, idx INTEGER NOT NULL, item_code TEXT NOT NULL, " +
            "item_name TEXT NOT NULL, uom TEXT NOT NULL, rate INTEGER NOT NULL, qty INTEGER NOT NULL, PRIMARY KEY (sale, idx))",
        "CREATE TABLE IF NOT EXISTS stock_opening (id TEXT PRIMARY KEY, item_code TEXT NOT NULL, qty INTEGER NOT NULL, " +
            "valuation_rate INTEGER NOT NULL, selling_rate INTEGER NOT NULL, at INTEGER NOT NULL, owner TEXT NOT NULL)",
        "CREATE TABLE IF NOT EXISTS stock_move (id TEXT PRIMARY KEY, item_code TEXT NOT NULL, qty INTEGER NOT NULL, at INTEGER NOT NULL)",
    ),
    listOf(
        "ALTER TABLE sale ADD COLUMN method TEXT",
        "CREATE TABLE pay_method (id TEXT PRIMARY KEY, type TEXT NOT NULL, network TEXT NOT NULL, title TEXT NOT NULL, " +
            "number TEXT NOT NULL, disabled INTEGER NOT NULL)",
    ),
    listOf("ALTER TABLE sale ADD COLUMN settled_at INTEGER"),
    listOf(
        "CREATE TABLE setting (name TEXT PRIMARY KEY, value TEXT NOT NULL)",
        "CREATE TABLE sync_rev (kind TEXT NOT NULL, id TEXT NOT NULL, rev TEXT NOT NULL, PRIMARY KEY (kind, id))",
        "CREATE TABLE sync_pending (kind TEXT NOT NULL, id TEXT NOT NULL, base TEXT, sent TEXT, change_id TEXT, PRIMARY KEY (kind, id))",
    ),
    listOf(
        "ALTER TABLE item ADD COLUMN tax TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE item ADD COLUMN barcode TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE sale ADD COLUMN cashier TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE sale_item ADD COLUMN tax_name TEXT",
        "ALTER TABLE sale_item ADD COLUMN tax_rate INTEGER",
        "ALTER TABLE sale_item ADD COLUMN tax_included INTEGER",
        "CREATE TABLE tax (id TEXT PRIMARY KEY, name TEXT NOT NULL, rate INTEGER NOT NULL, included INTEGER NOT NULL, " +
            "usual INTEGER NOT NULL, disabled INTEGER NOT NULL)",
        "CREATE TABLE shift (id TEXT PRIMARY KEY, owner TEXT NOT NULL, opened_at INTEGER NOT NULL, opening_cash INTEGER NOT NULL, " +
            "closed_at INTEGER, expected_cash INTEGER NOT NULL, counted_cash INTEGER NOT NULL, note TEXT NOT NULL)",
        // Phones that were updated first may have shared taxes and shifts already, which the version before this one skipped.
        "DELETE FROM sync_rev",
        "DELETE FROM setting WHERE name = 'cursor'",
    ),
    listOf(
        // Whoever uses a phone already could do everything, and keeps that.
        "ALTER TABLE user ADD COLUMN admin INTEGER NOT NULL DEFAULT 1",
        "ALTER TABLE customer ADD COLUMN phone TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE customer ADD COLUMN email TEXT NOT NULL DEFAULT ''",
        "CREATE TABLE sale_payment (sale TEXT NOT NULL, idx INTEGER NOT NULL, method TEXT NOT NULL, amount INTEGER NOT NULL, PRIMARY KEY (sale, idx))",
        "CREATE TABLE purchase (id TEXT PRIMARY KEY, supplier TEXT NOT NULL, reference TEXT NOT NULL, at INTEGER NOT NULL, owner TEXT NOT NULL, " +
            "method TEXT NOT NULL, cancelled INTEGER NOT NULL)",
        "CREATE TABLE purchase_item (purchase TEXT NOT NULL, idx INTEGER NOT NULL, item_code TEXT NOT NULL, item_name TEXT NOT NULL, " +
            "uom TEXT NOT NULL, qty INTEGER NOT NULL, rate INTEGER NOT NULL, PRIMARY KEY (purchase, idx))",
        "CREATE TABLE expense (id TEXT PRIMARY KEY, category TEXT NOT NULL, note TEXT NOT NULL, amount INTEGER NOT NULL, at INTEGER NOT NULL, " +
            "owner TEXT NOT NULL, method TEXT NOT NULL, cancelled INTEGER NOT NULL)",
        // Only of this phone: neither shared nor in a backup.
        "CREATE TABLE bill_link (sale TEXT PRIMARY KEY, customer TEXT NOT NULL, id TEXT NOT NULL, secret TEXT NOT NULL, stop TEXT NOT NULL, " +
            "at INTEGER NOT NULL, shown TEXT NOT NULL)",
        "CREATE TABLE mail (id TEXT PRIMARY KEY, customer TEXT NOT NULL, sales TEXT NOT NULL, message TEXT NOT NULL, at INTEGER NOT NULL)",
        // As above, for what the version before this one skipped.
        "DELETE FROM sync_rev",
        "DELETE FROM setting WHERE name = 'cursor'",
    ),
    listOf(
        "ALTER TABLE customer ADD COLUMN credit_limit INTEGER",
        "ALTER TABLE customer ADD COLUMN credit_days INTEGER",
        "ALTER TABLE item ADD COLUMN low_stock INTEGER",
        "ALTER TABLE item ADD COLUMN order_qty INTEGER NOT NULL DEFAULT 0",
        "ALTER TABLE stock_opening ADD COLUMN stock_count TEXT NOT NULL DEFAULT ''",
        "ALTER TABLE stock_opening ADD COLUMN made_at INTEGER",
        "CREATE TABLE sale_installment (sale TEXT NOT NULL, id TEXT NOT NULL, method TEXT NOT NULL, amount INTEGER NOT NULL, at INTEGER NOT NULL, " +
            "taken_by TEXT NOT NULL, cancelled INTEGER NOT NULL, PRIMARY KEY (sale, id))",
        "CREATE TABLE purchase_installment (purchase TEXT NOT NULL, id TEXT NOT NULL, method TEXT NOT NULL, amount INTEGER NOT NULL, at INTEGER NOT NULL, " +
            "paid_by TEXT NOT NULL, cancelled INTEGER NOT NULL, PRIMARY KEY (purchase, id))",
        "CREATE TABLE stock_count (id TEXT PRIMARY KEY, owner TEXT NOT NULL, made_at INTEGER NOT NULL, at INTEGER, state TEXT NOT NULL, " +
            "note TEXT NOT NULL, decided_by TEXT NOT NULL, decided_at INTEGER)",
        "CREATE TABLE stock_count_item (stock_count TEXT NOT NULL, idx INTEGER NOT NULL, item_code TEXT NOT NULL, qty INTEGER NOT NULL, " +
            "at INTEGER NOT NULL, PRIMARY KEY (stock_count, idx))",
        "CREATE TABLE stock_loss (id TEXT PRIMARY KEY, item_code TEXT NOT NULL, item_name TEXT NOT NULL, qty INTEGER NOT NULL, reason TEXT NOT NULL, " +
            "note TEXT NOT NULL, rate INTEGER NOT NULL, at INTEGER NOT NULL, owner TEXT NOT NULL, cancelled INTEGER NOT NULL)",
        "CREATE TABLE purchase_return (id TEXT PRIMARY KEY, purchase TEXT NOT NULL, supplier TEXT NOT NULL, at INTEGER NOT NULL, owner TEXT NOT NULL, " +
            "method TEXT NOT NULL, cancelled INTEGER NOT NULL)",
        "CREATE TABLE purchase_return_item (purchase_return TEXT NOT NULL, idx INTEGER NOT NULL, item_code TEXT NOT NULL, item_name TEXT NOT NULL, " +
            "uom TEXT NOT NULL, qty INTEGER NOT NULL, rate INTEGER NOT NULL, PRIMARY KEY (purchase_return, idx))",
        "CREATE TABLE supplier (id TEXT PRIMARY KEY, supplier_name TEXT NOT NULL, phone TEXT NOT NULL, email TEXT NOT NULL, note TEXT NOT NULL)",
        "CREATE TABLE photo (id TEXT PRIMARY KEY, attached_to TEXT NOT NULL, image TEXT NOT NULL, at INTEGER NOT NULL)",
        // As above, for what the version before this one skipped.
        "DELETE FROM sync_rev",
        "DELETE FROM setting WHERE name = 'cursor'",
    ),
    listOf(
        "CREATE TABLE cash_move (id TEXT PRIMARY KEY, amount INTEGER NOT NULL, why TEXT NOT NULL, note TEXT NOT NULL, at INTEGER NOT NULL, " +
            "owner TEXT NOT NULL, cancelled INTEGER NOT NULL)",
        // As above, for what the version before this one skipped.
        "DELETE FROM sync_rev",
        "DELETE FROM setting WHERE name = 'cursor'",
    ),
)

/** The statements that bring storage from [version] (0 for a new phone) to the latest. */
fun migrate(version: Int): List<Sql> =
    if (version >= MIGRATIONS.size) emptyList()
    else (MIGRATIONS.drop(version).flatten() + "PRAGMA user_version = ${MIGRATIONS.size}").map { Sql("schema", it) }

/** The tables that hold the shop, in the order [shopFrom] expects them. */
val SHOP_TABLES = listOf(
    "customer", "item", "sale", "sale_item", "stock_opening", "stock_move", "pay_method", "tax", "shift", "sale_payment", "purchase", "purchase_item", "expense",
    "sale_installment", "purchase_installment", "stock_count", "stock_count_item", "stock_loss", "purchase_return", "purchase_return_item", "supplier", "photo", "cash_move",
)

private fun insert(table: String, vararg args: Any?) =
    Sql(table, "INSERT OR REPLACE INTO $table VALUES (${args.joinToString(",") { "?" }})", args.toList())

/** The statements that turn the stored [old] shop into [new]. */
fun changes(old: Shop, new: Shop): List<Sql> = buildList {
    fun <T> diff(a: Map<String, T>, b: Map<String, T>, delete: (String) -> List<Sql>, save: (T) -> List<Sql>) {
        if (a === b) return
        for (key in a.keys) if (key !in b) addAll(delete(key))
        for ((key, value) in b) if (a[key] != value) addAll(save(value))
    }

    fun drop(table: String, key: String = "id") = { id: String -> listOf(Sql(table, "DELETE FROM $table WHERE $key = ?", listOf(id))) }
    diff(old.customers, new.customers, drop("customer")) { listOf(insert("customer", it.id, it.name, it.lastUsed, it.phone, it.email, it.limit, it.days)) }
    diff(old.items, new.items, drop("item", "item_code")) {
        listOf(insert("item", it.code, it.name, it.group, it.uom, it.price, it.image, if (it.disabled) 1 else 0, it.tax, it.barcode, it.low, it.orderQty))
    }
    val dropLines = { id: String -> drop("sale_item", "sale")(id) + drop("sale_payment", "sale")(id) + drop("sale_installment", "sale")(id) }
    fun money(table: String, id: String, list: List<Installment>) = list.map { insert(table, id, it.id, it.methodId, it.amount, it.at, it.by, if (it.cancelled) 1 else 0) }
    diff(old.sales, new.sales, { drop("sale")(it) + dropLines(it) }) { sale ->
        listOf(insert("sale", sale.id, sale.customerId, sale.openedAt, sale.closedAt, sale.owner, sale.methodId, sale.settledAt, sale.cashier)) + dropLines(sale.id) +
            sale.lines.mapIndexed { i, l ->
                insert("sale_item", sale.id, i, l.code, l.name, l.uom, l.rate, l.qty, l.tax?.name, l.tax?.rate, l.tax?.let { if (it.included) 1 else 0 })
            } + sale.payments.mapIndexed { i, p -> insert("sale_payment", sale.id, i, p.methodId, p.amount) } + money("sale_installment", sale.id, sale.installments)
    }
    diff(old.openings, new.openings, drop("stock_opening")) {
        listOf(insert("stock_opening", it.id, it.code, it.qty, it.orderPrice, it.sellingPrice, it.at, it.owner, it.count, it.made))
    }
    diff(old.methods, new.methods, drop("pay_method")) {
        listOf(insert("pay_method", it.id, it.type.name, it.network, it.title, it.number, if (it.disabled) 1 else 0))
    }
    diff(old.taxes, new.taxes, drop("tax")) {
        listOf(insert("tax", it.id, it.name, it.rate, if (it.included) 1 else 0, if (it.usual) 1 else 0, if (it.disabled) 1 else 0))
    }
    diff(old.shifts, new.shifts, drop("shift")) {
        listOf(insert("shift", it.id, it.owner, it.openedAt, it.float, it.closedAt, it.expected, it.counted, it.note))
    }
    val dropBought = { id: String -> drop("purchase_item", "purchase")(id) + drop("purchase_installment", "purchase")(id) }
    diff(old.purchases, new.purchases, { drop("purchase")(it) + dropBought(it) }) { p ->
        listOf(insert("purchase", p.id, p.supplier, p.reference, p.at, p.owner, p.methodId, if (p.cancelled) 1 else 0)) + dropBought(p.id) +
            p.lines.mapIndexed { i, l -> insert("purchase_item", p.id, i, l.code, l.name, l.uom, l.qty, l.cost) } + money("purchase_installment", p.id, p.installments)
    }
    diff(old.expenses, new.expenses, drop("expense")) {
        listOf(insert("expense", it.id, it.category, it.note, it.amount, it.at, it.owner, it.methodId, if (it.cancelled) 1 else 0))
    }
    val dropCounted = drop("stock_count_item", "stock_count")
    diff(old.counts, new.counts, { drop("stock_count")(it) + dropCounted(it) }) { c ->
        listOf(insert("stock_count", c.id, c.owner, c.madeAt, c.at, c.state.name, c.note, c.decidedBy, c.decidedAt)) + dropCounted(c.id) +
            c.lines.mapIndexed { i, l -> insert("stock_count_item", c.id, i, l.code, l.qty, l.at) }
    }
    diff(old.losses, new.losses, drop("stock_loss")) {
        listOf(insert("stock_loss", it.id, it.code, it.name, it.qty, it.reason, it.note, it.cost, it.at, it.owner, if (it.cancelled) 1 else 0))
    }
    val dropReturned = drop("purchase_return_item", "purchase_return")
    diff(old.returns, new.returns, { drop("purchase_return")(it) + dropReturned(it) }) { r ->
        listOf(insert("purchase_return", r.id, r.purchase, r.supplier, r.at, r.owner, r.methodId, if (r.cancelled) 1 else 0)) + dropReturned(r.id) +
            r.lines.mapIndexed { i, l -> insert("purchase_return_item", r.id, i, l.code, l.name, l.uom, l.qty, l.cost) }
    }
    diff(old.suppliers, new.suppliers, drop("supplier")) { listOf(insert("supplier", it.id, it.name, it.phone, it.email, it.note)) }
    diff(old.photos, new.photos, drop("photo")) { listOf(insert("photo", it.id, it.of, it.image, it.at)) }
    diff(old.cash, new.cash, drop("cash_move")) { listOf(insert("cash_move", it.id, it.amount, it.why, it.note, it.at, it.owner, if (it.cancelled) 1 else 0)) }
    diff(old.moves, new.moves, drop("stock_move")) { listOf(insert("stock_move", it.id, it.code, it.qty, it.at)) }
}

/** The statements that turn the stored [old] sync state into [new]. They belong in one transaction with the shop's [changes]. */
fun syncChanges(old: SyncState, new: SyncState, json: (Doc) -> String): List<Sql> = buildList {
    if (old === new) return@buildList
    if (old.pending !== new.pending) {
        for (key in old.pending.keys) if (key !in new.pending) add(Sql("sync_pending", "DELETE FROM sync_pending WHERE kind = ? AND id = ?", listOf(key.kind, key.id)))
        for ((key, p) in new.pending) if (old.pending[key] !== p) add(insert("sync_pending", key.kind, key.id, p.base?.let(json), p.sent?.let(json), p.change))
    }
    if (old.revs !== new.revs) for ((key, rev) in new.revs) if (old.revs[key] != rev) add(insert("sync_rev", key.kind, key.id, rev))
    if (old.cursor != new.cursor) add(insert("setting", "cursor", new.cursor))
}

/** Rebuilds the sync state from the rows of sync_pending and sync_rev. */
fun syncFrom(pending: List<List<Any?>>, revs: List<List<Any?>>, cursor: String?, parse: (String) -> Doc): SyncState = SyncState(
    pending.map { Pending(Key(it[0] as String, it[1] as String), (it[2] as String?)?.let(parse), (it[3] as String?)?.let(parse), it[4] as String?) }.associateBy { it.key },
    revs.associate { Key(it[0] as String, it[1] as String) to it[2] as String },
    cursor ?: "0",
)

/** Rebuilds the shop from the rows of [SHOP_TABLES], also from a backup made before a table or column existed. */
fun shopFrom(tables: List<List<List<Any?>>>): Shop {
    fun Any?.s() = this as String
    fun Any?.l() = (this as Number).toLong()
    fun Any?.i() = (this as Number).toInt()
    val (customers, items, sales, lines, openings) = tables
    val linesBySale = lines.sortedBy { it[1].i() }.groupBy({ it[0].s() }) {
        val tax = it.getOrNull(7)?.let { name -> LineTax(name.s(), it[8].i(), it[9].i() == 1) }
        Line(it[2].s(), it[3].s(), it[4].s(), it[5].l(), it[6].i(), tax)
    }
    fun table(name: String) = tables.getOrElse(SHOP_TABLES.indexOf(name)) { emptyList() }
    val payments = table("sale_payment").sortedBy { it[1].i() }.groupBy({ it[0].s() }) { Payment(it[2].s(), it[3].l()) }
    fun lines(name: String) = table(name).sortedBy { it[1].i() }.groupBy({ it[0].s() }) { PurchaseLine(it[2].s(), it[3].s(), it[4].s(), it[5].i(), it[6].l()) }
    val bought = lines("purchase_item")
    val returned = lines("purchase_return_item")
    fun money(name: String) = table(name).groupBy({ it[0].s() }) { Installment(it[1].s(), it[2].s(), it[3].l(), it[4].l(), it[5].s(), it[6].i() == 1) }.mapValues { it.value.inOrder() }
    val paidLater = money("sale_installment")
    val paidOut = money("purchase_installment")
    val counted = table("stock_count_item").sortedBy { it[1].i() }.groupBy({ it[0].s() }) { Counted(it[2].s(), it[3].i(), it[4].l()) }
    return Shop(
        customers.map { Customer(it[0].s(), it[1].s(), it[2].l(), it.getOrNull(3) as String? ?: "", it.getOrNull(4) as String? ?: "", it.getOrNull(5)?.l(), it.getOrNull(6)?.i()) }.associateBy { it.id },
        items.map {
            Item(it[0].s(), it[1].s(), it[2].s(), it[3].s(), it[4].l(), it[5].s(), it[6].i() == 1, it.getOrNull(7) as String? ?: "", it.getOrNull(8) as String? ?: "",
                it.getOrNull(9)?.i(), it.getOrNull(10)?.i() ?: 0)
        }.associateBy { it.code },
        sales.map {
            Sale(
                it[0].s(), it[1].s(), linesBySale[it[0].s()].orEmpty(), it[2].l(), it[4].s(), it[3]?.l(), it.getOrNull(5) as String?, it.getOrNull(6)?.l(),
                it.getOrNull(7) as String? ?: "", payments[it[0].s()].orEmpty(), paidLater[it[0].s()].orEmpty(),
            )
        }.associateBy { it.id },
        openings.map { Opening(it[0].s(), it[1].s(), it[2].i(), it[3].l(), it[4].l(), it[5].l(), it[6].s(), it.getOrNull(7) as String? ?: "", it.getOrNull(8)?.l() ?: it[5].l()) }.associateBy { it.id },
        tables[5].map { Move(it[0].s(), it[1].s(), it[2].i(), it[3].l()) }.associateBy { it.id },
        tables.getOrElse(6) { emptyList() }.map {
            PayMethod(it[0].s(), PayType.valueOf(it[1].s()), it[2].s(), it[3].s(), it[4].s(), it[5].i() == 1)
        }.associateBy { it.id },
        tables.getOrElse(7) { emptyList() }.map { Tax(it[0].s(), it[1].s(), it[2].i(), it[3].i() == 1, it[4].i() == 1, it[5].i() == 1) }.associateBy { it.id },
        tables.getOrElse(8) { emptyList() }.map {
            Shift(it[0].s(), it[1].s(), it[2].l(), it[3].l(), it[4]?.l(), it[5].l(), it[6].l(), it[7].s())
        }.associateBy { it.id },
        table("purchase").map {
            Purchase(it[0].s(), it[1].s(), it[2].s(), bought[it[0].s()].orEmpty(), it[3].l(), it[4].s(), it[5].s(), it[6].i() == 1, paidOut[it[0].s()].orEmpty())
        }.associateBy { it.id },
        table("expense").map { Expense(it[0].s(), it[1].s(), it[2].s(), it[3].l(), it[4].l(), it[5].s(), it[6].s(), it[7].i() == 1) }.associateBy { it.id },
        table("stock_count").map {
            Count(it[0].s(), it[1].s(), it[2].l(), it[3]?.l(), counted[it[0].s()].orEmpty(), CountState.valueOf(it[4].s()), it[5].s(), it[6].s(), it[7]?.l())
        }.associateBy { it.id },
        table("stock_loss").map { Loss(it[0].s(), it[1].s(), it[2].s(), it[3].i(), it[4].s(), it[5].s(), it[6].l(), it[7].l(), it[8].s(), it[9].i() == 1) }.associateBy { it.id },
        table("purchase_return").map { Return(it[0].s(), it[1].s(), it[2].s(), returned[it[0].s()].orEmpty(), it[3].l(), it[4].s(), it[5].s(), it[6].i() == 1) }.associateBy { it.id },
        table("supplier").map { Supplier(it[0].s(), it[1].s(), it[2].s(), it[3].s(), it[4].s()) }.associateBy { it.id },
        table("photo").map { Photo(it[0].s(), it[1].s(), it[2].s(), it[3].l()) }.associateBy { it.id },
        table("cash_move").map { CashMove(it[0].s(), it[1].l(), it[2].s(), it[3].s(), it[4].l(), it[5].s(), it[6].i() == 1) }.associateBy { it.id },
    )
}

/** The shop as ERPNext documents, keyed by doctype. [dateTime] turns a time into ERPNext's date and time. */
fun erpnextDocs(shop: Shop, dateTime: (Long) -> Pair<String, String>): Map<String, List<Map<String, Any?>>> {
    fun rate(m: Money) = m / 100.0
    fun name(id: String) = shop.customers[id]?.name ?: id
    return mapOf(
        "Customer" to shop.customers.values.map { mapOf("customer_name" to it.name, "customer_type" to "Individual", "mobile_no" to it.phone, "email_id" to it.email) },
        "Item" to shop.items.values.map {
            mapOf(
                "item_code" to it.code, "item_name" to it.name, "item_group" to it.group, "stock_uom" to it.uom,
                "standard_rate" to rate(it.price), "disabled" to if (it.disabled) 1 else 0,
                "barcodes" to it.barcodes.map { code -> mapOf("barcode" to code) },
            )
        },
        "Mode of Payment" to shop.methods.values.map {
            mapOf(
                "mode_of_payment" to it.label, "type" to it.type.erpnext, "enabled" to if (it.disabled) 0 else 1,
                "mii_account_title" to it.title, "mii_account_id" to it.number,
            )
        },
        "Stock Reconciliation" to shop.openings.values.filter { !it.isVoid }.sortedBy { it.at }.map {
            val (date, time) = dateTime(it.at)
            mapOf(
                "purpose" to if (it.count.isEmpty()) "Opening Stock" else "Stock Reconciliation", "set_posting_time" to 1, "posting_date" to date, "posting_time" to time,
                "items" to listOf(mapOf("item_code" to it.code, "qty" to it.qty, "valuation_rate" to rate(if (it.orderPrice > 0) it.orderPrice else shop.costAt(it.code, it.at) ?: 0))),
            )
        },
        "Sales Invoice" to shop.sales.values.sortedBy { it.openedAt }.map { sale ->
            val (date, time) = dateTime(sale.closedAt ?: sale.openedAt)
            mapOf(
                "mii_id" to sale.id, "docstatus" to if (sale.isOpen) 0 else 1, "customer" to name(sale.customerId),
                "set_posting_time" to 1, "posting_date" to date, "posting_time" to time, "update_stock" to 1,
                "is_pos" to if (sale.isOpen || sale.isUnpaid) 0 else 1,
                "items" to sale.lines.map {
                    mapOf("item_code" to it.code, "item_name" to it.name, "uom" to it.uom, "qty" to it.qty, "rate" to rate(it.rate))
                },
                "payments" to if (sale.isOpen || sale.isUnpaid) emptyList<Any>()
                else sale.parts.map { mapOf("mode_of_payment" to shop.methodLabel(it.methodId), "amount" to rate(it.amount)) },
                "taxes" to sale.taxes.map { (tax, sum) ->
                    mapOf(
                        "charge_type" to "On Net Total", "description" to tax.name, "rate" to tax.rate / 100.0,
                        "included_in_print_rate" to if (tax.included) 1 else 0, "tax_amount" to rate(sum),
                    )
                },
                "grand_total" to rate(sale.total), "outstanding_amount" to rate(sale.due),
            )
        },
    )
}
