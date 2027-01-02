package mii

import kotlin.test.*

class ShopTest {
    private var n = 0
    private fun at(time: Long) = Stamp("id${++n}", time, "Adam")
    private val coke = Item("COKE", "Coke", "Drinks", "Nos", 1500)
    private val nshima = Item("NSH", "Nshima", "Food", "Plate", 4550)
    private val shop = Shop()
        .copy(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"), "m" to Customer("m", "Mary")),
            methods = mapOf("c" to PayMethod("c", PayType.CASH)))
        .saveItem(coke).saveItem(nshima)

    @Test fun firstTapAddsOneAndTheNextAddsAnother() {
        var s = shop.change("m", "COKE", 1, at(1))
        assertEquals(1, s.openSale("m")!!.lines.single().qty)
        s = s.change("m", "COKE", 1, at(2)).change("m", "NSH", 1, at(3))
        assertEquals(3000 + 4550, s.openSale("m")!!.total)
        assertEquals(1, s.openSales.size)
    }

    @Test fun popularShowsTheBestSellersOfEachCategoryAndKeepsStillDuringTheDay() {
        val day = 86_400_000L
        fun Shop.sell(code: String, qty: Int, at: Long) = change("m", code, qty, at(at)).let { it.pay(it.openSale("m")!!.id, "c", at) }
        fun Shop.drinks(today: Long, each: Int = 2) = popular(today, each).getValue("Drinks").map { it.name }
        var s = shop.saveItem(Item("F", "Fanta", "Drinks", "Nos", 1500)).saveItem(Item("W", "Water", "Drinks", "Nos", 1000))
        assertEquals(listOf("Coke", "Fanta"), s.drinks(40 * day))
        s = s.sell("W", 3, 40 * day + 1)
        assertEquals(listOf("Water", "Coke"), s.drinks(40 * day)) // the first day has nothing else to go by
        s = s.sell("F", 9, 41 * day + 1)
        assertEquals(listOf("Water", "Coke"), s.drinks(41 * day))
        assertEquals(listOf("Fanta", "Water"), s.drinks(42 * day))
        assertEquals(listOf("Fanta", "Coke"), s.drinks(71 * day)) // sales older than 30 days no longer count
        assertEquals(listOf("Nshima"), s.popular(42 * day).getValue("Food").map { it.name })
    }

    @Test fun removingTheLastItemRemovesTheSaleAndReturnsStock() {
        val s = shop.change("m", "COKE", 1, at(1)).change("m", "COKE", -1, at(2))
        assertNull(s.openSale("m"))
        assertEquals(0, s.stock().first { it.item.code == "COKE" }.sold)
        assertSame(s, s.change("m", "COKE", -1, at(3)))
    }

    @Test fun customerGetsTheirUnclosedSaleBackAndANewOneAfterPaying() {
        var s = shop.change("m", "COKE", 1, at(1)).change(WALK_IN, "NSH", 1, at(2))
        val first = s.openSale("m")!!.id
        s = s.change("m", "NSH", 1, at(3))
        assertEquals(first, s.openSale("m")!!.id)
        s = s.pay(first, "c", 4)
        assertNull(s.openSale("m"))
        assertFailsWith<IllegalArgumentException> { s.pay(first, "c", 5) }
        assertNotEquals(first, s.change("m", "COKE", 1, at(6)).openSale("m")!!.id)
    }

    @Test fun undoingAPaymentJoinsASaleStartedSince() {
        var s = shop.change("m", "COKE", 2, at(1))
        val id = s.openSale("m")!!.id
        s = s.pay(id, "c", 2).change("m", "COKE", 1, at(3)).reopen(id)
        assertEquals(3, s.openSales.single().lines.single().qty)
    }

