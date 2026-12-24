package mii

/** One SQL statement with its values. [table] is only for reading and testing. */
data class Sql(val table: String, val text: String, val args: List<Any?> = emptyList())

val SCHEMA = listOf(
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
    "PRAGMA user_version = 1",
).map { Sql("schema", it) }

/** The tables that hold the shop, in the order [shopFrom] expects them. */
val SHOP_TABLES = listOf("customer", "item", "sale", "sale_item", "stock_opening", "stock_move")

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
    diff(old.customers, new.customers, drop("customer")) { listOf(insert("customer", it.id, it.name, it.lastUsed)) }
    diff(old.items, new.items, drop("item", "item_code")) {
        listOf(insert("item", it.code, it.name, it.group, it.uom, it.price, it.image, if (it.disabled) 1 else 0))
    }
    val dropLines = drop("sale_item", "sale")
    diff(old.sales, new.sales, { drop("sale")(it) + dropLines(it) }) { sale ->
        listOf(insert("sale", sale.id, sale.customerId, sale.openedAt, sale.closedAt, sale.owner)) + dropLines(sale.id) +
            sale.lines.mapIndexed { i, l -> insert("sale_item", sale.id, i, l.code, l.name, l.uom, l.rate, l.qty) }
    }
    diff(old.openings, new.openings, drop("stock_opening")) {
        listOf(insert("stock_opening", it.id, it.code, it.qty, it.orderPrice, it.sellingPrice, it.at, it.owner))
    }
    diff(old.moves, new.moves, drop("stock_move")) { listOf(insert("stock_move", it.id, it.code, it.qty, it.at)) }
}

/** Rebuilds the shop from the rows of [SHOP_TABLES]. Values arrive as String, Number or null. */
fun shopFrom(tables: List<List<List<Any?>>>): Shop {
    fun Any?.s() = this as String
    fun Any?.l() = (this as Number).toLong()
    fun Any?.i() = (this as Number).toInt()
    val (customers, items, sales, lines, openings) = tables
    val linesBySale = lines.sortedBy { it[1].i() }.groupBy({ it[0].s() }) {
        Line(it[2].s(), it[3].s(), it[4].s(), it[5].l(), it[6].i())
    }
    return Shop(
        customers.map { Customer(it[0].s(), it[1].s(), it[2].l()) }.associateBy { it.id },
        items.map { Item(it[0].s(), it[1].s(), it[2].s(), it[3].s(), it[4].l(), it[5].s(), it[6].i() == 1) }.associateBy { it.code },
        sales.map { Sale(it[0].s(), it[1].s(), linesBySale[it[0].s()].orEmpty(), it[2].l(), it[4].s(), it[3]?.l()) }.associateBy { it.id },
        openings.map { Opening(it[0].s(), it[1].s(), it[2].i(), it[3].l(), it[4].l(), it[5].l(), it[6].s()) }.associateBy { it.id },
        tables[5].map { Move(it[0].s(), it[1].s(), it[2].i(), it[3].l()) }.associateBy { it.id },
    )
}

/** The shop as ERPNext documents, keyed by doctype. [dateTime] turns a time into ERPNext's date and time. */
fun erpnextDocs(shop: Shop, dateTime: (Long) -> Pair<String, String>): Map<String, List<Map<String, Any?>>> {
    fun rate(m: Money) = m / 100.0
    fun name(id: String) = shop.customers[id]?.name ?: id
    return mapOf(
        "Customer" to shop.customers.values.map { mapOf("customer_name" to it.name, "customer_type" to "Individual") },
        "Item" to shop.items.values.map {
            mapOf(
                "item_code" to it.code, "item_name" to it.name, "item_group" to it.group, "stock_uom" to it.uom,
                "standard_rate" to rate(it.price), "disabled" to if (it.disabled) 1 else 0,
            )
        },
        "Stock Reconciliation" to shop.openings.values.sortedBy { it.at }.map {
            val (date, time) = dateTime(it.at)
            mapOf(
                "purpose" to "Opening Stock", "set_posting_time" to 1, "posting_date" to date, "posting_time" to time,
                "items" to listOf(mapOf("item_code" to it.code, "qty" to it.qty, "valuation_rate" to rate(it.orderPrice))),
            )
        },
        "Sales Invoice" to shop.sales.values.sortedBy { it.openedAt }.map { sale ->
            val (date, time) = dateTime(sale.closedAt ?: sale.openedAt)
            mapOf(
                "mii_id" to sale.id, "docstatus" to if (sale.isOpen) 0 else 1, "customer" to name(sale.customerId),
                "set_posting_time" to 1, "posting_date" to date, "posting_time" to time, "update_stock" to 1,
                "is_pos" to if (sale.isOpen) 0 else 1,
                "items" to sale.lines.map {
                    mapOf("item_code" to it.code, "item_name" to it.name, "uom" to it.uom, "qty" to it.qty, "rate" to rate(it.rate))
                },
                "payments" to if (sale.isOpen) emptyList<Any>()
                else listOf(mapOf("mode_of_payment" to "Cash", "amount" to rate(sale.total))),
                "grand_total" to rate(sale.total),
            )
        },
    )
}
