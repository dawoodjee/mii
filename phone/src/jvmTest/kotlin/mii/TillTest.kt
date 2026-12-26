package mii

import java.nio.file.Files
import kotlin.test.*

/** The till as the native apps will run it: on a real SQLite file, and against a server that answers in JSON. */
class TillTest {
    private val folder = Files.createTempDirectory("till").toFile()
    private val world = TestServer()

    @AfterTest fun clean() { folder.deleteRecursively() }

    private fun phone(name: String = "Android") = TestPhone(folder.resolve("$name.db"), world, name).also { p -> now { p.till.open() } }

    private fun TestPhone.menu() = now {
        till.addFirstUser("Mary", "1234")
        till.save(till.shop.saveItem(Item("", "Coke", "Drinks", "Nos", 1500)))
        till.save(till.shop.saveMethod(PayMethod("cash", PayType.CASH)))
    }

    private fun TestPhone.tap(customer: String = WALK_IN) = now { till.save(till.shop.change(customer, "Coke", 1, till.stamp())) }
    private fun TestPhone.pay(sale: Sale) = now { till.pay(sale, "cash") }
    private fun TestPhone.open(customer: String = WALK_IN) = till.shop.openSale(customer)

    @Test fun a_new_phone_is_ready_to_sell() {
        val p = phone()
        assertEquals("Walk-in", p.till.shop.customers.getValue(WALK_IN).name)
        assertEquals("ZMW", p.till.rules.currency)
        assertNull(p.till.user)
    }

    @Test fun everything_is_still_there_after_the_app_was_closed() {
        val p = phone()
        p.menu()
        repeat(2) { p.tap() }
        p.pay(p.open()!!)
        p.tap()
        val before = p.till.shop
        p.restart()
        assertEquals(before, p.till.shop)
        assertEquals(listOf("Mary"), p.till.users.map { it.name })
        assertNull(p.till.user, "Everyone has to enter their PIN again")
        assertEquals(1, p.open()!!.lines.single().qty)
    }

    @Test fun a_sale_that_could_not_be_stored_is_not_shown_as_sold() {
        val p = phone()
        p.menu()
        p.tap()
        val before = p.till.shop
        p.full = true
        assertFails { p.pay(p.open()!!) }
        assertEquals(before, p.till.shop)
        p.full = false
        p.restart()
        assertEquals(before, p.till.shop)
    }

    @Test fun a_pin_is_stored_the_same_way_as_in_the_browser() {
        // Made by a browser's own crypto.subtle, with the settings in Files.kt.
        assertEquals("55200acfa356f58a835ee45d5342cabe96948719493cb264f8f9098849c2e31f", now { phone().hashPin("1234", "salt-1") })
    }

    @Test fun only_the_right_pin_signs_in() {
        val p = phone()
        p.menu()
        p.till.signOut()
        val mary = p.till.users.single()
        assertFalse(now { p.till.signIn(mary, "4321") })
        assertNull(p.till.user)
        assertTrue(now { p.till.signIn(mary, "1234") })
        now { p.till.setPin(mary, "9999") }
        p.restart()
        assertFalse(now { p.till.signIn(p.till.users.single(), "1234") })
        assertTrue(now { p.till.signIn(p.till.users.single(), "9999") })
        assertFailsWith<IllegalArgumentException> { now { p.till.addUser("mary", "1111") } }
        assertFailsWith<IllegalArgumentException> { now { p.till.addUser("John", "12") } }
    }

    @Test fun two_phones_see_each_others_sales() {
        val (a, b) = shared()
        a.tap()
        a.pay(a.open()!!)
        a.run()
        b.online = false
        b.tap()
        b.pay(b.open()!!)
        b.till.sharer.soon(0)
        b.run()
        assertEquals("No connection.", b.till.sharer.problem)
        assertEquals(1, b.till.shop.sales.size)
        b.restart()
        b.online = true
        sync(b, a)
        assertNull(b.till.sharer.problem)
        assertEquals(2, a.till.shop.sales.size)
        assertEquals(a.till.shop.sales, b.till.shop.sales)
        assertEquals(0, waiting(b.till.shop, b.till.sync).size)
        assertTrue("changed" in a.said)
    }

    @Test fun a_lost_answer_does_not_count_a_sale_twice() {
        val (a, b) = shared()
        val john = b.customer("John")
        sync(b, a)
        a.tap(john)
        a.during = { error("The connection broke") }
        a.run()
        a.tap(john)
        a.restart()
        sync(a, b)
        assertEquals(2, b.open(john)!!.lines.single().qty)
    }