    @Test fun walkInSaleCanBePutUnderAName() {
        val s = shop.change(WALK_IN, "COKE", 1, at(1)).change("m", "COKE", 1, at(2))
        val moved = s.assign(s.openSale(WALK_IN)!!.id, "m")
        assertNull(moved.openSale(WALK_IN))
        assertEquals(2, moved.openSale("m")!!.lines.single().qty)
        assertEquals(2, moved.stock().first { it.item.code == "COKE" }.sold)
    }

    @Test fun priceChangeLeavesLinesAlreadySoldAlone() {
        val s = shop.change("m", "COKE", 1, at(1)).setOpening("COKE", 10, 900, 2000, at(2))
        assertEquals(1500, s.openSale("m")!!.total)
        assertEquals(2000, s.change(WALK_IN, "COKE", 1, at(3)).openSale(WALK_IN)!!.total)
    }

    @Test fun balanceCountsFromTheLatestOpening() {
        var s = shop.setOpening("COKE", 24, 900, 1500, at(10)).change("m", "COKE", 4, at(11))
        assertEquals(StockLine(s.items["COKE"]!!, 24, 4), s.stock().first { it.item.code == "COKE" })
        s = s.setOpening("COKE", 30, 900, 1500, at(20)).change("m", "COKE", 1, at(21))
        assertEquals(29, s.stock().first { it.item.code == "COKE" }.balance)
        assertEquals(-3, s.change("m", "COKE", 32, at(22)).stock().first { it.item.code == "COKE" }.balance)
    }

    @Test fun anItemNeverCountedStartsAtZeroAndGoesNegative() {
        assertEquals(0, shop.stock().first { it.item.code == "NSH" }.balance)
        val s = shop.change("m", "NSH", 2, at(5))
        assertEquals(StockLine(nshima, 0, 2), s.stock().first { it.item.code == "NSH" })
        assertEquals(-2, s.stock().first { it.item.code == "NSH" }.balance)
    }

    @Test fun paidSinceLeavesOutYesterdayAndOpenSales() {
        var s = shop.change("m", "COKE", 1, at(1))
        s = s.pay(s.openSale("m")!!.id, "c", 50).change("m", "COKE", 2, at(100))
        s = s.pay(s.openSale("m")!!.id, "c", 101).change("m", "NSH", 1, at(102))
        assertEquals(3000, s.paid(100).sumOf { it.total })
    }

    @Test fun customersAreUniqueByNameAndOpenSalesComeFirst() {
        assertFailsWith<IllegalArgumentException> { shop.addCustomer(" mary ", at(1)) }
        assertFailsWith<IllegalArgumentException> { shop.addCustomer("  ", at(1)) }
        val s = shop.addCustomer("Ben", at(5)).change("m", "COKE", 1, at(1))
        assertEquals(listOf("Walk-in", "Mary", "Ben"), s.customerPills().map { it.name })
    }

    @Test fun itemCodeIsTheNameAndCategoriesShareSpelling() {
        val s = shop.saveItem(Item("", " Fanta ", "drinks", "", 1500))
        assertEquals(Item("Fanta", "Fanta", "Drinks", "Nos", 1500), s.items["Fanta"])
        assertFailsWith<IllegalArgumentException> { s.saveItem(Item("", "FANTA", "Drinks", "", 1)) }
        assertEquals("Fanta", s.saveItem(s.items["Fanta"]!!.copy(name = "Fanta 500ml")).items.values.single { it.name == "Fanta 500ml" }.code)
        assertFailsWith<IllegalArgumentException> { shop.saveItem(Item("", "", "Food", "", 1)) }
    }

    @Test
    fun amounts_are_written_in_the_shops_currency() {
        try {
            currency = "KES"
            assertEquals("KSh1,250.50", formatMoney(125050))
            assertEquals(125050, parseMoney("KSh 1,250.50"))
            currency = "XOF"
            assertEquals("-XOF 25", formatMoney(-2500))
            assertEquals(2500, parseMoney("XOF 25"))
        } finally {
            currency = HOME_CURRENCY
        }
        assertEquals("ZAR", usualCurrency("Africa/Johannesburg"))
        assertEquals(HOME_CURRENCY, usualCurrency("UTC"))
    }

