package mii

import kotlin.test.*

/** Stock counts, losses and returns, what suppliers are owed, and bills that are paid in parts. */
class ControlTest {
    private var n = 0
    private fun at(time: Long, user: String = "Adam") = Stamp("id${++n}", time, user)
    private val shop = Shop()
        .addCustomer("Mary", Stamp("m", 0, "Adam"), "+260 977 123456", "mary@example.com")
        .copy(items = listOf(Item("COKE", "Coke", "Drinks", "Nos", 1500), Item("NSH", "Nshima", "Food", "Plate", 4500)).associateBy { it.code })
        .saveMethod(PayMethod("c", PayType.CASH)).saveMethod(PayMethod("a", PayType.MOBILE, "Airtel", "Mii Ltd", "0977"))
        .let { it.copy(customers = it.customers + (WALK_IN to Customer(WALK_IN, "Walk-in"))) }
    private val day = { _: Long -> "2026-12-25" to "10:00:00" }

    private fun stored(shop: Shop): Shop {
        val rows = SHOP_TABLES.associateWith { mutableListOf<List<Any?>>() }
        for (sql in changes(Shop(), shop)) if (sql.text.startsWith("INSERT")) rows.getValue(sql.table) += sql.args
        return shopFrom(SHOP_TABLES.map { rows.getValue(it) })
    }

    private fun Shop.has(code: String = "COKE", until: Long = Long.MAX_VALUE) = stock(until).first { it.item.code == code }.balance
    private fun Shop.move(time: Long, qty: Int, id: String = "mv${++n}") = copy(moves = moves + (id to Move(id, "COKE", qty, time)))
    private fun Shop.count(id: String, time: Long, vararg lines: Pair<String, Int>, now: Long = 1_000) =
        saveCount(Count(id, "Mary", now, time, lines.map { (code, qty) -> Counted(code, qty, now) }), now).approveCount(id, "Adam", now)
    private fun Shop.owes(time: Long, qty: Int = 2): Shop = change("m", "COKE", qty, at(time)).let { it.pay(it.openSale("m")!!.id, UNPAID, time) }
    private val Shop.bill get() = sales.values.single()

    @BeforeTest fun kwacha() { currency = "ZMW" }

    // Counting

    @Test fun aCountForAPastMomentLetsWhatCameLaterCount() {
        val before = shop.move(10, 20).move(20, -3).move(30, -4)
        assertEquals(13, before.has())
        val draft = before.saveCount(Count("C", "Mary", 50, 25, listOf(Counted("COKE", 15, 50), Counted("NSH", 0, 50))), 50)
        assertEquals(13, draft.has(), "Nothing changes before it is approved")
        val v = draft.variances(draft.counts.getValue("C")).first()
        assertEquals(listOf(17, 15, -2, 13, 11), listOf(v.expected, v.counted, v.difference, v.before, v.after))
        val s = draft.approveCount("C", "Adam", 60)
        assertEquals(11, s.has())
        assertEquals(0, s.has("NSH"), "Zero is a count too")
        assertEquals(1500, s.items.getValue("COKE").price)
        assertEquals(listOf(17, 15, 13, 11), s.variances(s.counts.getValue("C")).first().let { listOf(it.expected, it.counted, it.before, it.after) }, "It says the same afterwards")
        // A sale from before the count that another phone only sends now is in what was counted. A later one is not.
        assertEquals(11, s.move(24, -5).has())
        assertEquals(6, s.move(26, -5).has())
        assertEquals(s, stored(s))
        assertEquals(listOf("Adam", 60L, "Mary"), s.counts.getValue("C").let { listOf(it.decidedBy, it.decidedAt, it.owner) })
        assertEquals(before.has(), s.cancelCount("C", "Adam", 70).has())
        assertFailsWith<IllegalArgumentException> { s.approveCount("C", "Adam", 61) }
        assertFailsWith<IllegalArgumentException> { before.saveCount(Count("D", "Mary", 50, 51), 50) }
    }

    @Test fun theLastCountOfAnItemStandsWhateverTheOrderTheyWereEntered() {
        val base = shop.move(10, 20).move(40, -1)
        val s = base.count("LATE", 30, "COKE" to 9)
        // Counted for an earlier moment but entered later: the count after it stands.
        assertEquals(8, s.count("EARLY", 20, "COKE" to 50, now = 2_000).has())
        assertEquals(50, s.count("EARLY", 20, "COKE" to 50, now = 2_000).has(until = 25))
        // For the same moment, the one that was entered last.
        val twice = s.count("AGAIN", 30, "COKE" to 7, now = 2_000)
        assertEquals(6, twice.has())
        assertEquals(6, base.count("AGAIN", 30, "COKE" to 7, now = 2_000).count("LATE", 30, "COKE" to 9).has())
        assertEquals(8, twice.cancelCount("AGAIN", "Adam", 3_000).has())
        // A count of other items leaves this one alone.
        assertEquals(8, s.count("OTHER", 50, "NSH" to 3).has())
    }

