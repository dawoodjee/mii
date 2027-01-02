package mii

import kotlin.random.Random
import kotlin.test.*

class SyncTest {
    /** Stands in for the server: keeps the latest version of each record, and refuses one that started from an older version. */
    private class Server {
        val latest = mutableMapOf<Key, Remote>()
        val yours = mutableMapOf<Pair<String, Key>, String>()
        var seq = 0

        fun sync(phone: String, cursor: String, out: List<Outgoing>): Triple<Map<Key, String>, List<Remote>, String> {
            val accepted = mutableMapOf<Key, String>()
            for (o in out) if (latest[o.key]?.rev == o.rev) {
                latest[o.key] = Remote(o.key, "${++seq}", o.doc)
                yours[phone to o.key] = o.change
                accepted[o.key] = "$seq"
            }
            val news = latest.values.filter { it.rev.toInt() > cursor.toInt() && it.key !in accepted }.sortedBy { it.rev.toInt() }
            return Triple(accepted, news.map { it.copy(yours = yours[phone to it.key]) }, "$seq")
        }
    }

    private class Phone(val name: String, val server: Server, var shop: Shop) {
        var state = SyncState().noting(Shop(), shop)
        var late: List<Outgoing>? = null
        var n = 0
        val stamp get() = Stamp("$name${++n}", clock++, name)

        fun act(action: (Shop) -> Shop) {
            val next = action(shop)
            state = state.noting(shop, next)
            shop = next
        }

        /** [lost]: the server got it, but the phone never hears back. [during]: someone taps while the answer is on its way. */
        fun sync(limit: Int = 200, lost: Boolean = false, during: () -> Unit = {}) {
            val (ready, out) = prepare(shop, state, limit) { "$name-c${++n}" }
            state = ready
            val (accepted, news, cursor) = server.sync(name, state.cursor, out)
            during()
            if (lost) { late = out; return }
            val (s, st) = settle(shop, state, accepted, news, cursor) { "$name-x${++n}" }
            shop = s
            state = st
        }

        /** The network delivers an old request a second time. */
        fun repeatLate() { late?.let { server.sync(name, state.cursor, it) } }
    }

    companion object { var clock = 1L }

    private val menu = Shop(
        customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"), "m" to Customer("m", "Mary")),
        items = listOf("COKE" to 1500L, "NSH" to 4500L).associate { (c, p) -> c to Item(c, c, "All", "Nos", p) },
        methods = mapOf("c" to PayMethod("c", PayType.CASH), "a" to PayMethod("a", PayType.MOBILE, "Airtel", "", "0977")),
    )