    @Test fun money() {
        assertEquals("K1,234,567.05", formatMoney(123456705))
        assertEquals("K25", formatMoney(2500))
        assertEquals(125050, parseMoney("1,250.5"))
        assertEquals(100000, parseMoney("1,000"))
        assertEquals(123456700, parseMoney("K1,234,567"))
        for (bad in listOf("", "abc", "-5", "1.234", ".", "2,5", "25,50", "0,500", "1,00,000", "1000,000", ",500", "1,000,")) assertNull(parseMoney(bad))
    }

    @Test fun savingWritesOnlyWhatChanged() {
        val s = shop.change("m", "COKE", 1, at(1))
        val sql = changes(shop, s)
        assertEquals(setOf("customer", "sale", "sale_item", "sale_payment", "sale_installment", "stock_move"), sql.map { it.table }.toSet())
        assertTrue(changes(s, s).isEmpty())
    }

    @Test fun exportUsesErpnextNames() {
        var s = shop.setOpening("COKE", 24, 900, 1500, at(1)).change("m", "COKE", 2, at(2))
        s = s.pay(s.openSale("m")!!.id, "c", 3).change("m", "NSH", 1, at(4))
        val docs = erpnextDocs(s) { "2026-12-25" to "10:00:00" }
        val invoices = docs.getValue("Sales Invoice")
        assertEquals(listOf(1, 0), invoices.map { it["docstatus"] })
        assertEquals(1, invoices[0]["is_pos"])
        assertEquals(1, invoices[0]["update_stock"])
        assertEquals("Mary", invoices[0]["customer"])
        assertEquals("Opening Stock", docs.getValue("Stock Reconciliation").single()["purpose"])
    }

    @Test fun paymentNeedsAMethodAndIsAddedUpByMethod() {
        var s = shop.saveMethod(PayMethod("a", PayType.MOBILE, " Airtel ", "Mii Ltd", "0977"))
            .saveMethod(PayMethod("b", PayType.MOBILE, "MTN", "Mii Ltd", "0966"))
            .change("m", "COKE", 1, at(1)).change(WALK_IN, "NSH", 1, at(2))
        assertFailsWith<IllegalArgumentException> { s.pay(s.openSale("m")!!.id, "none", 3) }
        s = s.pay(s.openSale("m")!!.id, "c", 3).pay(s.openSale(WALK_IN)!!.id, "a", 4)
        assertEquals(listOf("Airtel 0977" to 4550L, "Cash" to 1500L), s.paidByMethod(s.sold(0).paid))
        assertNull(s.reopen(s.paid(0).first().id).openSales.single().methodId)
        assertFailsWith<IllegalArgumentException> { s.saveMethod(PayMethod("x", PayType.MOBILE, "airtel", "", "0977")) }
        assertFailsWith<IllegalArgumentException> { s.saveMethod(PayMethod("x", PayType.MOBILE, "Airtel", "", "")) }
    }

    @Test fun storageUpgradesOnceAndOldBackupsStillLoad() {
        assertTrue(migrate(0).size > migrate(1).size)
        assertTrue(migrate(1).none { "CREATE TABLE IF NOT EXISTS sale " in it.text })
        assertTrue(migrate(MIGRATIONS.size).isEmpty())
        val old = listOf(emptyList(), emptyList(), listOf(listOf("S1", "m", 1, 2, "Adam")), emptyList(), emptyList(), emptyList<List<Any?>>())
        assertEquals("Method not recorded", shopFrom(old).let { it.methodLabel(it.sales.getValue("S1")) })
    }

