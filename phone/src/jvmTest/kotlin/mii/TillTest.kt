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

    @Test fun cash_that_moves_syncs_and_only_an_admin_reaches_fi() {
        val (a, b) = shared()
        now { a.till.save(a.till.shop.startShift(10_000, a.till.stamp())) }
        now { a.till.moveCash(-6000, "To the bank", "") }
        sync(a, b)
        assertEquals(a.till.shop.cash, b.till.shop.cash)
        assertEquals(-6000L, b.till.shop.cash.values.single().amount)
        now { a.till.cancelCash(a.till.shop.cash.keys.single()) }
        sync(a, b)
        assertTrue(b.till.shop.cash.values.single().cancelled)
        val kept = a.till.shop.cash
        a.restart()
        assertEquals(kept, a.till.shop.cash)
        now { a.till.signIn(a.till.users.single(), "1234") }
        assertFalse(now { a.till.fiStatus() }.connected)
        assertEquals("Test books", now { a.till.fiConnect(" fi://link?x ", true, false, false) }.name)
        assertEquals("fi://link?x", world.fiLinks.single()["link"])
        val day = Span(Period.DAY, 0, 86_400_000, "", "")
        now { a.till.fiReport(day) }
        assertEquals("day", world.fiReport!!["period"])
        assertFailsWith<IllegalArgumentException> { now { a.till.fiReport(day.copy(period = Period.ALL)) } }
        val john = now { a.till.addUser("John", "1111") }
        now { a.till.signIn(john, "1111") }
        for (act in listOf<suspend () -> Any?>({ a.till.fiStatus() }, { a.till.fiConnect("x", true, true, true) }, { a.till.fiDisconnect() }, { a.till.fiReport(day) }, { a.till.cancelCash(kept.keys.single()) }))
            assertFailsWith<IllegalArgumentException> { now { act() } }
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

    /** Mary, who can be reached, and a bill that she still owes. */
    private fun TestPhone.owed(): Sale {
        val mary = customer("Mary")
        now { till.save(till.shop.saveContact(mary, "0977123456", "mary@example.com")) }
        tap(mary)
        now { till.pay(open(mary)!!, UNPAID) }
        return till.shop.unpaidSales.last()
    }

    @Test fun a_split_payment_reaches_the_other_phone_and_survives_a_restart() {
        val (a, b) = shared()
        now { a.till.save(a.till.shop.saveMethod(PayMethod("m", PayType.MOBILE, "Airtel", "", "0977"))) }
        a.tap()
        val parts = listOf(Payment("cash", 500), Payment("m", 1000))
        assertNotNull(now { a.till.pay(a.open()!!, parts) })
        sync(a, b)
        b.restart()
        assertEquals(parts, b.till.shop.sales.values.single().parts)
        assertEquals(a.till.shop.sales, b.till.shop.sales)
    }

    @Test fun only_an_admin_changes_bills_buys_and_decides() {
        val p = phone()
        p.menu()
        val bill = p.owed()
        val john = now { p.till.addUser("John", "1111") }
        assertEquals(listOf("Mary" to true, "John" to false), p.till.users.map { it.name to it.admin })
        now { p.till.spend("Food", "", 500, "cash") }
        now { p.till.buy("", "", listOf(PurchaseLine("Coke", "Coke", "Nos", 2, 100)), "cash") }
        now { p.till.signIn(john, "1111") }
        val lines = bill.lines.map { it.copy(qty = 5) }
        val before = p.till.shop
        val mary = p.till.users.first()
        for (act in listOf<suspend () -> Any?>(
            { p.till.editBill(bill, lines) }, { p.till.buy("", "", listOf(PurchaseLine("Coke", "Coke", "Nos", 1, 1)), "cash") }, { p.till.cancelPurchase(before.purchases.keys.single()) },
            { p.till.cancelExpense(before.expenses.keys.single()) }, { p.till.setReceipts(Receipts(true)) }, { p.till.addUser("Eve", "2222") }, { p.till.setPin(mary, "0000") },
            { p.till.removeUser(mary) }, { p.till.setAdmin(john, true) },
        )) assertEquals("Only an admin can do this", assertFailsWith<IllegalArgumentException> { now { act() } }.message)
        assertEquals(before, p.till.shop)
        // What everyone at the till does.
        now { p.till.spend("Transport", "", 500, "cash") }
        now { p.till.setPin(john, "3333") }
        assertTrue(now { p.till.settle(bill, listOf(Payment("cash", bill.total))) })
        p.restart()
        assertEquals(listOf(true, false), p.till.users.map { it.admin })
        now { p.till.signIn(p.till.users.first(), "1234") }
        for (act in listOf<suspend () -> Any?>({ p.till.removeUser(mary) }, { p.till.setAdmin(mary, false) })) assertFailsWith<IllegalArgumentException> { now { act() } }
        now { p.till.setAdmin(john, true); p.till.setAdmin(mary, false) }
        assertFalse(p.till.isAdmin)
    }

    @Test fun who_used_the_phone_before_this_version_stays_an_admin() {
        val p = TestPhone(folder.resolve("old.db"), world)
        now {
            p.sql(migrate(0).filter { s -> MIGRATIONS.drop(5).flatten().none { it == s.text } && "user_version" !in s.text } + Sql("schema", "PRAGMA user_version = 5"))
            p.sql(listOf(Sql("user", "INSERT INTO user VALUES ('u', 'Old', 'u', 'x')"), Sql("customer", "INSERT INTO customer VALUES ('m', 'Mary', 5), ('walk-in', 'Walk-in', 0)")))
            p.till.open()
        }
        assertEquals(User("u", "Old", "u", "x", true), p.till.users.single())
        assertEquals(Customer("m", "Mary", 5), p.till.shop.customers["m"])
        assertFalse(p.till.receipts.retail)
    }

    @Test fun a_bill_that_two_phones_change_has_both_changes() {
        val (a, b) = shared()
        val bill = a.owed()
        now { b.till.addFirstUser("Jane", "1111") }
        now { a.till.save(a.till.shop.saveItem(Item("", "Pie", "Food", "Nos", 1000))) }
        sync(a, b)
        val pie = Line("Pie", "Pie", "Nos", 1000, 1)
        assertTrue(now { a.till.editBill(bill, bill.lines + pie) })
        assertTrue(now { b.till.editBill(b.till.shop.sales.getValue(bill.id), bill.lines.map { it.copy(qty = 3) }) })
        sync(a, b)
        sync(a, b)
        assertEquals(a.till.shop.sales, b.till.shop.sales)
        assertEquals(mapOf("Coke" to 3, "Pie" to 1), a.till.shop.sales.getValue(bill.id).lines.associate { it.code to it.qty })
        assertEquals(a.till.shop.stock().map { it.balance }, b.till.shop.stock().map { it.balance })
        assertFalse(now { a.till.editBill(bill, bill.lines) }, "It is not what this person was looking at any more")
    }

    @Test fun a_live_link_follows_its_bill_and_nobody_elses() {
        val p = phone()
        p.menu()
        val mary = p.customer("Mary")
        p.tap(mary)
        val link = now { p.till.liveLink(p.open(mary)!!) }!!
        assertTrue(Regex("/b/[^#]+#.+").matches(link.path))
        fun shown() = billFrom(p.fromJson(world.reports.getValue(link.id).substringAfter("|")))
        assertEquals(1500, shown().total)
        p.run()
        val made = world.changes
        p.tap(mary)
        p.run()
        assertEquals(3000, shown().total)
        assertEquals(made + 1, world.changes)
        assertEquals(link.id, now { p.till.liveLink(p.open(mary)!!) }!!.id, "The link that the customer has stays the same")
        // Offline it waits, also when the app was closed meanwhile.
        p.online = false
        p.tap(mary)
        p.wait(2_000)
        assertEquals(3000, shown().total)
        p.restart()
        p.online = true
        p.till.wake()
        p.run()
        assertEquals(4500, shown().total)
        p.pay(p.open(mary)!!)
        p.run()
        assertEquals(BillState.PAID, shown().state)
        val sale = p.till.shop.sales.values.single()
        now { p.till.stopLink(p.till.linkOf(sale)!!) }
        assertTrue(world.reports.isEmpty())
        assertNull(p.till.linkOf(sale))
        p.restart()
        assertTrue(p.till.links.isEmpty())
    }

    @Test fun a_link_stops_when_its_bill_goes_to_somebody_else() {
        val p = phone()
        p.menu()
        val (mary, john) = listOf(p.customer("Mary"), p.customer("John"))
        p.tap()
        val walkIn = now { p.till.liveLink(p.open()!!) }!!
        now { p.till.save(p.till.shop.assign(walkIn.saleId, mary)) }
        p.run()
        assertTrue(walkIn.id in world.reports, "The walk-in only got a name")
        assertEquals(mary, p.till.links.getValue(walkIn.saleId).customerId)
        now { p.till.save(p.till.shop.assign(walkIn.saleId, john)) }
        assertNull(p.till.linkOf(p.open(john)!!))
        p.run()
        assertTrue(world.reports.isEmpty())
        // A link that the server dropped is forgotten, and the next one is new.
        val next = now { p.till.liveLink(p.open(john)!!) }!!
        world.reports.clear()
        p.tap(john)
        p.run()
        assertTrue(p.till.links.isEmpty())
        assertNotEquals(next.secret, now { p.till.liveLink(p.open(john)!!) }!!.secret)
    }

    @Test fun a_receipt_goes_out_once_after_the_time_to_undo() {
        val (a, _) = shared()
        val bill = a.owed()
        now { a.till.settle(bill, listOf(Payment("cash", bill.total))) }
        a.online = false
        now { a.till.mailReceipt(a.till.shop.sales.getValue(bill.id)) }
        a.wait(11_000)
        assertTrue(world.emails.isEmpty())
        a.restart()
        a.online = true
        a.till.sharer.soon(0)
        a.run()
        // The answer is lost, so the phone asks again.
        a.during = { error("The connection broke") }
        a.till.wake()
        a.run()
        assertEquals(1, a.till.mails.size)
        a.wait(60_000)
        assertTrue(a.till.mails.isEmpty())
        val mail = world.emails.values.single()
        assertEquals(bill.customerId to listOf(bill.id), mail["customer"] to mail["sales"])
        assertTrue(java.util.Base64.getDecoder().decode(mail["pdf"] as String).decodeToString().startsWith("%PDF-"))
    }

    @Test fun an_undone_payment_sends_no_receipt_and_a_refusal_is_told() {
        val (a, _) = shared()
        val bill = a.owed()
        fun pay() = now { a.till.settle(a.till.shop.sales.getValue(bill.id), listOf(Payment("cash", bill.total))); a.till.mailReceipt(a.till.shop.sales.getValue(bill.id)) }
        pay()
        now { a.till.save(a.till.shop.unsettle(bill.id)) }
        a.wait(11_000)
        assertTrue(a.till.mails.isEmpty())
        pay()
        a.till.sharer.soon(0)
        a.run()
        world.refuseEmail = mapOf("message" to "This customer has no e-mail address.")
        a.wait(11_000)
        assertEquals("No receipt went to Mary. This customer has no e-mail address.", a.said.last())
        assertTrue(a.till.mails.isEmpty() && world.emails.isEmpty())
    }

    @Test fun each_customer_hears_what_became_of_their_email() {
        val (a, _) = shared()
        val letters = (1..23).map { Letter("k$it", "c$it", listOf("s$it"), "", "%PDF-".encodeToByteArray()) }
        assertEquals(23, now { a.till.email(letters) }.count { it.sent })
        assertEquals(23, now { a.till.email(letters) }.count { it.sent })
        assertEquals(23, world.emails.size)
        a.online = false
        assertTrue(now { a.till.email(letters) }.all { !it.sent && it.wait })
        a.online = true
        world.mayEmail = false
        assertTrue(now { a.till.email(letters.take(1)) }.all { !it.sent && !it.wait && it.problem.startsWith("This server") })
    }

    @Test fun receipt_settings_and_links_stay_on_this_phone() {
        val a = phone("Android")
        a.menu()
        now { a.till.setReceipts(Receipts(true, print = false)) }
        a.tap()
        now { a.till.liveLink(a.open()!!) }
        now { a.till.startSharing("Test shop", "Till") }
        a.restart()
        assertEquals(Receipts(true, print = false), a.till.receipts)
        assertEquals(1, a.till.links.size)
        assertTrue(a.till.rules.let { a.till.sharer.soon(0); a.run(); a.till.rules.email })
        val backup = now { a.till.backup() }
        assertFalse(a.till.links.values.single().secret in backup)
        now { a.till.leaveTeam() }
        assertFalse(a.till.rules.email)
        assertEquals(Receipts(true, print = false), a.till.receipts)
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

    // Setting up

    private val TestPhone.door get() = till.door

    @Test fun a_computer_registers_a_shop_and_sells_only_after_it_synced() {
        val p = phone("Computer").also { it.mustShare = true }
        assertEquals(Door.WELCOME, p.door)
        assertFails { now { p.till.register("Shop", true, "USD", "Mary", "12") } }
        assertNull(p.till.team, "No shop is made for someone who can't get in")
        now { p.till.register("Shop", true, "USD", "Mary", "1234") }
        assertEquals(Door.CODE, p.door)
        assertTrue(p.till.receipts.retail)
        now { p.till.codeKept() }
        p.online = false
        p.run()
        assertEquals(Door.SYNC, p.door)
        p.restart()
        assertEquals(Door.LOCKED, p.door)
        now { p.till.signIn(p.till.users.single(), "1234") }
        assertEquals(Door.SYNC, p.door, "Closing the app is no way around it")
        p.online = true
        p.till.sharer.soon(0)
        p.run()
        assertEquals(Door.OPEN, p.door)
        assertEquals("Mary's Computer", world.names.values.single())
        // From now on it sells without a connection, also after it was closed.
        p.online = false
        p.restart()
        now { p.till.signIn(p.till.users.single(), "1234") }
        assertEquals(Door.OPEN, p.door)
    }

    @Test fun a_computer_that_leaves_its_shop_keeps_its_sales_and_has_to_connect_again() {
        val p = phone("Computer").also { it.mustShare = true }
        now { p.till.joinSharing("12345678", "Computer"); p.till.addFirstUser("Mary", "1234") }
        p.run()
        now { p.till.save(p.till.shop.saveItem(Item("", "Coke", "Drinks", "Nos", 1500))) }
        p.tap()
        val before = p.till.shop
        now { p.till.leaveTeam() }
        assertEquals(Door.WELCOME, p.door)
        assertEquals(before, p.till.shop)
        now { p.till.joinSharing("12345678", "Computer") }
        assertEquals(Door.SYNC, p.door)
        p.run()
        assertEquals(Door.OPEN, p.door)
        assertEquals(before.sales.keys, p.till.shop.sales.keys)
    }

    @Test fun a_phone_may_go_on_alone_with_a_backup() {
        val old = phone("Old").also { it.menu(); it.tap(); it.pay(it.open()!!) }
        val p = phone("New")
        assertEquals(Door.WELCOME, p.door)
        now { p.till.restore(p.till.readBackup(old.till.backup())) }
        assertEquals(Door.PERSON, p.door)
        now { p.till.addFirstUser("Mary", "1234") }
        assertEquals(Door.OPEN, p.door)
        assertEquals(old.till.shop.sales, p.till.shop.sales)
        // Who sells already is not stopped by sharing.
        now { p.till.startSharing("Shop", "Phone") }
        assertEquals(Door.OPEN, p.door)
    }

    @Test fun a_device_from_before_there_was_a_setup_is_never_stopped() {
        for (computer in listOf(false, true)) {
            val p = phone("Old$computer").also { it.mustShare = computer }
            p.menu()
            p.tap()
            // The version before this one did not write this.
            now { p.sql(listOf(Sql("setting", "DELETE FROM setting WHERE name = 'setup'"))) }
            p.restart()
            assertEquals(Door.LOCKED, p.door)
            now { p.till.signIn(p.till.users.single(), "1234") }
            assertEquals(Door.OPEN, p.door)
            assertEquals(1, p.open()!!.lines.single().qty)
            now { p.till.startSharing("Shop", "Till") }
            assertEquals(Door.OPEN, p.door)
            p.run()
            now { p.till.leaveTeam() }
            p.restart()
            now { p.till.signIn(p.till.users.single(), "1234") }
            assertEquals(Door.OPEN, p.door)
        }
    }

    @Test fun only_sales_that_the_server_does_not_have_count_as_not_synced() {
        val p = phone()
        p.menu()
        now { p.till.startSharing("Shop", "Till") }
        p.run()
        assertEquals(0, unsyncedSales(p.till.shop, p.till.sync))
        p.online = false
        p.tap()
        assertEquals(0, unsyncedSales(p.till.shop, p.till.sync), "A walk-in's open sale stays on its phone")
        assertEquals(1, heldSales(p.till.shop))
        p.pay(p.open()!!)
        assertEquals(1, unsyncedSales(p.till.shop, p.till.sync))
        p.online = true
        p.till.sharer.soon(0)
        p.run()
        assertEquals(0, unsyncedSales(p.till.shop, p.till.sync))
    }

    @Test fun an_invitation_is_only_taken_from_this_server() {
        val here = "https://mii.bantoo.app"
        assertEquals("https://mii.bantoo.app/pos#join=12345678", inviteLink(here, "1234 5678"))
        assertEquals("12345678", inviteIn(inviteLink(here, "12345678"), here))
        assertEquals("12345678", inviteIn(" 12345678 ", here))
        assertNull(inviteIn("6001234567890", here))
        assertNull(inviteIn("https://mii.bantoo.app/", here))
        assertNull(inviteIn("https://mii.bantoo.app/pos#join=123456789", here))
        assertFails { inviteIn("https://shop.example.com/pos#join=12345678", here) }
    }

    @Test fun a_qr_code_can_be_read_by_others() {
        for (n in 1..106) {
            val text = "https://mii.bantoo.app/pos#join=12345678?é".let { t -> generateSequence(0) { it + 1 }.map { t[it % (t.length - 1)] }.take(n).joinToString("") }
            val code = qrOf(text)
            val read = com.google.zxing.qrcode.decoder.Decoder().decode(Array(code.size) { y -> BooleanArray(code.size) { x -> code[x, y] } })
            assertEquals(text, read.text)
            assertEquals("M", read.ecLevel)
            assertEquals(0, read.errorsCorrected)
            val drawn = code.runs().flatMap { (x, y, many) -> (x until x + many).map { it to y } }.toSet()
            for (y in 0 until code.size) for (x in 0 until code.size) assertEquals(code[x, y], (x to y) in drawn)
        }
        assertFails { qrOf("x".repeat(107)) }
    }

    @Test fun what_is_new_in_this_version_survives_a_restart_a_backup_and_goes_to_the_other_phone() {
        val (a, b) = shared()
        val bill = a.owed()
        now {
            a.till.settle(bill, listOf(Payment("cash", 500)))
            a.till.saveCredit(bill.customerId, 10_000, 14)
            a.till.save(a.till.shop.saveContact(bill.customerId, "+260 977 123456", "mary@example.com"))
            a.till.buy("Metro", "", listOf(PurchaseLine("Coke", "Coke", "Nos", 10, 900)), UNPAID)
            val bought = a.till.shop.purchases.keys.single()
            a.till.payPurchase(bought, "cash", 1_000)
            a.till.attach(bought, "data:image/jpeg;base64,AAAA")
            a.till.saveSupplier("Metro", "Metro", "0977", "", "")
            a.till.returnGoods(bought, listOf(PurchaseLine("Coke", "Coke", "Nos", 1, 900)), UNPAID)
            a.till.lose("Coke", 1, "Damaged", "")
            a.till.saveLow("Coke", 5, 12)
            a.till.finishCount(Count("C", a.till.user!!.name, a.now(), null, listOf(Counted("Coke", 7, a.now()))))
        }
        sync(a, b)
        sync(a, b)
        val shop = a.till.shop
        assertEquals(bill.total - 500, shop.sales.getValue(bill.id).due)
        fun Shop.shared() = copy(customers = customers.mapValues { it.value.copy(lastUsed = 0) })
        assertEquals(shop.shared(), b.till.shop.shared())
        assertEquals(shop, a.till.readBackup(now { a.till.backup() }).shop)
        a.restart()
        assertEquals(shop, a.till.shop)
        // Whoever is no admin counts, and an admin approves.
        now { b.till.addFirstUser("Jane", "1111"); b.till.addUser("John", "2222"); b.till.signIn(b.till.users.last(), "2222") }
        now { b.till.finishCount(Count("D", "John", b.now(), null, listOf(Counted("Coke", 3, b.now())))) }
        assertEquals(CountState.WAITING, b.till.shop.counts.getValue("D").state)
        assertEquals(7, b.till.shop.stock().single { it.item.code == "Coke" }.balance)
        assertFailsWith<IllegalArgumentException> { now { b.till.approveCount("D") } }
    }
}