    private fun phones(): Triple<Server, Phone, Phone> {
        val server = Server()
        val a = Phone("a", server, menu)
        val b = Phone("b", server, Shop(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"))))
        both(a, b)
        assertEquals(menu.items, b.shop.items)
        return Triple(server, a, b)
    }

    private fun both(a: Phone, b: Phone) {
        repeat(8) { a.sync(); b.sync() }
        assertEquals(0, waiting(a.shop, a.state).size + waiting(b.shop, b.state).size, "everything is sent")
    }

    /** Everything that left the kitchen is on exactly one sale, and both phones agree. */
    private fun check(a: Phone, b: Phone) {
        fun Shop.shared() = copy(customers = customers.mapValues { it.value.copy(lastUsed = 0) })
        // Records are compared one by one, so that a failure names the record and not two whole shops.
        for (id in a.shop.sales.keys + b.shop.sales.keys) assertEquals(a.shop.sales[id], b.shop.sales[id])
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
        assertEquals(listOf(3000L), a.shop.sold(0).paid.map { it.sale }.map { it.total })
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
        assertEquals("Cash", a.shop.sold(0).paid.map { it.sale }.single().let { b.shop.methodLabel(it) }, "the first to reach the server stands")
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
        assertTrue(server.latest.keys.none { it.kind == "sale" })
        assertTrue(a.state.pending.keys.none { it.kind == "sale" })
    }

    @Test fun theSameMethodFromTwoPhonesShowsOnce() {
        val (_, a, b) = phones()
        b.act { it.copy(methods = it.methods + ("other" to PayMethod("other", PayType.CASH))) }
        both(a, b)
        assertEquals(listOf("Cash", "Airtel 0977"), a.shop.activeMethods.map { it.label })
    }

    @Test fun aLostAnswerDoesNotCountASaleTwice() {
        val (_, a, b) = phones()
        a.sell("COKE", 1)
        both(a, b)
        a.sell("COKE", 2)
        a.sync(lost = true)
        a.sell("COKE", 1)
        b.sync()
        b.sell("COKE", 1)
        b.sync()
        both(a, b)
        check(a, b)
        assertEquals(5, a.shop.openSale("m")!!.lines.single().qty)
    }

    @Test fun aSaleRemovedWhileItsAnswerIsOnTheWayIsRemovedEverywhere() {
        val (_, a, b) = phones()
        a.sell("COKE", 1)
        a.sync(lost = true)
        a.sell("COKE", -1)
        both(a, b)
        check(a, b)
        assertTrue(b.shop.sales.isEmpty())
    }

    @Test fun leavingAndJoiningAgainDoublesNothing() {
        val (_, a, b) = phones()
        a.sell("COKE", 2)
        a.pay("c")
        a.sell("NSH", 1)
        both(a, b)
        b.state = SyncState()
        b.sell("NSH", 1)
        b.state = SyncState().noting(Shop(), b.shop)
        both(a, b)
        check(a, b)
        assertEquals(listOf(3000L to false, 9000L to true), a.shop.sales.values.map { it.total to it.isOpen })
    }

    @Test fun syncStateIsStoredWithTheShopAndReadBack() {
        val (_, a, _) = phones()
        val before = a.state
        a.sell("COKE", 1)
        val ready = prepare(a.shop, a.state, 1) { "c1" }.first
        val sql = syncChanges(before, ready) { "$it" }
        assertEquals(ready.pending.size, sql.count { it.table == "sync_pending" })
        val docs = ready.pending.values.flatMap { listOfNotNull(it.base, it.sent) }.associateBy { "$it" }
        val rows = sql.filter { it.table == "sync_pending" }.map { it.args }
        assertEquals(ready, syncFrom(rows, ready.revs.map { (k, v) -> listOf(k.kind, k.id, v) }, ready.cursor) { docs.getValue(it) })
        assertTrue(syncChanges(ready, ready) { "$it" }.isEmpty())
    }

    @Test fun aPhoneIsToldWhenAnotherTookTheMoneyFirst() {
        val (_, a, b) = phones()
        a.shop = a.shop.copy(methods = a.shop.methods + ("air" to PayMethod("air", PayType.MOBILE, "Airtel", "Mii", "0977")))
        val sale = Sale("s", "m", listOf(Line("COKE", "Coke", "Nos", 1500, 1)), 1, "Adam", 2, "c")
        val mine = a.shop.copy(sales = mapOf("s" to sale))
        val theirs = mine.copy(sales = mapOf("s" to sale.copy(methodId = "air")))
        assertEquals("air", mine.paidDifferentlyIn(theirs).single().methodId)
        assertEquals("Airtel", theirs.receiptLabel(theirs.sales.getValue("s")))
        assertTrue(mine.paidDifferentlyIn(mine).isEmpty())
        assertTrue(mine.paidDifferentlyIn(b.shop).isEmpty())
        assertTrue(b.shop.paidDifferentlyIn(mine).isEmpty())
    }

    @Test fun walkInsOnTwoPhonesDoNotMix() {
        val (_, a, b) = phones()
        a.sell("COKE", 1, WALK_IN)
        b.sell("NSH", 1, WALK_IN)
        both(a, b)
        assertEquals("COKE" to "NSH", a.shop.openSales.single().lines.single().code to b.shop.openSales.single().lines.single().code)
        a.act { it.pay(it.openSale(WALK_IN)!!.id, "c", clock++) }
        both(a, b)
        assertEquals(1500L, b.shop.sold(0).paid.map { it.sale }.single().total)
        assertEquals("NSH", b.shop.openSale(WALK_IN)!!.lines.single().code)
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
                val tap = { if (random.nextBoolean()) phone.sell(code, if (random.nextBoolean()) 1 else -1, who) }
                when (random.nextInt(13)) {
                    0, 1, 2 -> phone.sell(code, 1 + random.nextInt(2), who)
                    3, 4 -> phone.sell(code, -1, who)
                    5 -> if (open != null) phone.act { it.pay(open.id, if (random.nextBoolean()) "c" else "a", clock++) }
                    6 -> if (open != null && who == "m") phone.act { it.pay(open.id, UNPAID, clock++) }
                    7 -> if (closed != null) phone.act { if (closed.isUnpaid) it.settle(closed.id, "c", clock++) else it.reopen(closed.id) }
                    8 -> if (open != null && who == WALK_IN) phone.act { it.assign(open.id, "m") }
                    9 -> phone.sync(during = tap)
                    10 -> phone.sync(limit = 1 + random.nextInt(3), during = tap)
                    11 -> phone.sync(limit = 1 + random.nextInt(3), lost = true, during = tap)
                    12 -> phone.repeatLate()
                }
            }
            // An open walk-in sale lives on one phone, so close those before comparing.
            for (phone in listOf(a, b)) while (true) { val s = phone.shop.openSale(WALK_IN) ?: break; phone.act { it.pay(s.id, "c", clock++) } }
            both(a, b)
            for (phone in listOf(a, b)) while (true) { val s = phone.shop.openSale(WALK_IN) ?: break; phone.act { it.pay(s.id, "c", clock++) } }
            both(a, b)
            try { check(a, b) } catch (e: AssertionError) { throw AssertionError("seed $seed: ${e.message}", e) }
        }
    }

