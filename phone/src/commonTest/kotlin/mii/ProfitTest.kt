package mii

import kotlin.test.*

/** What was earned, what the stock is worth, and the cash in the drawer. */
class ProfitTest {
    private var n = 0
    private fun at(time: Long, user: String = "Adam") = Stamp("id${++n}", time, user)
    private val shop = Shop(
        customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"), "m" to Customer("m", "Mary")),
        items = listOf(Item("COKE", "Coke", "Drinks", "Nos", 1500), Item("NSH", "Nshima", "Food", "Plate", 4500)).associateBy { it.code },
    ).saveMethod(PayMethod("c", PayType.CASH)).saveMethod(PayMethod("a", PayType.MOBILE, "Airtel", "Mii Ltd", "0977"))
    private val all = Span(Period.ALL, 0, 100_000, "All", "all")
    private val day = { _: Long -> "2026-12-25" to "10:00:00" }

    private fun Shop.bought(time: Long, qty: Int, cost: Money, how: String = "a") = buy("Shoprite", "", listOf(PurchaseLine("COKE", "Coke", "Nos", qty, cost)), how, at(time))
    private fun Shop.sell(time: Long, qty: Int, code: String = "COKE", how: String = "c") = change("m", code, qty, at(time)).let { it.pay(it.openSale("m")!!.id, how, time, "Adam") }
    private fun Shop.earned(from: Long = 0, until: Long = 100_000) = profit(from, until)
    private fun Shop.count(time: Long, qty: Int, now: Long) = "C${++n}".let { id -> saveCount(Count(id, "Mary", now, time, listOf(Counted("COKE", qty, now))), now).approveCount(id, "Adam", now) }

    @BeforeTest fun kwacha() { currency = "ZMW" }

    @Test fun aSaleCostsTheAverageOfThatMomentAndLaterPricesLeaveItAlone() {
        var s = shop.bought(10, 10, 900).sell(20, 4) // 4 at 9.00; 6 left
        assertEquals(listOf(6000L, 3600L, 2400L), s.earned().let { listOf(it.sales, it.cost, it.gross) })
        assertEquals("40%", s.earned().margin)
        s = s.bought(30, 6, 1200).sell(40, 2) // (6 × 9 + 6 × 12) / 12 = 10.50
        assertEquals(3600 + 2100, s.earned().cost)
        assertEquals(3600, s.earned(until = 30).cost, "A later purchase leaves the earlier sale alone")
        assertEquals(10_500, s.stockValue())
        assertEquals(5400, s.stockValue(until = 25))
        // What goes back takes its own price with it: (10 × 10.50 - 6 × 12) / 4 = 8.25
        val late = s.purchases.values.first { it.at == 30L }
        val back = s.returnGoods(late.id, late.lines, "c", at(50))
        assertEquals(825, back.unitCost("COKE"))
        assertEquals(1050, back.cancelReturn(back.returns.keys.single()).unitCost("COKE"))
        // A purchase that never was is corrected in old reports as well.
        assertEquals(3600 + 1800, s.cancelPurchase(late.id).earned().cost)
    }

    @Test fun anUnknownCostIsSaidAndNotGuessed() {
        val s = shop.sell(10, 2).bought(20, 10, 900).sell(30, 1).sell(31, 1, "NSH")
        val p = s.earned()
        assertEquals(listOf("Nshima" to 1, "Coke" to 2), p.missing.map { it.name to it.qty })
        assertEquals(listOf(9000L, 1500L, 900L, 600L), listOf(p.sales, p.knownSales, p.cost, p.gross), "The profit is only over what has a cost")
        assertNull(shop.sell(10, 2).earned().margin)
        assertEquals(listOf(6300L), s.worth().map { it.value }, "10 less the 3 that were sold")
        val counted = shop.setOpening("NSH", 5, 0, 4500, at(5))
        assertEquals(listOf<Money?>(null), counted.worth().map { it.value })
        assertEquals(0, counted.stockValue())
        assertEquals(12_500, counted.setOpening("NSH", 5, 2500, 4500, at(6)).stockValue())
    }

    @Test fun taxIsNoProfitWhetherItIsInThePriceOrOnTop() {
        fun with(included: Boolean) = shop.saveTax(Tax("t", "VAT", 1600, included)).bought(1, 10, 900).sell(10, 3)
        assertEquals(listOf(4500L, 621L, 3879L, 1179L), with(true).earned().let { listOf(it.charged, it.tax, it.sales, it.gross) })
        assertEquals(listOf(5220L, 720L, 4500L, 1800L), with(false).earned().let { listOf(it.charged, it.tax, it.sales, it.gross) })
        // However a tax is rounded, the lines add up to the sale.
        val vat = LineTax("VAT", 1600, true)
        val sale = Sale("S", "m", listOf(333L, 334L, 1L, 999L).mapIndexed { i, rate -> Line("$i", "$i", "Nos", rate, 1, vat) } + Line("x", "x", "Nos", 50, 2), 0, "")
        assertEquals(sale.total - sale.taxes.sumOf { it.second }, sale.withoutTax().sumOf { it.second })
    }

