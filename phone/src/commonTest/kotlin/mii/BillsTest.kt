package mii

import kotlin.test.*

/** Split payments, bills that are owed and sent, purchases and petty cash. */
class BillsTest {
    private var n = 0
    private fun at(time: Long, user: String = "Adam") = Stamp("id${++n}", time, user)
    private val shop = Shop()
        .addCustomer("Mary", Stamp("m", 0, "Adam")).addCustomer("John", Stamp("j", 0, "Adam"))
        .copy(items = listOf(Item("COKE", "Coke", "Drinks", "Nos", 1500), Item("NSH", "Nshima", "Food", "Plate", 4550)).associateBy { it.code })
        .saveMethod(PayMethod("c", PayType.CASH)).saveMethod(PayMethod("a", PayType.MOBILE, "Airtel", "Mii Ltd", "0977"))
        .let { it.copy(customers = it.customers + (WALK_IN to Customer(WALK_IN, "Walk-in"))) }
    private val day = { _: Long -> "2026-12-25" to "10:00:00" }
    private val split = listOf(Payment("c", 1000), Payment("a", 5050))

    private fun Shop.owes(who: String, time: Long): Shop = change(who, "COKE", 1, at(time)).change(who, "NSH", 1, at(time)).let { it.pay(it.openSale(who)!!.id, UNPAID, time) }
    private fun stored(shop: Shop): Shop {
        val rows = SHOP_TABLES.associateWith { mutableListOf<List<Any?>>() }
        for (sql in changes(Shop(), shop)) if (sql.text.startsWith("INSERT")) rows.getValue(sql.table) += sql.args
        return shopFrom(SHOP_TABLES.map { rows.getValue(it) })
    }

    @BeforeTest fun kwacha() { currency = "ZMW" }

    @Test fun oneBillCanBePaidInSeveralWays() {
        val open = shop.change("m", "COKE", 1, at(1)).change("m", "NSH", 1, at(1))
        val id = open.openSale("m")!!.id
        val s = open.pay(id, split, 5, "Adam")
        val sale = s.sales.getValue(id)
        assertEquals("a", sale.methodId, "Older versions of the app see the largest part")
        assertEquals(split, sale.parts)
        assertEquals("Cash + Airtel 0977", s.methodLabel(sale))
        assertEquals(listOf("Airtel 0977" to 5050L, "Cash" to 1000L), s.paidByMethod(sale.entries()))
        assertEquals(s, stored(s))
        for (wrong in listOf(emptyList(), listOf(Payment("c", 1000)), split + Payment("c", 1), listOf(Payment("c", 6050), Payment("a", 0)), listOf(Payment("x", 6050)), listOf(Payment("c", 7050), Payment("a", -1000)))) {
            assertFailsWith<IllegalArgumentException> { open.pay(id, wrong, 5) }
        }
        // The same method twice is one payment, and one payment is not a split.
        assertEquals(emptyList(), open.pay(id, listOf(Payment("c", 50), Payment("c", 6000)), 5).sales.getValue(id).payments)
        assertEquals(emptyList(), s.changeMethod(id, "c").sales.getValue(id).payments)
        assertEquals(split, s.changeMethod(id, "c").changeMethod(id, split).sales.getValue(id).parts)
        assertEquals(emptyList(), s.reopen(id).sales.getValue(id).payments)
    }

    @Test fun onlyTheCashPartOfABillIsInTheDrawer() {
        var s = shop.startShift(10000, at(1)).owes("m", 2)
        val id = s.unpaidSales.single().id
        s = s.settle(id, split, 3, "Adam")
        val shift = s.openShift("Adam")!!
        assertEquals(1000, s.cashIn(shift))
        s = s.spend("Transport", "Taxi", 400, "c", at(4)).spend("Airtime", "", 100, "a", at(4)).spend("Food", "", 50, "c", at(4, "Mary"))
            .buy("Shoprite", "", listOf(PurchaseLine("COKE", "Coke", "Nos", 2, 300)), "c", at(5))
        assertEquals(10000 + 1000 - 400 - 600, s.expectedCash(shift))
        assertEquals("Started with K100, cash sales K10, cash paid out K10, so K100.", s.expectedText(shift))
        assertEquals(s.unsettle(id).sales.getValue(id).payments, emptyList())
    }

