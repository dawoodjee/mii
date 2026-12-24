package mii

import kotlin.random.Random
import kotlin.test.*

class SyncTest {
    /** Stands in for the server: keeps the latest version of each record, and refuses one that started from an older version. */
    private class Server {
        val log = mutableListOf<Remote>()
        val latest = mutableMapOf<Key, Remote>()
        fun push(key: Key, from: String?, doc: Doc): Remote? {
            if (latest[key]?.rev != from) return null
            return Remote(key, "${log.size + 1}", doc).also { log += it; latest[key] = it }
        }
    }

    private class Phone(val name: String, val server: Server, var shop: Shop) {
        var pending = mapOf<Key, Pending>()
        val revs = mutableMapOf<Key, String>()
        var cursor = 0
        var n = 0
        val stamp get() = Stamp("$name${++n}", clock++, name)

        fun act(action: (Shop) -> Shop) {
            val next = action(shop)
            for (p in changedRecords(shop, next)) if (p.key !in pending) pending = pending + (p.key to p)
            shop = next
        }

        fun joinTeam() { pending = changedRecords(Shop(), shop).associateBy { it.key } }

        fun pull() {
            val news = server.log.drop(cursor).associateBy { it.key }.values.filter { revs[it.key] != it.rev }
            cursor = server.log.size
            receive(shop, pending, news) { "$name-x${++n}" }.let { shop = it.shop; pending = it.pending }
            for (r in news) revs[r.key] = r.rev
        }

        /** Sends a few records, so that the other phone can come in between. */
        fun push(count: Int = Int.MAX_VALUE) {
            for (p in pending.values.take(count)) {
                val doc = outgoing(shop, p)
                if (doc != null) revs[p.key] = (server.push(p.key, revs[p.key], doc) ?: continue).rev
                pending = pending - p.key
            }
        }

        fun sync() { while (true) { pull(); push(); if (pending.isEmpty() && cursor == server.log.size) return } }
    }

    companion object { var clock = 1L }

    private val menu = Shop(
        customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"), "m" to Customer("m", "Mary")),
        items = listOf("COKE" to 1500L, "NSH" to 4500L).associate { (c, p) -> c to Item(c, c, "All", "Nos", p) },
        methods = mapOf("c" to PayMethod("c", PayType.CASH), "a" to PayMethod("a", PayType.MOBILE, "Airtel", "", "0977")),
    )