    /** What the server does when test data is deleted there. */
    private fun Server.delete(key: Key) {
        val old = latest.getValue(key).doc
        latest[key] = Remote(key, "${++seq}", old + ("deleted" to true) + if (key.kind == "sale") mapOf("lines" to emptyList<Doc>()) else emptyMap())
    }

    @Test
    fun deletedTestDataLeavesEveryPhone() {
        val server = Server()
        val a = Phone("a", server, menu)
        val b = Phone("b", server, Shop())
        a.act { it.change(WALK_IN, "COKE", 1, a.stamp) }
        val test = a.shop.openSale(WALK_IN)!!.id
        a.act { it.pay(test, "c", 100) }
        a.sync(); b.sync()
        for (key in listOf(Key("sale", test), Key("item", "COKE"), Key("item", "NSH"), Key("method", "c"), Key("customer", "m"))) server.delete(key)
        a.sync(); b.sync()
        for (phone in listOf(a, b)) {
            assertEquals(emptyMap(), phone.shop.sales)
            assertEquals(emptyMap(), phone.shop.items)
            assertEquals(setOf(WALK_IN), phone.shop.customers.keys)
            assertEquals(setOf("a"), phone.shop.methods.keys)
            assertEquals(emptyList(), waiting(phone.shop, phone.state))
        }
        // A phone that left with the old data and joins again does not bring it back.
        val again = Phone("c", server, menu)
        again.sync(); again.sync()
        assertEquals(emptyMap(), again.shop.items)
    }

    @Test
    fun aSaleThatWasPaidMeanwhileSurvivesADeletionWithWhatItNeeds() {
        val server = Server()
        val a = Phone("a", server, menu)
        val b = Phone("b", server, Shop())
        a.act { it.change("m", "COKE", 2, a.stamp) }
        val sale = a.shop.openSale("m")!!.id
        a.sync(); b.sync()
        b.act { it.pay(sale, "c", 200) }
        for (key in listOf(Key("item", "COKE"), Key("item", "NSH"), Key("customer", "m"), Key("method", "c"), Key("sale", sale))) server.delete(key)
        repeat(2) { b.sync(); a.sync() }
        for (phone in listOf(a, b)) {
            assertEquals(3000L, phone.shop.sales.getValue(sale).total)
            assertEquals(200L, phone.shop.sales.getValue(sale).paidAt)
            assertEquals(setOf("COKE"), phone.shop.items.keys)
            assertEquals("Mary", phone.shop.customers["m"]?.name)
            assertTrue("c" in phone.shop.methods)
        }
    }

    @Test fun taxesBarcodesAndShiftsReachTheOtherPhone() {
        val (_, a, b) = phones()
        a.act { it.saveTax(Tax("t", "VAT", 1600, included = false)).saveItem(it.items.getValue("COKE").copy(barcode = "123")).startShift(1000, a.stamp) }
        a.act { it.change("m", "COKE", 1, a.stamp) }
        both(a, b)
        assertEquals(1740, b.shop.openSale("m")!!.total)
        assertEquals("COKE", b.shop.scanned("123")!!.code)
        b.act { it.change("m", "COKE", 1, b.stamp) }
        a.act { it.change("m", "COKE", 1, a.stamp) }
        both(a, b)
        assertEquals(5220, a.shop.openSale("m")!!.total)
        a.act { s -> s.pay(s.openSale("m")!!.id, "c", clock++, "a").let { it.closeShift(it.openShift("a")!!.id, 6220, "", clock++) } }
        both(a, b)
        assertEquals(a.shop.shifts, b.shop.shifts)
        assertEquals(0, b.shop.shifts.values.single().difference)
        assertEquals("a", b.shop.sales.values.single().cashier)
    }

    @Test fun whatAnOlderPhoneLeavesOutOfAnItemIsKept() {
        val (server, a, b) = phones()
        a.act { it.saveItem(it.items.getValue("COKE").copy(barcode = "123")) }
        val key = Key("item", "COKE")
        val old = server.latest.getValue(key)
        server.latest[key] = old.copy(rev = "${++server.seq}", doc = old.doc - "tax" - "barcode" + ("price" to 1700L))
        both(a, b)
        assertEquals("123" to 1700L, b.shop.items.getValue("COKE").let { it.barcode to it.price })
    }

