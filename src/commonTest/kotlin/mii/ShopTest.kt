package mii

import kotlin.test.*

class ShopTest {
    private var n = 0
    private fun at(time: Long) = Stamp("id${++n}", time, "Adam")
    private val coke = Item("COKE", "Coke", "Drinks", "Nos", 1500)
    private val nshima = Item("NSH", "Nshima", "Food", "Plate", 4550)
    private val shop = Shop()
        .copy(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"), "m" to Customer("m", "Mary")))
        .saveItem(coke).saveItem(nshima)

    @Test fun firstTapAddsOneAndTheNextAddsAnother() {
        var s = shop.change("m", "COKE", 1, at(1))
        assertEquals(1, s.openSale("m")!!.lines.single().qty)
        s = s.change("m", "COKE", 1, at(2)).change("m", "NSH", 1, at(3))
        assertEquals(3000 + 4550, s.openSale("m")!!.total)
        assertEquals(1, s.openSales.size)
    }

    @Test fun removingTheLastItemRemovesTheSaleAndReturnsStock() {
        val s = shop.change("m", "COKE", 1, at(1)).change("m", "COKE", -1, at(2))
        assertNull(s.openSale("m"))
        assertEquals(0, s.stock(0).first { it.item.code == "COKE" }.sold)
        assertSame(s, s.change("m", "COKE", -1, at(3)))
    }

    @Test fun customerGetsTheirUnclosedSaleBackAndANewOneAfterPaying() {
        var s = shop.change("m", "COKE", 1, at(1)).change(WALK_IN, "NSH", 1, at(2))
        val first = s.openSale("m")!!.id
        s = s.change("m", "NSH", 1, at(3))
        assertEquals(first, s.openSale("m")!!.id)
        s = s.pay(first, 4)
        assertNull(s.openSale("m"))
        assertFailsWith<IllegalArgumentException> { s.pay(first, 5) }
        assertNotEquals(first, s.change("m", "COKE", 1, at(6)).openSale("m")!!.id)
    }

    @Test fun undoingAPaymentJoinsASaleStartedSince() {
        var s = shop.change("m", "COKE", 2, at(1))
        val id = s.openSale("m")!!.id
        s = s.pay(id, 2).change("m", "COKE", 1, at(3)).reopen(id)
        assertEquals(3, s.openSales.single().lines.single().qty)
    }

    @Test fun walkInSaleCanBePutUnderAName() {
        val s = shop.change(WALK_IN, "COKE", 1, at(1)).change("m", "COKE", 1, at(2))
        val moved = s.assign(s.openSale(WALK_IN)!!.id, "m")
        assertNull(moved.openSale(WALK_IN))
        assertEquals(2, moved.openSale("m")!!.lines.single().qty)
        assertEquals(2, moved.stock(0).first { it.item.code == "COKE" }.sold)
    }

    @Test fun priceChangeLeavesLinesAlreadySoldAlone() {
        val s = shop.change("m", "COKE", 1, at(1)).setOpening("COKE", 10, 900, 2000, at(2))
        assertEquals(1500, s.openSale("m")!!.total)
        assertEquals(2000, s.change(WALK_IN, "COKE", 1, at(3)).openSale(WALK_IN)!!.total)
    }

    @Test fun balanceCountsFromTheLatestOpening() {
        var s = shop.setOpening("COKE", 24, 900, 1500, at(10)).change("m", "COKE", 4, at(11))
        assertEquals(StockLine(s.items["COKE"]!!, 24, 4), s.stock(0).first { it.item.code == "COKE" })
        s = s.setOpening("COKE", 30, 900, 1500, at(20)).change("m", "COKE", 1, at(21))
        assertEquals(29, s.stock(0).first { it.item.code == "COKE" }.balance)
        assertNull(s.stock(0).first { it.item.code == "NSH" }.balance)
    }

    @Test fun paidSinceLeavesOutYesterdayAndOpenSales() {
        var s = shop.change("m", "COKE", 1, at(1))
        s = s.pay(s.openSale("m")!!.id, 50).change("m", "COKE", 2, at(100))
        s = s.pay(s.openSale("m")!!.id, 101).change("m", "NSH", 1, at(102))
        assertEquals(3000, s.paidSince(100).sumOf { it.total })
    }

    @Test fun customersAreUniqueByNameAndOpenSalesComeFirst() {
        assertFailsWith<IllegalArgumentException> { shop.addCustomer(" mary ", at(1)) }
        assertFailsWith<IllegalArgumentException> { shop.addCustomer("  ", at(1)) }
        val s = shop.addCustomer("Ben", at(5)).change("m", "COKE", 1, at(1))
        assertEquals(listOf("Walk-in", "Mary", "Ben"), s.customerPills().map { it.name })
    }

    @Test fun itemsGetACodeAndShareCategorySpelling() {
        val s = shop.saveItem(Item("", " Fanta ", "drinks", "", 1500))
        assertEquals(Item("ITEM-003", "Fanta", "Drinks", "Nos", 1500), s.items["ITEM-003"])
        assertFailsWith<IllegalArgumentException> { shop.saveItem(Item("", "", "Food", "", 1)) }
    }

    @Test fun money() {
        assertEquals("K1,234,567.05", formatMoney(123456705))
        assertEquals("K25", formatMoney(2500))
        assertEquals(125050, parseMoney("1,250.5"))
        for (bad in listOf("", "abc", "-5", "1.234", ".")) assertNull(parseMoney(bad))
    }

    @Test fun savingWritesOnlyWhatChanged() {
        val s = shop.change("m", "COKE", 1, at(1))
        val sql = changes(shop, s)
        assertEquals(setOf("customer", "sale", "sale_item", "stock_move"), sql.map { it.table }.toSet())
        assertTrue(changes(s, s).isEmpty())
    }

    @Test fun exportUsesErpnextNames() {
        var s = shop.setOpening("COKE", 24, 900, 1500, at(1)).change("m", "COKE", 2, at(2))
        s = s.pay(s.openSale("m")!!.id, 3).change("m", "NSH", 1, at(4))
        val docs = erpnextDocs(s) { "2026-12-25" to "10:00:00" }
        val invoices = docs.getValue("Sales Invoice")
        assertEquals(listOf(1, 0), invoices.map { it["docstatus"] })
        assertEquals(1, invoices[0]["is_pos"])
        assertEquals(1, invoices[0]["update_stock"])
        assertEquals("Mary", invoices[0]["customer"])
        assertEquals("Opening Stock", docs.getValue("Stock Reconciliation").single()["purpose"])
    }
}