    @Test fun aBillThatIsOwedCanBeChangedAndTheStockFollows() {
        val s = shop.setOpening("COKE", 10, 0, 1500, at(0)).owes("m", 1)
        val sale = s.unpaidSales.single()
        val lines = listOf(sale.lines[0].copy(qty = 3))
        val edited = s.editBill(sale.id, lines, at(9))
        val now = edited.sales.getValue(sale.id)
        assertEquals(listOf(4500L, 1L), listOf(now.total, now.closedAt))
        assertTrue(now.isUnpaid)
        val stock = edited.stock().associate { it.item.code to it.balance }
        assertEquals(mapOf("COKE" to 7, "NSH" to 0), stock)
        assertFailsWith<IllegalArgumentException> { s.editBill(sale.id, emptyList(), at(9)) }
        assertFailsWith<IllegalArgumentException> { s.settle(sale.id, "c", 5).editBill(sale.id, lines, at(9)) }
    }

    @Test fun eachStatementHasOneCustomerOnly() {
        val s = shop.saveContact("m", "0977 123456", "mary@example.com").owes("m", 1).owes("j", 2).owes("m", 3)
        val (mary, john) = s.statements()
        assertEquals(listOf("Mary" to 2, "John" to 1), listOf(mary, john).map { it.customer.name to it.sales.size })
        assertEquals(12100, mary.total)
        val pdf = mary.asPdf(s, "Mii Restaurant", day).decodeToString()
        assertTrue("(Bills to pay)" in pdf && "(Mary)" in pdf && "K121" in pdf)
        assertFalse("John" in pdf)
        assertTrue(mary.sales.all { "No. ${it.number}" in pdf })
        assertEquals("*Mii*\nHello Mary,\nPlease pay by Friday.\n\nTo pay: K121 for 2 bills", mary.message("Mii", " Please pay by Friday. "))
        assertEquals("*Mii*\nHello John,\nHere is your bill.\n\nTo pay: K60.50", john.message("Mii", ""))
    }

    @Test fun aBillSaysWhatItIsAndALinkNamesNobody() {
        val open = shop.change("m", "COKE", 2, at(1))
        val sale = open.openSale("m")!!
        val bill = open.bill(sale, "Mii", day)
        assertEquals(listOf("Bill", "Still open. More can be added."), listOf(bill.title, bill.status))
        assertEquals(bill, billFrom(bill.toDoc()))
        assertFalse("Mary" in bill.toDoc().toString())
        assertTrue("(Mary)" in bill.asPdf("Mary").decodeToString())
        assertEquals("*Mii*\nHello Mary,\nEnjoy\n\nSo far: K30\n\nSee or print it:\nhttps://x/b/1#2", bill.message(open.customers["m"], "Enjoy", "https://x/b/1#2"))
        val paid = shop.owes("m", 1).let { it.settle(it.unpaidSales.single().id, split, 2) }
        val receipt = paid.bill(paid.sales.values.single(), "Mii", day)
        assertEquals(listOf("Cash" to 1000L, "Airtel" to 5050L), receipt.paidBy)
        assertFalse("0977" in receipt.asPdf().decodeToString(), "The shop's own number is not for customers")
        assertEquals("Hello Mary,", receipt.message(paid.customers["m"], "", null).lines()[1])
        assertFalse("Hello" in receipt.message(paid.customers[WALK_IN], "", null))
    }

    @Test fun aPdfFitsThePaper() {
        val bill = shop.change("m", "COKE", 2, at(1)).let { it.bill(it.openSale("m")!!, "Mii", day) }
        for (paper in listOf(PHONE, Paper(595, 842), Paper(226, 800))) assertTrue("/MediaBox [0 0 ${paper.width} ${paper.height}]" in bill.asPdf(paper = paper).decodeToString())
    }

    @Test fun numbersGetTheirCountryAndAreNeverGuessed() {
        assertEquals("260977123456", whatsappNumber("0977 123 456"))
        assertEquals("260977123456", whatsappNumber("+260 (977) 123-456"))
        assertEquals("447700900123", whatsappNumber("0044 7700 900123"))
        for (bad in listOf("", "abc", "12", "0977+123456", "+0977123456", "+260977123456789012")) assertNull(whatsappNumber(bad), bad)
        currency = "USD"
        assertNull(whatsappNumber("0977123456"))
        assertEquals("260977123456", whatsappNumber("+260977123456"))
        assertTrue(isEmail("mary@example.com"))
        for (bad in listOf("mary", "mary@example", "a@b.com, c@d.com", "a b@c.com", "<a@b.com>")) assertFalse(isEmail(bad), bad)
        assertFailsWith<IllegalArgumentException> { shop.saveContact(WALK_IN, "", "") }
        assertFailsWith<IllegalArgumentException> { shop.saveContact("m", "12", "") }
        assertFailsWith<IllegalArgumentException> { shop.saveContact("m", "", "mary") }
    }