    /** A bill of 30.00 that Mary owes and both phones know. */
    private fun owed(a: Phone, b: Phone): String {
        a.act { it.change("m", "COKE", 2, a.stamp) }
        val id = a.shop.openSale("m")!!.id
        a.act { it.pay(id, UNPAID, clock++) }
        both(a, b)
        return id
    }

    private fun Phone.take(id: String, amount: Money, method: String = "c") = act { it.settle(id, listOf(Payment(method, amount)), clock++, name, "$name-pay-${clock++}") }

    @Test fun partsThatTwoPhonesTookAddUpAndNeverCountTwice() {
        val (_, a, b) = phones()
        val id = owed(a, b)
        a.take(id, 1000)
        b.take(id, 500, "a")
        b.sync(lost = true)
        b.sync()
        b.repeatLate()
        both(a, b)
        check(a, b)
        assertEquals(listOf(1500L, 1500L, 2L), a.shop.sales.getValue(id).let { listOf(it.received, it.due, it.installments.size.toLong()) })
        a.take(id, 1500)
        both(a, b)
        assertFalse(b.shop.sales.getValue(id).isUnpaid)
        assertEquals(3000, b.shop.sold(0).paidTotal)
        // A mistake that is taken back here stays so, also when the other phone took more meanwhile.
        val first = a.shop.sales.getValue(id).installments.first().id
        a.act { s -> s.cancelInstallments(id) { it.id == first } }
        both(a, b)
        assertEquals(1000, b.shop.sales.getValue(id).due)
    }

    @Test fun whenTwoPhonesTakeTheWholeBillItShowsAsTooMuch() {
        val (_, a, b) = phones()
        val id = owed(a, b)
        a.take(id, 3000)
        b.take(id, 3000, "a")
        both(a, b)
        check(a, b)
        assertEquals(listOf(3000L, 6000L, 0L), a.shop.sales.getValue(id).let { listOf(it.over, it.received, it.due) })
        assertEquals(6000, a.shop.sold(0).paidTotal, "Both drawers have the money")
    }

    @Test fun moneyThatAnOlderVersionTookCountsNextToAPart() {
        val (_, a, b) = phones()
        val id = owed(a, b)
        a.take(id, 1000)
        // Before 0.19, a bill was paid as a whole, without installments.
        b.act { s -> s.copy(sales = s.sales + (id to s.sales.getValue(id).copy(methodId = "a", settledAt = clock++, cashier = "b"))) }
        both(a, b)
        check(a, b)
        assertEquals(listOf(4000L, 1000L), a.shop.sales.getValue(id).let { listOf(it.received, it.over) })
    }

    @Test fun anItemAddedToABillWhileAPartIsPaidStaysOnIt() {
        val (_, a, b) = phones()
        val id = owed(a, b)
        a.take(id, 1000)
        b.act { s -> s.editBill(id, s.sales.getValue(id).lines + Line("NSH", "NSH", "Nos", 4500, 1), b.stamp) }
        both(a, b)
        check(a, b)
        assertEquals(listOf(7500L, 6500L), a.shop.sales.getValue(id).let { listOf(it.total, it.due) })
        assertEquals(1, a.shop.sales.size)
    }

    @Test fun countsAndSupplierPaymentsAreJoined() {
        val (_, a, b) = phones()
        val now = clock++
        a.act { it.buy("Metro", "", listOf(PurchaseLine("COKE", "COKE", "Nos", 10, 900)), UNPAID, a.stamp).saveCount(Count("C", "a", now), now) }
        both(a, b)
        val bought = a.shop.purchases.keys.single()
        a.act { it.payPurchase(bought, "c", a.stamp, 2000).let { s -> s.saveCount(s.counts.getValue("C").copy(lines = listOf(Counted("COKE", 8, clock))), clock) } }
        b.act { it.payPurchase(bought, "a", b.stamp, 3000).let { s -> s.saveCount(s.counts.getValue("C").copy(lines = listOf(Counted("NSH", 2, clock))), clock) } }
        both(a, b)
        assertEquals(a.shop, b.shop)
        assertEquals(4000, a.shop.leftOf(a.shop.purchases.getValue(bought)))
        assertEquals(setOf("COKE", "NSH"), b.shop.counts.getValue("C").lines.map { it.code }.toSet())
        // Both approve it without a connection: it is one count.
        a.act { it.approveCount("C", "a", clock++) }
        b.act { it.approveCount("C", "b", clock++) }
        both(a, b)
        assertEquals(a.shop, b.shop)
        assertEquals(2, a.shop.openings.size)
        // A sale that was made before the count, and only arrives now, does not change what was counted.
        val before = b.shop.stock()
        a.act { it.copy(moves = it.moves + ("late" to Move("late", "COKE", -1, now))) }
        both(a, b)
        assertEquals(before, b.shop.stock())
    }
}