    @Test fun pdfReportListsSalesAndHasCorrectOffsets() {
        var s = shop.saveItem(Item("X", "Chips (large) \\ été 日", "Food", "Nos", 1000)).change("m", "X", 2, at(10))
        s = s.pay(s.openSale("m")!!.id, "c", 11).change(WALK_IN, "COKE", 1, at(12))
        repeat(60) { i -> s = s.change("m", "NSH", 1, at(20L + i)).let { it.pay(it.openSale("m")!!.id, "c", 20L + i) } }
        val text = salesReport(s, "Today", 0, at(99)) { "2026-12-25" to "10:00:00" }.map { (it.toInt() and 255).toChar() }.joinToString("")
        for (part in listOf("(Mary)", "Chips \\(large\\) \\\\ \u00e9t\u00e9 ?", "(Paid \\(61\\))", "(Still open \\(1\\))", "(K2,750)")) assertContains(text, part)
        val xref = text.substringAfterLast("startxref\n").substringBefore("\n").toInt()
        val offsets = text.substring(xref).lines().filter { it.endsWith(" 00000 n ") }.map { it.take(10).toInt() }
        offsets.forEachIndexed { i, at -> assertTrue(text.startsWith("${i + 1} 0 obj", at)) }
        assertTrue(offsets.size > 8, "long reports run over several pages")
    }

    @Test fun reportPutsPaidNextToUnpaidForEachSalesPerson() {
        fun sale(id: String, owner: String, qty: Int, closed: Long, method: String, settled: Long? = null) =
            Sale(id, "m", listOf(Line("COKE", "Coke", "Nos", 1000, qty)), closed - 1, owner, closed, method, settled)
        val s = shop.copy(sales = listOf(
            sale("a", "Adam", 1, 110, "c"), sale("b", "Mary", 2, 120, UNPAID), sale("c", "Mary", 3, 130, "c"),
            sale("old", "Adam", 4, 50, UNPAID), sale("late", "Adam", 5, 60, "c", settled = 140),
        ).associateBy { it.id })
        val sold = s.sold(100, 200)
        assertEquals(listOf(9000L, 2000L, 11000L), listOf(sold.paidTotal, sold.unpaidTotal, sold.total))
        assertEquals(
            listOf("Adam" to listOf(6000L, 0L), "Mary" to listOf(3000L, 2000L)),
            sold.byPerson().map { (who, part) -> who to listOf(part.paidTotal, part.unpaidTotal) },
        )
        // Each sale is in exactly one day.
        assertEquals(s.sales.keys, (s.sold(0, 100).all + sold.all).map { it.sale.id }.toSet())
        assertEquals(5, s.sold(0, 100).all.size + sold.all.size)
        val pdf = salesReport(s, "Day", 100, at(300), 200) { "2026-12-25" to "10:00:00" }.decodeToString()
        for (part in listOf("(4 sales)", "(K110)", "(Sold by Mary)", "(Unpaid K20)", "(Owed from other days \\(1\\))")) assertContains(pdf, part)
    }

    @Test fun reportsCoverADayAWeekOrAMonth() {
        // Days of 24 hours, in UTC.
        val day = 86_400_000L
        fun date(at: Long): String {
            var left = (at / day).toInt()
            var month = 0
            fun days() = (month / 12 + 1970).let { y -> listOf(31, if (y % 4 == 0) 29 else 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31)[month % 12] }
            while (left >= days()) { left -= days(); month++ }
            fun two(n: Int) = n.toString().padStart(2, '0')
            return "${month / 12 + 1970}-${two(month % 12 + 1)}-${two(left + 1)}"
        }
        fun span(period: Period, date: String) = spanOf(period, dayNumber(date) * day + 5, { at, days -> (at / day + days) * day }, ::date)
        assertEquals("Fri, 25 December 2026", span(Period.DAY, "2026-12-25").title)
        val week = span(Period.WEEK, "2026-12-27")
        assertEquals("21 to 27 December 2026" to 7 * day, week.title to week.until - week.from)
        assertEquals("28 December 2026 to 3 January 2027", span(Period.WEEK, "2027-01-01").title)
        assertEquals("28 February to 5 March 2028", span(Period.WEEK, "2028-02-29").title)
        val month = span(Period.MONTH, "2028-02-29")
        assertEquals(listOf("February 2028", "2028-02", 29 * day), listOf(month.title, month.file, month.until - month.from))
    }