    @Test fun whatIsBoughtAddsToTheStock() {
        var s = shop.setOpening("COKE", 4, 0, 1500, at(1)).buy(" Shoprite ", "INV 7", listOf(PurchaseLine("COKE", "Coke", "Nos", 24, 900)), UNPAID, at(5)).change("m", "COKE", 3, at(6))
        fun coke() = s.stock().first { it.item.code == "COKE" }
        assertEquals(listOf(4, 24, 3, 25), coke().run { listOf(opening, bought, sold, balance) })
        assertEquals(900, s.lastCost("COKE"))
        val id = s.purchases.keys.single()
        assertEquals(listOf("Shoprite"), s.supplierNames)
        assertEquals("c", s.payPurchase(id, "c", at(5)).purchases.getValue(id).methodId)
        assertEquals(s, stored(s))
        // What an older version works out from the movements alone.
        assertEquals(25, 4 + s.moves.values.filter { it.code == "COKE" }.sumOf { it.qty })
        s = s.cancelPurchase(id)
        assertEquals(1, coke().balance)
        assertTrue(s.purchases.getValue(id).cancelled)
        assertFailsWith<IllegalArgumentException> { s.cancelPurchase(id) }
        assertNull(s.lastCost("COKE"))
        for (bad in listOf(emptyList(), listOf(PurchaseLine("COKE", "Coke", "Nos", 0, 1)), listOf(PurchaseLine("X", "X", "Nos", 1, 1)))) {
            assertFailsWith<IllegalArgumentException> { s.buy("", "", bad, "c", at(7)) }
        }
    }

    @Test fun pettyCashIsInTheReportOfThisPhoneButNotBehindALink() {
        val s = shop.owes("m", 1).spend("transport", "Taxi to town", 2500, "c", at(2)).let { it.spend("Food", "", 100, "c", at(2)).run { cancelExpense(expenses.values.first { e -> e.category == "Food" }.id) } }
        assertEquals("Transport", s.expenses.values.first { !it.cancelled }.category)
        assertEquals("Transport", s.expenseCategories.first())
        val span = Span(Period.ALL, 0, 100, "All", "all")
        val report = s.summary(span, "Mii", at(3), day)
        assertEquals(listOf("Transport" to 2500L), s.spending(span))
        assertEquals(listOf("Transport" to 2500L), report.spent)
        assertFalse("Transport" in report.toDoc().toString())
        assertFalse("Transport" in report.asText(null))
        assertTrue("Transport" in report.asPdf(s, span, day).decodeToString())
        assertEquals(s, stored(s))
        for (bad in listOf<() -> Shop>({ s.spend("", "", 1, "c", at(1)) }, { s.spend("Food", "", 0, "c", at(1)) }, { s.spend("Food", "", 1, "x", at(1)) })) assertFailsWith<IllegalArgumentException> { bad() }
    }

    @Test fun aCopyOfAnItemHasNoCodeOrBarcodeOfItsOwn() {
        val s = shop.saveItem(shop.items.getValue("COKE").copy(barcode = "123", image = "photo", tax = NO_TAX))
        val copy = s.copyOf(s.items.getValue("COKE"))
        assertEquals(Item("", "Coke", "Drinks", "Nos", 1500, "photo", false, NO_TAX, ""), copy)
        assertFailsWith<IllegalArgumentException> { s.saveItem(copy) }
        assertEquals(1500, s.saveItem(copy.copy(name = "Coke Zero")).items.getValue("Coke Zero").price)
    }

    @Test fun receiptsFollowTheKindOfShopUntilSomeoneChooses() {
        assertEquals(listOf(false, false, false), receiptsFrom(null).run { listOf(prints, whatsapps, emails) })
        val retail = Receipts().forRetail(true)
        assertEquals(listOf(true, true, true), retail.run { listOf(prints, whatsapps, emails) })
        val own = retail.copy(whatsapp = false)
        assertEquals(own, receiptsFrom(own.text()))
        assertEquals(listOf(true, false, true), own.run { listOf(prints, whatsapps, emails) })
        assertEquals(Receipts(false), own.forRetail(false))
    }

    @Test fun anOldBackupStillLoads() {
        // Rows as they were before this version: no phone, no e-mail, and no newer tables.
        val rows = listOf(listOf(listOf("m", "Mary", 5L))) + SHOP_TABLES.drop(1).map { emptyList() }
        assertEquals(mapOf("m" to Customer("m", "Mary", 5)), shopFrom(rows).customers)
    }
}