    private fun phones(): Triple<Server, Phone, Phone> {
        val server = Server()
        val a = Phone("a", server, menu).also { it.joinTeam() }
        val b = Phone("b", server, Shop(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in")))).also { it.joinTeam() }
        both(a, b)
        assertEquals(menu.items, b.shop.items)
        return Triple(server, a, b)
    }

    private fun both(a: Phone, b: Phone) { repeat(3) { a.sync(); b.sync() } }

    /** Everything that left the kitchen is on exactly one sale, and both phones agree. */
    private fun check(a: Phone, b: Phone) {
        fun Shop.shared() = copy(customers = customers.mapValues { it.value.copy(lastUsed = 0) })
        assertEquals(a.shop.shared(), b.shop.shared())
        for (code in listOf("COKE", "NSH")) {
            val onSales = a.shop.sales.values.flatMap { it.lines }.filter { it.code == code }.sumOf { it.qty }
            assertEquals(onSales, -a.shop.moves.values.filter { it.code == code }.sumOf { it.qty }, code)
        }
    }

    private fun Phone.sell(code: String, delta: Int, customer: String = "m") = act { it.change(customer, code, delta, stamp) }
    private fun Phone.pay(method: String) = act { it.pay(it.openSale("m")!!.id, method, clock++) }

    @Test fun bothPhonesCanAddToOneOpenSale() {
        val (_, a, b) = phones()
        a.sell("COKE", 1)
        both(a, b)
        a.sell("COKE", 2)
        b.sell("COKE", 1); b.sell("NSH", 1)
        both(a, b)
        check(a, b)
        assertEquals(mapOf("COKE" to 4, "NSH" to 1), b.shop.openSales.single().lines.associate { it.code to it.qty })
    }

    @Test fun aPaidSaleKeepsWhatWasPaidAndTheRestIsOwed() {
        val (_, a, b) = phones()
        a.sell("COKE", 2)
        both(a, b)
        a.pay("c")
        b.sell("NSH", 1)
        both(a, b)
        check(a, b)
        assertEquals(listOf(3000L), a.shop.paidSince(0).map { it.total })
        assertEquals(listOf("NSH"), a.shop.openSale("m")!!.lines.map { it.code })
    }

    @Test fun aSalePaidOnBothPhonesCountsOnce() {
        val (_, a, b) = phones()
        a.sell("COKE", 2)
        both(a, b)
        a.pay("c")
        b.pay("a")
        both(a, b)
        check(a, b)
        assertEquals("Cash", a.shop.paidSince(0).single().let { b.shop.methodLabel(it) }, "the first to reach the server stands")
    }

    @Test fun removingTheSameItemTwiceReturnsItToStockOnce() {
        val (_, a, b) = phones()
        a.sell("COKE", 2)
        both(a, b)
        a.sell("COKE", -2)
        b.sell("COKE", -2)
        both(a, b)
        check(a, b)
        assertTrue(a.shop.sales.isEmpty())
    }

    @Test fun differentFieldsOfAnItemAreBothKept() {
        val (_, a, b) = phones()
        a.act { it.saveItem(it.items.getValue("COKE").copy(price = 1800)) }
        b.act { it.saveItem(it.items.getValue("COKE").copy(name = "Coke 500ml")) }
        both(a, b)
        check(a, b)
        assertEquals(1800L to "Coke 500ml", a.shop.items.getValue("COKE").let { it.price to it.name })
    }

    @Test fun aSaleMadeAndRemovedOfflineIsNeverSent() {
        val (server, a, _) = phones()
        a.sell("COKE", 1); a.sell("COKE", -1)
        a.sync()
        assertTrue(server.log.none { it.key.kind == "sale" })
    }

    @Test fun theSameMethodFromTwoPhonesShowsOnce() {
        val (_, a, b) = phones()
        b.act { it.copy(methods = it.methods + ("other" to PayMethod("other", PayType.CASH))) }
        both(a, b)
        assertEquals(listOf("Cash", "Airtel 0977"), a.shop.activeMethods.map { it.label })
    }

    /** Hundreds of random days with two phones that lose and regain their connection at any moment. */
    @Test fun noOrderOfEventsLosesOrDoublesAnything() {
        repeat(400) { seed ->
            val random = Random(seed)
            val (_, a, b) = phones()
            repeat(40) {
                val phone = if (random.nextBoolean()) a else b
                val code = if (random.nextBoolean()) "COKE" else "NSH"
                val who = if (random.nextInt(3) == 0) WALK_IN else "m"
                val open = phone.shop.openSale(who)
                val closed = phone.shop.sales.values.filter { !it.isOpen }.randomOrNull(random)
                when (random.nextInt(12)) {
                    0, 1, 2 -> phone.sell(code, 1 + random.nextInt(2), who)
                    3, 4 -> phone.sell(code, -1, who)
                    5 -> if (open != null) phone.act { it.pay(open.id, if (random.nextBoolean()) "c" else "a", clock++) }
                    6 -> if (open != null && who == "m") phone.act { it.pay(open.id, UNPAID, clock++) }
                    7 -> if (closed != null) phone.act { if (closed.isUnpaid) it.settle(closed.id, "c", clock++) else it.reopen(closed.id) }
                    8 -> if (open != null) phone.act { it.assign(open.id, if (who == "m") WALK_IN else "m") }
                    9 -> phone.pull()
                    10 -> phone.push(1 + random.nextInt(3))
                    11 -> phone.sync()
                }
            }
            both(a, b)
            try { check(a, b) } catch (e: AssertionError) { throw AssertionError("seed $seed: ${e.message}", e) }
        }
    }
}