    /** Coke and Nshima for Mary, one of them unpaid, by two people on two days. */
    private fun week(): Pair<Shop, Summary> {
        val day = 86_400_000L
        val s = shop.saveMethod(PayMethod("a", PayType.MOBILE, "Airtel", "Mii", "0977123456"))
            .change("m", "COKE", 6, Stamp("1", day, "Adam *A*")).let { it.pay(it.openSale("m")!!.id, "a", day) }
            .change("m", "NSH", 1, Stamp("2", 2 * day, "Mary")).let { it.pay(it.openSale("m")!!.id, UNPAID, 2 * day) }
        val dates = { at: Long -> "2026-12-2${at / day}" to "10:00:00" }
        return s to s.summary(Span(Period.WEEK, 0, 7 * day, "21 to 27 December 2026", "week"), "Mii & Co", Stamp("n", 3 * day, "Adam"), dates)
    }

    @Test fun theWhatsAppTextIsShortAndLinksToTheRest() {
        val (_, report) = week()
        assertEquals(
            """
            *Mii & Co*
            Sales, 21 to 27 December 2026

            *K135.50* from 2 sales
            Paid K90
            Unpaid K45.50

            *Sales people*
            • Adam ×A×  K90
            • Mary  K45.50 (K45.50 unpaid)

            *Paid by*
            • Airtel …456  K90

            *Items*
            • 6 × Coke  K90
            • 1 × Nshima  K45.50

            Full report, PDF and Excel:
            https://example.com/r/1#2

            _Made with Mii, the till on your phone_
            """.trimIndent(),
            report.asText("https://example.com/r/1#2"),
        )
        assertTrue(report.asText(null).endsWith("https://mii.bantoo.app"))
    }

    @Test fun theWhatsAppTextSaysWhoOwesFromAnyDay() {
        val (s, report) = week()
        fun Shop.owes(name: String, times: Int): Shop = (1..times).fold(addCustomer(name, Stamp("c$name", 1, "Mary"))) { shop, n ->
            shop.change("c$name", "COKE", 2, Stamp("$name$n", 1, "Mary")).let { it.pay(it.openSale("c$name")!!.id, UNPAID, 1) }
        }
        val two = s.owes("Bwalya *B*", 2)
        assertEquals(listOf(Due("Bwalya *B*", 6000, 2), Due(s.customers.getValue("m").name, 4550, 1)), two.dues())
        val text = report.copy(owed = Part("Owed", 0, 6000, 2)).asText(null, two.dues())
        assertTrue("\n\n*Who owes now, K105.50*\n• Bwalya ×B×  K60 (2 sales)\n• ${s.customers.getValue("m").name}  K45.50\n\n*Items*" in text, text)
        assertTrue("Owed from other days" !in text)
        val many = report.asText(null, (1..23).map { Due("Customer $it", 1000, 1) })
        assertTrue("\n• Customer 19  K10\n• and 4 more  K40\n" in many && "Customer 20" !in many, many)
        // Paid is no longer due, and without anyone who owes there is no such part.
        val paid = two.unpaidSales.fold(two) { shop, sale -> shop.settle(sale.id, "a", 9, "Mary") }
        assertTrue(paid.dues().isEmpty() && "Who owes" !in report.asText(null, paid.dues()))
    }

    @Test fun aLinkHoldsNoCustomersAndNoWholePhoneNumbers() {
        val (_, report) = week()
        val doc = report.toDoc()
        assertEquals(report.copy(days = report.days.map { it.copy(at = 0) }), summaryFrom(doc))
        assertTrue("0977123456" !in doc.toString())
        assertEquals(listOf("Tue 22 Dec", "Mon 21 Dec"), report.days.map { it.name })
        assertEquals("K135.50", formatMoney(summaryFrom(emptyMap()).copy(all = report.all).all.total))
    }