    @Test fun a_tap_while_the_server_answers_is_kept() {
        val (a, b) = shared()
        val john = a.customer("John")
        a.tap(john)
        a.during = { a.tap(john) }
        sync(a, b)
        assertEquals(2, a.open(john)!!.lines.single().qty)
        assertEquals(2, b.open(john)!!.lines.single().qty)
    }

    @Test fun a_sale_that_another_phone_changed_is_not_closed() {
        val (a, b) = shared()
        val john = a.customer("John")
        a.tap(john)
        sync(a, b)
        val shown = a.open(john)!!
        b.tap(john)
        sync(b, a)
        assertNull(a.pay(shown))
        assertTrue(a.open(john)!!.isOpen)
        assertNotNull(a.pay(a.open(john)!!))
    }

    @Test fun a_removed_phone_keeps_its_sales() {
        val (a, _) = shared()
        a.tap()
        a.pay(a.open()!!)
        world.remove(a.till.team!!.token)
        a.till.sharer.soon(0)
        a.run()
        assertNull(a.till.team)
        assertTrue("cut off from Test shop" in a.said)
        a.restart()
        assertNull(a.till.team)
        assertEquals(1, a.till.shop.sales.size)
    }

    @Test fun users_can_be_removed_from_the_server_once() {
        val (a, _) = shared()
        world.forgetUsers = "first"
        a.till.sharer.soon(0)
        a.run()
        assertTrue(a.till.users.isEmpty())
        assertNull(a.till.user)
        now { a.till.addFirstUser("Jane", "1111") }
        a.restart()
        a.till.sharer.soon(0)
        a.run()
        assertEquals(listOf("Jane"), a.till.users.map { it.name })
    }

    @Test fun use_is_only_counted_when_the_shop_agreed() {
        val (a, _) = shared()
        a.till.note("Sell")
        a.till.sharer.soon(0)
        a.run()
        assertNull(world.lastUse)
        world.plan = mapOf("plan" to "Free", "analysed" to "Everything")
        a.till.sharer.soon(0)
        a.run()
        a.till.note("Sell")
        a.till.sharer.soon(0)
        a.run()
        assertEquals(mapOf("Sell" to 1L), (world.lastUse as Map<*, *>)["counts"])
    }

    @Test fun what_the_server_says_about_erpnext_is_understood() {
        val (a, _) = shared()
        val team = a.till.team!!
        val none = now { a.till.server.erpStatus(team) }
        assertFalse(none.connected)
        assertTrue(none.here)
        assertEquals("", none.company)
        world.erpnext = mapOf(
            "connected" to true, "here" to false, "url" to "https://shop.example.com", "company" to "Shop", "problem" to null, "sent" to 3, "waiting" to 1,
            "failed" to listOf(mapOf("kind" to "sale", "id" to "S-1", "error" to "No stock")), "price_list" to "Standard Selling", "warehouse" to null,
        )
        val erp = now { a.till.server.erpStatus(team) }
        assertEquals(listOf("Shop", null, 3, 1, "Standard Selling", null), listOf(erp.company, erp.problem, erp.sent, erp.waiting, erp.priceList, erp.warehouse))
        assertEquals("No stock", erp.failed.single().error)
        world.erpnext = mapOf("warehouses" to listOf("Shop", "Store"))
        assertEquals(listOf("Shop", "Store"), now { a.till.server.erpStock(team, true, null) }.choices)
    }

    @Test fun a_backup_brings_the_shop_to_another_phone() {
        val a = phone("Android")
        a.menu()
        a.tap()
        a.pay(a.open()!!)
        a.tap()
        val b = phone("iPhone")
        now { b.till.restore(b.till.readBackup(a.till.backup())) }
        assertEquals(a.till.shop, b.till.shop)
        b.restart()
        assertEquals(a.till.shop, b.till.shop)
        for (bad in listOf("", "{}", "[1]", """{"tables":{"item":[[1]]}}""")) assertFailsWith<IllegalArgumentException> { b.till.readBackup(bad) }
    }

    private fun TestPhone.customer(name: String): String = now { till.stamp().also { till.save(till.shop.addCustomer(name, it)) }.id }

    /** Lets the phones exchange with the server in turn, until each has had the other's news. */
    private fun sync(vararg phones: TestPhone) = repeat(2) { for (p in phones) { p.till.sharer.soon(0); p.run() } }

    private fun shared(): Pair<TestPhone, TestPhone> {
        val a = phone("Android")
        a.menu()
        now { a.till.startSharing("Test shop", "Till") }
        val b = phone("iPhone")
        assertFailsWith<Refused> { now { b.till.joinSharing("00000000", "Waiter") } }
        now { b.till.joinSharing("12345678", "Waiter") }
        sync(a, b)
        assertEquals(a.till.shop.items, b.till.shop.items)
        return a to b
    }
}