    @Test fun moneyThatComesInIsNotASale() {
        var s = shop.bought(1, 10, 900, UNPAID).sell(10, 4, how = UNPAID)
        val bill = s.sales.keys.single()
        s = s.settle(bill, listOf(Payment("c", 1000)), 200, "Adam", "p1").settle(bill, listOf(Payment("c", 500), Payment("a", 500)), 300, "Adam", "p2")
        assertEquals(listOf(6000L, 2400L, 0L, 4000L), s.earned(0, 100).let { listOf(it.sales, it.gross, it.received, it.owed) })
        assertEquals(listOf(0L, 0L, 2000L), s.earned(100, 1000).let { listOf(it.sales, it.gross, it.received) })
        // Paying for stock is no expense: it counts when the stock is sold.
        s = s.payPurchase(s.purchases.keys.single(), "c", at(400), 5000).spend("Transport", "", 700, "c", at(410))
        assertEquals(listOf(700L, 1700L), s.earned().let { listOf(it.expenses, it.left) })
        assertEquals(listOf(1500L, 700L, 5000L), s.cashBook(0, 1000).let { listOf(it.sales, it.spent, it.suppliers) })
        // A sale that is opened again is none until it is paid.
        assertTrue(s.reopen(bill).earned().sales == 0L)
        assertEquals(2400, s.cancelExpense(s.expenses.keys.single()).earned().left)
    }

    @Test fun aCountForThePastChangesWhatWasMissingAndNoOlderCost() {
        val before = shop.bought(10, 10, 900).sell(20, 2).sell(40, 2)
        val s = before.count(30, 5, now = 50)
        assertEquals(before.earned().cost, s.earned().cost)
        assertEquals(-2700, s.earned().counted, "3 are missing")
        assertEquals(-2700, s.earned(30, 31).counted)
        assertEquals(0, s.earned(40).counted)
        assertEquals(2700, s.stockValue())
        assertEquals(900, s.variances(s.counts.values.single()).single().cost)
        assertEquals(0, s.cancelCount(s.counts.keys.single(), "Adam", 60).earned().counted)
        // The first count of an item says what there is, and finds nothing missing.
        assertEquals(0, shop.sell(10, 3).count(30, 20, now = 50).earned().let { it.counted + it.unvalued })
        val lost = before.lose("COKE", 2, "Expired", "", at(60))
        assertEquals(listOf(1800L, 600L), lost.earned().let { listOf(it.lost, it.left) })
        assertEquals(0, lost.cancelLoss(lost.losses.keys.single()).earned().lost)
    }

    @Test fun theDrawerKnowsWhatWasPutInAndTakenOut() {
        var s = shop.startShift(10_000, at(1)).sell(10, 2).spend("Airtime", "", 500, "c", at(11)).bought(12, 2, 900, "c")
        assertFailsWith<IllegalArgumentException> { s.moveCash(-20_000, "To the bank", "", at(13)) }
        assertFailsWith<IllegalArgumentException> { s.moveCash(500, "Change", "", at(13, "Mary")) }
        s = s.moveCash(2_000, "Change", "", at(20)).moveCash(-9_000, "To the bank", "slip 4", at(21))
        val shift = s.openShift("Adam")!!
        assertEquals(10_000 + 3000 - 500 - 1800 + 2000 - 9000, s.expectedCash(shift))
        assertEquals("Started with K100, cash sales K30, put in K20, cash paid out K23, taken out K90, so K37.", s.expectedText(shift))
        assertEquals(-500, s.earned().left, "Neither is a sale or an expense")
        assertEquals(listOf(3000L, 2000L, 9000L, -6300L), s.cashBook(0, 100).let { listOf(it.sales, it.added, it.taken, it.change) })
        assertEquals(10_000, s.cancelCash(s.cash.values.first { it.amount < 0 }.id).let { it.expectedCash(shift) - s.expectedCash(shift) + 1000 })
        s = s.closeShift(shift.id, 3_500, "", 30)
        assertEquals(-200, s.shifts.getValue(shift.id).difference)
        assertEquals(0, s.changedSince(s.shifts.getValue(shift.id)))
        // A sale that another phone only sends now belongs to the shift that is closed already.
        assertEquals(1500, s.sell(25, 1).changedSince(s.shifts.getValue(shift.id)))
        val rows = SHOP_TABLES.associateWith { mutableListOf<List<Any?>>() }
        for (sql in changes(Shop(), s)) if (sql.text.startsWith("INSERT")) rows.getValue(sql.table) += sql.args
        assertEquals(s, shopFrom(SHOP_TABLES.map { rows.getValue(it) }))
        assertEquals(s.cash, shopFrom(SHOP_TABLES.map { rows.getValue(it) }).cash)
        assertEquals(emptyMap(), shopFrom(SHOP_TABLES.dropLast(1).map { rows.getValue(it) }).cash, "An older backup still opens")
    }

    @Test fun onlyAnAdminsFileHasTheProfit() {
        val s = shop.bought(1, 10, 900).sell(10, 2)
        val report = s.summary(all, "Mii", at(20), day)
        assertFalse(report.toDoc().toString().contains("profit", ignoreCase = true))
        assertFalse(report.asText(null).contains("profit", ignoreCase = true))
        fun text(pdf: ByteArray) = pdf.decodeToString()
        assertFalse(text(report.asPdf(s, all, day)).contains("Gross profit"))
        assertContains(text(report.asPdf(s, all, day, s.finances(all))), "Gross profit")
        assertFalse(text(report.asExcel(s, all, day)).contains("Gross profit"))
        assertContains(text(report.asExcel(s, all, day, s.finances(all))), "Stock value")
        val sums = s.finances(all).toFi()
        assertEquals(listOf<Any?>(3000L, 1800L, 1200L, 7200L), listOf(sums["sales"], sums["costOfGoods"], sums["grossProfit"], sums["stockValue"]))
        assertTrue(sums.values.all { it is Number }, "No names")
    }
}