    @Test fun excelGetsRealNumbersAndEverySale() {
        val (s, report) = week()
        val span = Span(Period.WEEK, 0, 7 * 86_400_000L, "", "")
        val file = report.asExcel(s, span, { "2026-12-25" to "12:00:00" }).decodeToString()
        for (part in listOf("Mii &amp; Co", "<v>135.50</v>", "<v>46381.5</v>", "Items in each sale", "Airtel 0977123456", "xl/worksheets/sheet4.xml")) assertContains(file, part)
        assertTrue("0977123456" !in report.asExcel().decodeToString())
    }

    @Test fun unpaidClosesTheSaleAndIsOwedUntilSettled() {
        var s = shop.change("m", "COKE", 2, at(1)).change(WALK_IN, "NSH", 1, at(2))
        assertFailsWith<IllegalArgumentException> { s.pay(s.openSale(WALK_IN)!!.id, UNPAID, 3) }
        val id = s.openSale("m")!!.id
        s = s.pay(id, UNPAID, 3)
        assertNull(s.openSale("m"))
        assertEquals(emptyList(), s.paid(0))
        assertEquals(3000, s.unpaidSales.single().total)
        assertEquals(2, s.stock().first { it.item.code == "COKE" }.sold)
        val invoice = erpnextDocs(s) { "2026-12-25" to "10:00:00" }.getValue("Sales Invoice").first { it["customer"] == "Mary" }
        assertEquals(listOf<Any?>(1, 0, emptyList<Any>()), listOf(invoice["docstatus"], invoice["is_pos"], invoice["payments"]))
        s = s.settle(id, "c", 100)
        assertEquals(listOf(id), s.paid(50).map { it.id }, "the money counts on the day it came in")
        assertEquals(emptyList(), s.closedSince(50))
        assertFailsWith<IllegalArgumentException> { s.settle(id, "c", 101) }
        assertEquals(id, s.unsettle(id).unpaidSales.single().id)
    }

    @Test fun aJoinedSaleKeepsTwoPricesApart() {
        var s = shop.change("m", "COKE", 1, at(1)).change(WALK_IN, "COKE", 2, at(2))
        s = s.pay(s.openSale("m")!!.id, "c", 3)
        s = s.saveItem(s.items.getValue("COKE").copy(price = 2000)).change("m", "COKE", 3, at(4))
        s = s.assign(s.openSale(WALK_IN)!!.id, "m").change("m", "COKE", 1, at(5), rate = 1500)
        assertEquals(listOf(2000L to 3, 1500L to 3), s.openSale("m")!!.lines.map { it.rate to it.qty })
        s = s.change("m", "COKE", -3, at(6), rate = 1500)
        assertEquals(listOf(2000L to 3), s.openSale("m")!!.lines.map { it.rate to it.qty })
    }

    @Test fun aWrongPaymentMethodCanBeCorrected() {
        var s = shop.saveMethod(PayMethod("a", PayType.MOBILE, "Airtel", "", "0977")).change("m", "COKE", 1, at(1))
        val id = s.openSale("m")!!.id
        assertFailsWith<IllegalArgumentException> { s.changeMethod(id, "a") }
        s = s.pay(id, "c", 5).changeMethod(id, "a")
        assertEquals("Airtel 0977" to 5L, s.sales.getValue(id).let { s.methodLabel(it) to it.paidAt })
        assertFailsWith<IllegalArgumentException> { s.changeMethod(id, UNPAID) }
    }