    @Test fun aPurchaseFromBeforeACountCanBeCancelledWithoutChangingWhatWasCounted() {
        var s = shop.buy("Shoprite", "", listOf(PurchaseLine("COKE", "Coke", "Nos", 10, 900)), "c", at(10)).count("C", 20, "COKE" to 8)
        val late = s.buy("Shoprite", "", listOf(PurchaseLine("COKE", "Coke", "Nos", 5, 900)), "c", at(30))
        s = late.cancelPurchase(late.purchases.values.first { it.at == 10L }.id)
        assertEquals(13, s.has())
        assertEquals(8, s.cancelPurchase(s.purchases.values.first { it.at == 30L }.id).has())
    }

    @Test fun aMomentInThePastIsTheEndOfItsMinute() {
        fun start(at: Long, days: Int) = (at / 86_400_000 + days) * 86_400_000
        fun text(at: Long): Pair<String, String> {
            val d = (at / 86_400_000).toInt() + 1
            fun two(n: Long) = n.toString().padStart(2, '0')
            return "2026-12-${two(d.toLong())}" to "${two(at / 3_600_000 % 24)}:${two(at / 60_000 % 60)}:00"
        }
        val now = 9 * 86_400_000L + 3_600_000 + 5
        assertEquals(now, momentOf("2026-12-10", "01:00", now, ::start, ::text))
        assertEquals(9 * 86_400_000L - 1, momentOf("2026-12-09", "23:59", now, ::start, ::text))
        for (bad in listOf("2026-12-9" to "23:59", "2026-12-09" to "24:00", "2026-13-09" to "10:00", "" to "")) assertNull(momentOf(bad.first, bad.second, now, ::start, ::text))
    }

    // Losses, returns and low stock

    @Test fun lostAndReturnedStockLeavesAndCanComeBack() {
        var s = shop.buy("Shoprite", "", listOf(PurchaseLine("COKE", "Coke", "Nos", 10, 900)), UNPAID, at(10))
        val purchase = s.purchases.keys.single()
        s = s.lose("COKE", 2, "Expired", "", at(20)).returnGoods(purchase, listOf(PurchaseLine("COKE", "Coke", "Nos", 3, 900)), UNPAID, at(30)).change(WALK_IN, "COKE", 1, at(40))
        assertEquals(4, s.has())
        assertEquals(1800, s.losses.values.single().value)
        assertEquals(6300, s.supplierAccount("shoprite").owed)
        assertEquals(listOf("Sold" to 4, "Returned to Shoprite" to 5, "Expired" to 8, "Bought, Shoprite" to 10), s.historyOf("COKE") { "day" }.map { it.what to it.balance })
        assertEquals(8, s.has(until = 25))
        assertEquals(3600, s.stockValue())
        assertEquals(s, stored(s))
        assertFailsWith<IllegalArgumentException> { s.returnGoods(purchase, listOf(PurchaseLine("COKE", "Coke", "Nos", 8, 900)), UNPAID, at(50)) }
        assertFailsWith<IllegalArgumentException> { s.cancelPurchase(purchase) }
        s = s.cancelLoss(s.losses.keys.single()).cancelReturn(s.returns.keys.single())
        assertEquals(9, s.has())
        assertEquals(9000, s.supplierAccount("Shoprite").owed)
        s = s.saveLow("COKE", 9, 24)
        assertEquals(listOf(24), s.lowStock().map { it.qty })
        assertContains(shoppingList(s.lowStock(), "Mii"), "24 × Coke")
        assertEquals(emptyList(), s.saveLow("COKE", 8, 0).lowStock())
    }

    // Suppliers

    @Test fun aSupplierIsPaidInPartsAndTheDrawerKnows() {
        var s = shop.startShift(10_000, at(1))
        val line = PurchaseLine("COKE", "Coke", "Nos", 10, 900)
        s = s.buy("Shoprite", "1", listOf(line), UNPAID, at(10)).buy("shoprite ", "2", listOf(line.copy(cost = 800)), UNPAID, at(20)).buy("Metro", "", listOf(line.copy(cost = 700)), "a", at(21))
        assertEquals(listOf("Shoprite" to 17_000L, "Metro" to 0L), s.supplierAccounts().map { it.name to it.owed })
        s = s.paySupplier("Shoprite", 9_500, "c", Stamp("pay", 30, "Adam"))
        assertEquals(listOf("2" to 7_500L), s.supplierAccount("Shoprite").left.map { it.first.reference to it.second })
        assertEquals(500, s.expectedCash(s.openShift("Adam")!!))
        assertEquals(listOf("Stock bought" to 16_500L), s.spending(Span(Period.ALL, 0, 100, "", "")))
        assertFailsWith<IllegalArgumentException> { s.paySupplier("Shoprite", 7_501, "c", at(31)) }
        assertEquals("Last 7 at Metro", s.offerText("COKE").replace("K", ""))
        assertEquals(listOf("Metro", "Shoprite"), s.offersOf("COKE").map { it.supplier })
        assertEquals(s, stored(s))
        assertEquals(17_000, s.cancelSupplierPayment("pay").supplierAccount("Shoprite").owed)
        val named = s.saveSupplier("Shoprite", Supplier("s1", "Shoprite Kitwe", "0977", "", ""))
        assertEquals(7_500, named.supplierAccount("Shoprite Kitwe").owed)
        assertFailsWith<IllegalArgumentException> { named.saveSupplier("", Supplier("s2", "metro")) }
        val photo = named.attach(named.purchases.keys.first(), "data:image/jpeg;base64,AAAA", at(40))
        assertEquals(photo, stored(photo))
        assertEquals(1, photo.photosOf(named.purchases.keys.first()).size)
    }