    @Test fun reportsOneDayAndAsksForABackupOfEarlierDays() {
        var s = shop.change("m", "COKE", 1, at(1))
        s = s.pay(s.openSale("m")!!.id, "c", 100).change("m", "NSH", 1, at(150))
        s = s.pay(s.openSale("m")!!.id, "c", 200)
        assertEquals(listOf(100L), s.paid(100, 200).map { it.paidAt }, "a day ends where the next begins")
        assertEquals(listOf(true, true, false, false), listOf(s.needsBackup(0, 200), s.needsBackup(100, 200), s.needsBackup(101, 200), s.needsBackup(0, 100)))
        val sale = Key("sale", s.paid(100, 200).single().id)
        val state = SyncState(pending = mapOf(sale to Pending(sale, null)), revs = mapOf(sale to "1"))
        assertTrue(s.needsBackup(0, 200, state::hasSale), "a change the server does not have yet is only on this phone")
        assertFalse(s.needsBackup(0, 200, state.copy(pending = emptyMap())::hasSale), "what the server has needs no backup")
        val text = salesReport(s, "Day", 100, at(300), 200) { "2026-12-25" to "10:00:00" }.decodeToString()
        assertContains(text, "(1 x Coke)")
        assertFalse("(1 x Nshima)" in text)
        assertContains(receipt(s, s.paid(200).single()) { "2026-12-25" to "10:00:00" }.decodeToString(), "(Paid by Cash)")
    }

    private val vat = Tax("vat", "VAT", 1600)
    private fun Shop.taxed(included: Boolean) = saveTax(vat.copy(included = included)).change("m", "COKE", 2, at(1)).change("m", "NSH", 1, at(2))

    @Test fun taxIsInThePriceOrComesOnTop() {
        val inside = shop.taxed(true).openSale("m")!!
        assertEquals(7550, inside.total)
        assertEquals(listOf("VAT 16%" to 1041L), inside.taxes.map { (tax, sum) -> tax.label to sum })
        val onTop = shop.taxed(false).openSale("m")!!
        assertEquals(8758, onTop.total)
        assertEquals(1208, onTop.taxes.single().second)
        assertNull(shop.change("m", "COKE", 1, at(1)).openSale("m")!!.lines.single().tax)
    }

    @Test fun itemsCanHaveNoTaxOrAnotherOneAndOldSalesKeepTheirs() {
        var s = shop.saveTax(vat).saveTax(Tax("low", "VAT", 500))
        assertEquals("vat", s.usualTax!!.id)
        s = s.saveItem(coke.copy(tax = NO_TAX)).saveItem(nshima.copy(tax = "low")).saveItem(Item("", "Fanta", "Drinks", "Nos", 1160))
        for (code in listOf("COKE", "NSH", "Fanta")) s = s.change("m", code, 1, at(1))
        assertEquals(listOf(null, 500, 1600), s.openSale("m")!!.lines.map { it.tax?.rate })
        assertEquals(217 + 160, s.openSale("m")!!.taxes.sumOf { it.second })
        val total = s.openSale("m")!!.total
        s = s.saveTax(s.taxes.getValue("vat").copy(rate = 2000, included = false))
        assertEquals(total, s.openSale("m")!!.total)
        assertFalse(s.taxes.getValue("low").included) // prices have tax in them or they don't
        s = s.saveTax(s.taxes.getValue("low").copy(usual = true))
        assertEquals(listOf("low"), s.taxes.values.filter { it.usual }.map { it.id })
        assertNull(s.saveTax(s.taxes.getValue("low").copy(disabled = true)).usualTax)
        assertFailsWith<IllegalArgumentException> { s.saveTax(Tax("x", "vat", 500)) }
        assertFailsWith<IllegalArgumentException> { s.saveTax(Tax("x", "VAT", 0)) }
    }

    @Test fun rates() {
        assertEquals(listOf(1600, 750, 25, null, null), listOf("16", "7.5%", "0.25", "101", "x").map(::parseRate))
        assertEquals(listOf("16%", "7.5%", "0.25%"), listOf(1600, 750, 25).map(::formatRate))
    }