    // Bills paid in parts

    @Test fun aBillPaidInPartsStaysOwedUntilTheLastOne() {
        var s = shop.startShift(0, at(1)).owes(100)
        val id = s.bill.id
        s = s.settle(id, listOf(Payment("c", 1000)), 200, "Adam", "p1")
        assertEquals(listOf(true, 2000L, 1000L), s.bill.let { listOf(it.isUnpaid, it.due, it.received) })
        // The money counts on its day, and what is left on the day of the bill.
        assertEquals(listOf(0L, 2000L), s.sold(100, 200).let { listOf(it.paidTotal, it.unpaidTotal) })
        assertEquals(listOf(1000L, 0L), s.sold(200, 300).let { listOf(it.paidTotal, it.unpaidTotal) })
        assertEquals(1, s.sold(0).sales.size, "What was sold counts once")
        assertEquals(listOf(1, 0), s.sold(0).let { listOf(it.count, it.paidCount) })
        assertEquals(1000, s.cashIn(s.openShift("Adam")!!))
        val bill = s.bill(s.bill, "Mii", day)
        assertEquals(bill, billFrom(bill.toDoc()))
        assertEquals(listOf(1000L, 2000L, "Partly paid"), listOf(bill.paid, bill.due, bill.status))
        assertContains(bill.message(null, "", null), "To pay: K20")
        assertFalse("977" in bill.toDoc().toString() || "example.com" in bill.toDoc().toString(), "No contact data behind a link")
        assertEquals(2000, s.statements().single().total)
        assertFailsWith<IllegalArgumentException> { s.settle(id, listOf(Payment("c", 2001)), 300) }
        assertFailsWith<IllegalArgumentException> { s.settle(id, listOf(Payment("c", 0)), 300) }
        assertFailsWith<IllegalArgumentException> { s.editBill(id, listOf(Line("COKE", "Coke", "Nos", 500, 1)), at(300)) }
        val paid = s.settle(id, listOf(Payment("a", 2000)), 400, "Jane", "p2")
        assertEquals(listOf(false, 0L, 400L, "Airtel 0977 + Cash"), paid.bill.let { listOf(it.isUnpaid, it.due, it.paidAt, paid.methodLabel(it).split(" + ").sorted().joinToString(" + ")) })
        assertEquals(3000, paid.bill.parts.sumOf { it.amount }, "Older versions of the app see a sale that was paid in full")
        assertEquals(paid, stored(paid))
        assertEquals(listOf(3000L to 3000L, -1000L to 2000L, -2000L to 0L), paid.account("m").lines.map { it.amount to it.balance })
        assertEquals(2000, paid.account("m", 300).balance)
        assertEquals(listOf(2000L), paid.owedOn(300).map { it.balance })
        assertEquals(s.bill.due, paid.undoPayment("p2").bill.due)
        assertEquals(s.sales.values.single().total, paid.unsettle(id).bill.due)
        assertEquals(listOf(400L, 200L), paid.paymentsOf("m").map { it.at })
    }

    @Test fun onePaymentCoversTheOldestBillsAndCreditHasALimit() {
        var s = shop.owes(100).owes(200).saveCredit("m", 7000, 1)
        assertNull(s.overLimit("m", 1000))
        assertContains(s.overLimit("m", 1001)!!, "K70")
        val now = 100 + 86_400_000L + 1
        assertEquals(3000, s.overdue(s.statements().single(), now))
        s = s.payBills("m", 4000, "c", Stamp("all", 300, "Adam"))
        assertEquals(listOf(0L, 2000L), s.sales.values.sortedBy { it.closedAt }.map { it.due })
        assertEquals(6000, s.undoPayment("all").owedBy("m"))
        assertFailsWith<IllegalArgumentException> { s.payBills("m", 2001, "c", at(301)) }
        assertEquals(s, stored(s))
        // A part at the till, the rest later.
        val part = shop.change("m", "COKE", 2, at(1)).let { it.payPart(it.openSale("m")!!.id, listOf(Payment("a", 500)), 5, "Adam", "now") }
        assertEquals(2500, part.bill.due)
    }

    @Test fun contactsCanBeAddedWithTheNameOrLeftOut() {
        assertEquals(listOf("+260 977 123456", "mary@example.com"), shop.customers.getValue("m").let { listOf(it.phone, it.email) })
        assertEquals("", shop.addCustomer("John", at(1)).customers.values.first { it.name == "John" }.phone)
        assertFailsWith<IllegalArgumentException> { shop.addCustomer("John", at(1), "12") }
        assertEquals(listOf("Mary"), shop.customersLike("0977").ifEmpty { shop.customersLike("977") }.map { it.name })
    }
}