    @Test fun aBarcodeFindsItsItem() {
        val s = shop.saveItem(coke.copy(barcode = " 0036000291452, 5449000000996 "))
        assertEquals("COKE", s.scanned("5449000000996")!!.code)
        assertEquals("COKE", s.scanned("036000291452")!!.code) // the same code without its first zero
        assertNull(s.scanned("5449000000"))
        assertNull(s.scanned(""))
        assertFailsWith<IllegalArgumentException> { s.saveItem(nshima.copy(barcode = "5449000000996")) }
        assertNull(s.saveItem(s.items.getValue("COKE").copy(disabled = true)).scanned("5449000000996"))
    }

    @Test fun aShiftCountsTheCashOfWhoTookIt() {
        fun Shop.sell(who: String, qty: Int, method: String, time: Long) =
            change("m", "COKE", qty, Stamp("s$time", time, "Adam")).let { it.pay(it.openSale("m")!!.id, method, time, who) }
        var s = shop.saveMethod(PayMethod("a", PayType.MOBILE, "Airtel", "", "0977")).sell("Adam", 9, "c", 5)
        s = s.startShift(10000, Stamp("shift", 10, "Adam"))
        assertFailsWith<IllegalArgumentException> { s.startShift(0, at(11)) }
        s = s.sell("Adam", 1, "c", 20).sell("Mary", 2, "c", 30).sell("Adam", 3, "a", 40).sell("Adam", 4, UNPAID, 50)
        s = s.settle("S-s50", "c", 60, "Adam")
        val open = s.openShift("Adam")!!
        assertEquals(3, s.salesOf(open).size)
        assertEquals(10000 + 1500 + 6000, s.expectedCash(open))
        s = s.closeShift("shift", 17000, " Bought charcoal ", 70)
        assertEquals("K5 short", differenceText(s.shifts.getValue("shift").difference))
        assertNull(s.openShift("Adam"))
        assertEquals(17500, s.reopen("S-s20").shifts.getValue("shift").expected) // what was counted against stays
        assertEquals(1, s.shiftsClosed(70, 71).size)
        val pdf = salesReport(s, "Today", 0, at(80), dateTime = { "2026-12-26" to "10:00:00" }).decodeToString()
        assertTrue("K5 short" in pdf && "Bought charcoal" in pdf)
        assertTrue(s.reopenShift("shift").openShift("Adam") != null)
    }

    @Test fun taxesBarcodesAndShiftsAreStored() {
        val full = shop.saveItem(coke.copy(barcode = "123", tax = NO_TAX)).taxed(false).startShift(500, at(3))
            .let { it.pay(it.openSale("m")!!.id, "c", 5, "Adam") }.let { it.closeShift(it.shifts.keys.single(), 1, "x", 6) }
        val columns = Regex("""\(\?(,\?)*\)""")
        val tables = SHOP_TABLES.map { table -> changes(Shop(), full).filter { it.table == table && columns.containsMatchIn(it.text) }.map { it.args } }
        assertEquals(full, shopFrom(tables))
        val before = tables.zip(listOf(3, 7, 7, 7, 7, 4, 6)) { rows, n -> rows.map { it.take(n) } }
        assertEquals("", shopFrom(before).items.getValue("COKE").tax)
    }

    @Test fun theReceiptShowsTheTax() {
        fun text(s: Shop) = receipt(s, s.openSale("m")!!) { "2026-12-26" to "10:00:00" }.decodeToString()
        assertTrue("(VAT 16% in the total)" in text(shop.taxed(true)))
        assertTrue("(Before tax)" in text(shop.taxed(false)) && "(VAT 16%)" in text(shop.taxed(false)))
        assertFalse("tax)" in text(shop.change("m", "COKE", 1, at(1))))
    }
}

private fun Shop.paid(from: Long, until: Long = Long.MAX_VALUE) = sold(from, until).paid.map { it.sale }
