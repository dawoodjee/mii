@file:OptIn(ExperimentalTestApi::class)

package mii

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import java.io.File
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.test.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

/** The screens as someone at the till uses them, on real SQLite and with the small server of the till's own tests. */
class ScreensTest {
    private val file = File.createTempFile("mii", ".db")
    private val world = TestServer()
    private var online = true
    private val sent = mutableListOf<Pair<String, ByteArray>>()
    /** What was handed to WhatsApp or the mail app, opened in the browser, and printed. */
    private val chats = mutableListOf<Pair<Chat, Parcel>>()
    private val opened = mutableListOf<String>()
    private val printed = mutableListOf<Pair<String, (Paper) -> ByteArray>>()
    /** How this app replaces itself, if it can, and what the server says about a newer one. */
    private var updates: Updates? = null
    private var news: Doc = emptyMap()
    private var asked = 0
    /** How much later it is than the clock says. */
    private var later = 0L
    private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val jobs = mutableListOf<CoroutineScope>()
    private val apps = mutableListOf<App>()

    private fun phone(database: File = file): Pair<Phone, App> {
        val scope = CoroutineScope(SupervisorJob() + thread).also { jobs += it }
        lateinit var phone: Phone
        val platform = object : JavaPlatform() {
            override val name = "Android"
            override val database = database.path
            override fun thumbnail(photo: ByteArray) = photo.takeIf { it.isNotEmpty() }
            override fun paper(photo: ByteArray, most: Int) = photo.takeIf { it.isNotEmpty() }
            override fun share(name: String, type: String, content: ByteArray, done: () -> Unit) { sent += name to content; done() }
            override fun shareText(text: String, done: () -> Unit) { sent += "text" to text.encodeToByteArray(); done() }
            override fun send(parcel: Parcel, app: Chat) { chats += app to parcel }
            override fun open(url: String): Boolean { opened += url; return true }
            override fun print(name: String, make: (Paper) -> ByteArray): Boolean { printed += name to make; return true }
            override val updates get() = this@ScreensTest.updates
            override suspend fun post(url: String, headers: Map<String, String>, body: String): Reply? {
                assertTrue(url.startsWith("$SERVER/api/method/mii.api."))
                if (!online) return null
                if (url.endsWith(".android_update")) { asked++; return Reply(200, phone.toJson(mapOf("message" to news))) }
                return Reply(200, phone.toJson(mapOf("message" to world.answer(url.substringAfterLast('.'), headers["X-Mii-Phone"], phone.fromJson(body)))))
            }
        }
        phone = Phone(platform, scope) { System.currentTimeMillis() + later }
        return phone to App(phone, scope).also { apps += it }
    }

    @AfterTest
    fun stop() { jobs.forEach { it.cancel() }; thread.close(); file.delete() }

    private fun screen(app: App, width: Int = 390, height: Int = 760, test: suspend ComposeUiTest.() -> Unit) = runComposeUiTestOn(width, height) {
        setContent { CompositionLocalProvider(LocalDensity provides Density(2f)) { MiiApp(app) } }
        test()
    }

    private fun runComposeUiTestOn(width: Int, height: Int, test: suspend ComposeUiTest.() -> Unit) =
        runDesktopComposeUiTest(width * 2, height * 2) { test() }

    private fun ComposeUiTest.see(text: String) = waitUntil("$text to show", 10_000) { onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeUiTest.gone(text: String) = waitUntil("$text to go", 10_000) { onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isEmpty() }
    private fun ComposeUiTest.tap(text: String) { see(text); onAllNodes(hasText(text) and hasClickAction()).onLast().performClick() }
    /** Something to tap that says more than [text]. */
    private fun ComposeUiTest.tap2(text: String) { see(text); onAllNodes(hasText(text) and hasClickAction()).onFirst().performClick() }
    private fun ComposeUiTest.press2(text: String) { see(text); onNode(hasText(text) and hasClickAction()).performScrollTo().performClick() }
    private fun ComposeUiTest.press(label: String) {
        waitUntil("$label to show", 10_000) { onAllNodes(hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithContentDescription(label).performClick()
    }
    private fun ComposeUiTest.type(label: String, text: String) = onNodeWithContentDescription(label).run { performTextClearance(); performTextInput(text) }
    private fun ComposeUiTest.pin(digits: String) = digits.forEach { d -> onNode(hasText("$d") and hasClickAction() and hasAnyAncestor(hasStateDescriptionOf4)).performClick() }
    private val hasStateDescriptionOf4 = SemanticsMatcher("is the keypad") { it.config.getOrNull(SemanticsProperties.StateDescription)?.endsWith("of 4") == true }

    private fun ComposeUiTest.picture(name: String) {
        waitForIdle()
        val folder = File(System.getProperty("pictures")).apply { mkdirs() }
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(folder, "$name.png"))
    }

    /** To a till on this one phone, as after restoring a backup of a shop that was still empty. */
    private fun ComposeUiTest.alone(app: App = apps.last()) {
        see("Which shop is this for?")
        runBlocking { app.act { app.till.restore(Backup(app.till.shop, "ZMW")) }.join() }
        see("Add yourself to start selling.")
    }

    private fun ComposeUiTest.start(app: App = apps.last()) {
        alone(app)
        type("Your name", "Mary")
        pin("1234")
        onNode(hasText("Start") and hasClickAction()).performScrollTo().performClick()
        see("Add your menu")
    }

    /** A small menu, put there without the screens. */
    private fun menu(app: App) = runBlocking {
        app.act {
            var shop = app.till.shop
            for ((name, group, price) in listOf(
                Triple("Chicken & Chips", "Food", 8500L), Triple("Beef Burger", "Food", 9000L), Triple("Nshima with Bream", "Food", 7500L), Triple("Village Chicken", "Food", 12000L),
                Triple("T-Bone & Nshima", "Food", 11000L), Triple("Coke 500ml", "Drinks", 1500L), Triple("Mosi Lager", "Drinks", 2500L), Triple("Water 750ml", "Drinks", 1000L),
            )) shop = shop.saveItem(Item("", name, group, "Nos", price))
            shop = shop.saveMethod(PayMethod("cash", PayType.CASH)).saveMethod(PayMethod("airtel", PayType.MOBILE, "Airtel", "Mii Test", "0977000000"))
            app.till.save(shop.addCustomer("Table 4", Stamp("c1", 5, "Mary")))
        }.join()
    }

    @Test
    fun `from a new phone to the first paid sale`() {
        val (_, app) = phone()
        screen(app) {
            see("Which shop is this for?")
            picture("1-first")
            start()
            tap("Add item")
            type("Item name", "Coke 500ml")
            tap("Save")
            see("Enter the selling price")
            type("Selling price", "15")
            tap("Drinks")
            tap("Save")
            gone("New item")
            repeat(2) { tap("Coke 500ml") }
            see("K30")
            tap("Pay")
            see("How was K30 paid?")
            tap("Add payment method")
            tap("Save")
            see("How was K30 paid?")
            type("Cash received (optional)", "20")
            see("K10 short")
            tap("Cash")
            assertTrue(app.till.shop.sales.values.single().isOpen)
            type("Cash received (optional)", "50")
            see("Change K20")
            tap("Cash")
            see("Paid K30, Cash. Change K20")
        }
        val sale = app.till.shop.sales.values.single()
        assertEquals(3000, sale.total)
        assertEquals("Mary", sale.cashier)
        assertFalse(sale.isOpen)
        // Another start of the app reads the same from the phone's storage.
        val again = runBlocking { phone().second.also { while (!it.open) delay(10) } }
        assertEquals(app.till.shop, again.till.shop)
        assertNull(again.user)
    }

    @Test
    fun `only the right PIN opens the till, and it locks after five minutes away`() {
        val (_, app) = phone()
        screen(app) {
            start()
            app.lock()
            see("Enter your PIN")
            val key = onNode(hasText("5") and hasClickAction()).getBoundsInRoot()
            pin("1111")
            see("Wrong PIN")
            assertNull(app.user)
            assertEquals(key, onNode(hasText("5") and hasClickAction()).getBoundsInRoot())
            picture("2-lock")
            tap("Switch user")
            see("Only Mary uses this phone")
            tap("Close")
            pin("1234")
            see("Add your menu")
            app.wentAway()
            later += 4 * 60_000
            app.cameBack()
            assertNotNull(app.user)
            app.wentAway()
            later += 6 * 60_000
            app.cameBack()
            assertNull(app.user)
            see("Mary")
        }
    }

    @Test
    fun `a sale is kept for later, paid with mobile money and undone`() {
        val (_, app) = phone()
        screen(app) {
            start()
            menu(app)
            see("Popular")
            picture("3-popular")
            tap("Beef Burger")
            repeat(2) { tap("Coke 500ml") }
            see("K120")
            picture("4-sale")
            press("One less Coke 500ml")
            see("K105")
            tap("Later")
            see("Who is it for?")
            type("Name", "Joseph")
            tap("Continue")
            see("Kept open for Joseph")
            tap("Joseph")
            see("Total")
            tap("Pay")
            see("How was K105 paid?")
            picture("5-payment")
            tap("Airtel")
            see("Paid K105, Airtel")
            assertTrue(app.till.shop.openSales.isEmpty())
            picture("6-paid")
            tap("Undo")
            see("Total")
            assertEquals("Joseph", app.till.shop.run { customers.getValue(openSales.single().customerId).name })
            tap("Pay")
            tap("Unpaid")
            see("Unpaid: K105, Joseph")
            assertEquals(1, app.till.shop.unpaidSales.size)
        }
    }

    @Test
    fun `a walk-in who owes needs a name`() {
        val (_, app) = phone()
        screen(app) {
            start()
            menu(app)
            tap("Water 750ml")
            tap("Pay")
            tap("Unpaid")
            see("Who owes this?")
            tap("Table 4")
            see("Unpaid: K10, Table 4")
        }
    }

    @Test
    fun `swiping, two fingers and the list`() {
        val (_, app) = phone()
        screen(app) {
            start()
            menu(app)
            see("See all 5")
            onRoot().performTouchInput { swipeLeft(startX = width * .8f, endX = width * .2f, durationMillis = 100) }
            waitUntil { app.group == "Drinks" }
            assertTrue(app.till.shop.sales.isEmpty())
            see("Mosi Lager")
            onAllNodesWithText("Mosi Lager").onLast().performTouchInput { pinch(center, center, center + Offset(0f, 300f), center + Offset(0f, 60f)) }
            waitUntil { app.group == null }
            assertTrue(app.till.shop.sales.isEmpty())
            see("See all 5")
            tap("See all 5")
            waitUntil { app.group == "Food" }
            see("T-Bone & Nshima")
            picture("7-category")
            tap("List")
            waitUntil { app.asList }
            picture("8-list")
        }
        assertEquals("1", runBlocking { phone().first.recall("list") })
    }

    @Test
    fun `a new phone registers a shop, keeps the code, and sells once it synced`() {
        val (_, app) = phone()
        screen(app) {
            tap2("Register a new shop")
            tap("Continue")
            see("Enter the shop's name")
            type("Shop name", "Mango Market")
            tap("Restaurant")
            press("Currency: ZMW")
            tap("US dollar")
            see("US dollar (USD)")
            picture("2-register")
            tap("Continue")
            see("Set up your till")
            type("Your name", "Alex")
            pin("1234")
            picture("2-owner")
            tap("Register shop")
            see("ABCD EFGH 2345 6789")
            picture("2-recovery")
            assertEquals(Door.CODE, app.door)
            online = false
            tap("Send it to myself")
            assertTrue("ABCD EFGH 2345 6789" in sent.last().second.decodeToString())
            online = true
            tap("I’ve saved my code")
            see("All sales synced")
            picture("2-ready")
            tap("Start selling")
            see("Add your menu")
            assertEquals("USD", app.rules.currency)
            assertFalse(app.receipts.retail)
        }
    }

    @Test
    fun `a new phone joins by scanning, and waits for the first sync`() {
        val (_, app) = phone()
        screen(app) {
            tap2("Join a shop")
            see("Scan to join")
            picture("2-scan")
            testCamera("6001234567891")
            see("That is not an invitation to a shop")
            testCamera("https://shop.example.com/pos#join=12345678")
            see("That shop is on shop.example.com")
            testCamera("$SERVER/pos#join=87654321")
            see("That code is wrong")
            assertNull(app.team)
            testCamera("$SERVER/pos#join=12345678")
            see("INVITE ACCEPTED")
            online = false
            app.till.sharer.stop()
            type("Your name", "Ben")
            pin("2222")
            tap("Join shop")
            waitUntil { app.user != null }
            if (app.door == Door.SYNC) { see("Getting your shop"); picture("2-sync") }
            online = true
            runOnIdle { app.till.sharer.soon(0) }
            see("Your till is ready")
            tap("Start selling")
            see("Add your menu")
            waitUntil { world.names.values.singleOrNull() == "Ben's Android" || !online || world.names.isEmpty() }
        }
    }

    @Test
    fun `a link fills in the invitation and joins nothing by itself`() {
        val (_, app) = phone()
        app.openLink("mii://join/12345678")
        screen(app) {
            see("Enter invite code")
            onNodeWithContentDescription("Invite code").assertTextContains("12345678")
            waitForIdle()
            assertNull(app.team)
            tap("Continue")
            see("INVITE ACCEPTED")
            type("Your name", "Ben")
            pin("2222")
            tap("Join shop")
            tap("Start selling")
            runOnIdle { app.openLink("mii://join/12345678") }
            see("This phone is already in Test shop")
            runOnIdle { app.openLink("mii://join/1234567x"); app.openLink("mii://open"); app.openLink("https://example.com/12345678") }
            assertNull(app.setup.invitation)
        }
    }

    @Test
    fun `a recovery code is asked for where a shop comes back`() {
        val (_, app) = phone()
        screen(app) {
            tap("Restore a shop or backup")
            see("Bring your shop back")
            picture("2-back")
            tap2("Recovery code")
            type("Private recovery code", "ABCD")
            tap("Continue")
            see("Enter the 16 letters and digits")
            tap("‹ Back")
            tap("‹ Back")
            see("Which shop is this for?")
        }
    }

    @Test
    fun `two phones share a shop, also after one was offline`() {
        val other = File.createTempFile("mii", ".db")
        val (_, a) = phone()
        val (_, b) = phone(other)
        screen(a) {
            start(a)
            menu(a)
            runBlocking { a.act { a.till.startSharing("Test shop", "Till") }.join() }
        }
        screen(b) {
            alone(b)
            type("Your name", "Joseph")
            pin("4321")
            tap("Start")
            tap("Join with a code")
            type("Code", "1")
            tap("Join")
            see("That code is wrong")
            type("Code", "12345678")
            tap("Join")
            see("Joined Test shop")
            see("Beef Burger")
            online = false
            tap("Table 4")
            tap("Beef Burger")
            see("K90")
            tap("More")
            see("No connection.")
            picture("9-more")
            online = true
            b.wentAway()
            b.cameBack()
            see("Up to date.")
        }
        a.wentAway()
        a.cameBack()
        runBlocking { withTimeout(10_000) { while (a.shop.openSale("c1")?.total != 9000L) delay(20) } }
        other.delete()
    }

    @Test
    fun `an item is added with stock and a photo, changed, counted and hidden`() {
        val (_, app) = phone()
        testPhoto = java.io.ByteArrayOutputStream().also { out ->
            val dish = java.awt.image.BufferedImage(320, 320, java.awt.image.BufferedImage.TYPE_INT_RGB)
            dish.createGraphics().run { color = java.awt.Color(0xC98B3C); fillRect(0, 0, 320, 320); color = java.awt.Color(0x7A4A1E); fillOval(60, 60, 200, 200) }
            ImageIO.write(dish, "jpg", out)
        }.toByteArray()
        screen(app, 390, 844) {
            start()
            menu(app)
            tap("Items")
            see("Village Chicken")
            press("Add item")
            type("Item name", "Fritters")
            type("Selling price", "5")
            type("Category", "Snacks")
            type("Opening stock (optional)", "40")
            type("Order price (optional)", "2.5.5")
            type("Barcode (optional)", "6001234567890")
            onNodeWithText("Add photo").performScrollTo().performClick()
            see("Change photo")
            picture("13-new-item")
            onNode(hasText("Save") and hasClickAction()).performScrollTo().performClick()
            see("Enter the order price")
            onNodeWithContentDescription("Order price (optional)").performScrollTo()
            type("Order price (optional)", "2.50")
            onNode(hasText("Save") and hasClickAction()).performScrollTo().performClick()
            gone("New item")
            gone("Enter the order price")
            val item = app.till.shop.items.getValue("Fritters")
            assertEquals("Snacks", item.group)
            assertEquals(item, app.till.shop.scanned("6001234567890"))
            assertNotNull(app.picture(item.image))
            onNodeWithText("Fritters").performScrollTo()
            picture("14-items")
            tap("Fritters")
            type("Selling price", "6")
            onNode(hasText("Save") and hasClickAction()).performScrollTo().performClick()
            waitUntil(timeoutMillis = 10_000) { app.till.shop.items.getValue("Fritters").price == 600L }
            gone("Item name")
            tap("Stock")
            see("Count stock")
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Fritters"))
            see("40 left")
            tap("Fritters")
            type("Quantity (Nos)", "x")
            tap("Save")
            see("Enter a whole number")
            type("Quantity (Nos)", "36")
            picture("15-count")
            tap("Save")
            see("36 left")
            picture("16-stock")
            tap("Items")
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Fritters"))
            tap("Fritters")
            onNodeWithText("Hide from menu").performScrollTo().performClick()
            see("Hidden")
        }
        assertTrue(app.till.shop.items.getValue("Fritters").disabled)
    }

    /** Nothing that can be read or pressed may lie under [text]. */
    private fun ComposeUiTest.standsFree(text: String) {
        val panel = hasAnyAncestor(SemanticsMatcher.keyIsDefined(SemanticsProperties.PaneTitle)) // it lies over the page, and may
        fun SemanticsNode.says(what: String) = config.getOrNull(SemanticsProperties.Text)?.any { what in it.text } == true
        // All in one look, because what is said goes away by itself, and then the rest moves.
        val all = onAllNodes(hasText(text, substring = true) or hasClickAction() or hasText("Total")).fetchSemanticsNodes()
        val inPanel = onAllNodes(panel).fetchSemanticsNodes().map { it.id }
        val place = all.first { it.says(text) }.boundsInRoot
        for (node in all.filter { inPanel.isEmpty() || it.id in inPanel }) {
            if (node.says(text) || node.says("Undo")) continue
            assertFalse(node.boundsInRoot.overlaps(place), "$text lies over ${node.config.getOrNull(SemanticsProperties.Text)}")
        }
    }

    @Test
    fun `what is said never lies over anything`() {
        val (_, app) = phone()
        for ((width, height) in listOf(320 to 568, 390 to 760, 740 to 360, 1024 to 768)) screen(app, width, height) {
            if (app.user == null) { start(); menu(app) }
            runOnUiThread { app.open(Tab.Sell); app.group = "Food" }
            tap("Beef Burger")
            see("K90")
            app.say("A line of news", "Undo")
            see("A line of news")
            standsFree("A line of news")
            onNode(hasText("Pay") and hasClickAction()).assertIsDisplayed()
            if (width == 390) picture("22-news-in-sale")
            tap("Pay")
            see("How was K90 paid?")
            app.say("Another line of news", "Undo")
            see("Another line of news")
            standsFree("Another line of news")
            onNode(hasText("Unpaid") and hasClickAction()).performScrollTo().performClick()
            tap("Table 4")
            see("Unpaid: K90")
            standsFree("Unpaid: K90")
            for (tab in listOf(Tab.Items, Tab.Report, Tab.More)) {
                runOnUiThread { app.open(tab) }
                waitForIdle()
                app.say("News on ${tab.name}", "Undo")
                see("News on ${tab.name}")
                standsFree("News on ${tab.name}")
            }
        }
    }

    @Test
    fun `settings, a second user, and a backup that comes back`() {
        val (_, app) = phone()
        screen(app, 390, 844) {
            start()
            tap("More")
            press2("Zambian kwacha")
            tap("Kenyan shilling")
            waitUntil { app.rules.currency == "KES" }
            gone("Kenyan shilling".uppercase())
            press2("Kenyan shilling")
            onNode(hasText("Zambian kwacha") and hasClickAction()).performScrollTo().performClick()
            waitUntil { app.rules.currency == "ZMW" }
            menu(app)
            press2("Add payment method")
            tap("Bank or card")
            type("Bank", "Zanaco")
            type("Account title", "Mii Test")
            type("Account number", "123")
            tap("Save")
            see("Zanaco")
            press2("Zanaco")
            tap("Stop using")
            see("Not in use")
            press2("Add tax")
            type("Rate (%)", "16")
            tap("Added on top")
            see("then costs K116")
            tap("Save")
            see("VAT 16%")
            see("Usual")
            press2("Add user")
            type("Name", "Joseph")
            pin("4321")
            picture("23-new-user")
            tap("Save")
            gone("New user")
            see("Joseph")
            picture("24-more")
            press2("Save backup")
            waitUntil { sent.isNotEmpty() }
            see("Last backup:")
            picture("25-more-below")
            testFile = "nonsense".toByteArray()
            press2("Restore backup")
            see("That file is not a Mii POS backup")
            val before = app.till.shop
            testFile = sent.single().second
            assertTrue(sent.single().first.endsWith(".json"))
            runBlocking { app.act { app.till.save(app.till.shop.saveItem(Item("", "Fritters", "Snacks", "Nos", 500))) }.join() }
            press2("Restore backup")
            see("9 items and 0 sales here become 8 items and 0 sales from the backup.")
            tap("Replace")
            see("Backup restored")
            assertEquals(before, app.till.shop)
            app.lock()
            see("Enter your PIN")
            tap("Switch user")
            see("Who is selling?")
            tap("Joseph")
            gone("Who is selling?")
            picture("26-switch-user")
            pin("4321")
            see("Payment methods")
            assertEquals("Joseph", app.user?.name)
            app.lock()
            see("Joseph")
        }
        assertEquals("Joseph", runBlocking { phone().second.also { while (!it.open) delay(10) } }.atTheDoor?.name)
    }

    @Test
    fun `sharing from this phone, a recovery code, a plan and ERPNext`() {
        val (_, app) = phone()
        world.plan = mapOf("ask" to true)
        screen(app, 390, 844) {
            start()
            menu(app)
            tap("More")
            press2("Share this shop")
            type("Shop name", "Test shop")
            tap("Start sharing")
            see("ABCD EFGH 2345 6789")
            picture("27-recovery")
            tap("Send it to myself")
            waitUntil { sent.isNotEmpty() }
            assertTrue("ABCD EFGH 2345 6789" in sent.single().second.decodeToString())
            see("On the free plan")
            picture("28-plan")
            tap("Agree and use for free")
            see("You can change this in More")
            waitUntil { app.rules.plan.name == "Free" }
            see("Recovery code made just now.")
            press2("Add a phone")
            see("1234 5678")
            onNodeWithContentDescription("QR code to join Test shop").assertIsDisplayed()
            picture("8-invite")
            world.answer("join", null, mapOf("code" to "12345678"))
            see("Phone 1 joined")
            press2("Phone 1")
            tap("Remove Phone 1")
            gone("Phone 1")
            picture("29-sharing")
            press2("Connect ERPNext")
            type("ERPNext address", "https://shop.example.com")
            world.erpnext = mapOf("connected" to false, "companies" to listOf("One Ltd", "Two Ltd"))
            tap("Connect")
            see("Which company is this shop?")
            tap("Two Ltd")
            world.erpnext = mapOf("connected" to true, "url" to "https://shop.example.com", "company" to "Two Ltd", "waiting" to 1, "failed" to listOf(mapOf("kind" to "item", "id" to "Beef Burger", "error" to "No such unit")))
            tap("Connect")
            see("Connected to Two Ltd")
            see("ERPNext refused 1")
            onNodeWithText("No such unit").performScrollTo()
            picture("30-erpnext")
            press2("Stop sharing")
            onAllNodes(hasText("Stop sharing") and hasClickAction()).onLast().performClick()
            see("Share this shop")
            assertNull(app.team)
        }
    }

    @Test
    fun `barcodes from the camera and from a scanner that types`() {
        val (_, app) = phone()
        screen(app) {
            start()
            menu(app)
            tap("Items")
            tap("Coke 500ml")
            tap("Scan the barcode")
            waitForIdle()
            testCamera("6001234567891")
            see("6001234567891")
            onNode(hasText("Save") and hasClickAction()).performScrollTo().performClick()
            gone("Selling price")
            tap("Sell")
            press("Scan barcodes")
            see("Hold a barcode")
            testCamera("6001234567891")
            see("Total K15")
            testCamera("6001234567891") // still in sight
            testCamera("999")
            see("No item has the barcode 999")
            picture("31-scan")
            tap("Done")
            assertEquals(1500, app.till.shop.openSales.single().total)
            onRoot().performKeyInput { for (key in "6001234567891") pressKey(androidx.compose.ui.input.key.Key(java.awt.event.KeyEvent.getExtendedKeyCodeForChar(key.code)), 1); pressKey(androidx.compose.ui.input.key.Key.Enter, 1) }
            waitUntil { app.shop.openSales.single().total == 3000L }
        }
    }

    @Test
    fun `the report of a day, with a shift, a correction and a PDF`() {
        val (_, app) = phone()
        fun ComposeUiTest.part(name: String) = onAllNodes(hasText(name) and hasClickAction() and SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)).onFirst().performScrollTo().performClick()
        fun ComposeUiTest.scrollTo(text: String) = onNode(hasScrollToNodeAction()).performScrollToNode(hasText(text))
        screen(app, 390, 844) {
            start()
            menu(app)
            tap("Report")
            scrollTo("Start shift")
            tap("Start shift")
            type("Cash you start with", "100")
            onAllNodes(hasText("Start shift") and hasClickAction()).onLast().performClick()
            see("Shift started")
            runBlocking {
                app.act {
                    fun stamp(who: String = "Mary") = app.till.stamp().copy(user = who)
                    var shop = app.till.shop
                    for ((customer, item, how) in listOf(Triple(WALK_IN, "Beef Burger", "cash"), Triple("c1", "Coke 500ml", "airtel"), Triple("c1", "Mosi Lager", UNPAID))) {
                        shop = shop.change(customer, item, 2, stamp())
                        shop = shop.pay(shop.openSale(customer)!!.id, how, stamp().at, "Mary")
                    }
                    shop = shop.change(WALK_IN, "Water 750ml", 1, stamp("Joseph")).let { it.pay(it.openSale(WALK_IN)!!.id, "cash", stamp().at, "Joseph") }
                    app.till.save(shop)
                }.join()
            }
            see("K220")
            picture("17-report")
            part("Items")
            see("× 2")
            picture("25-items")
            part("Stock")
            see("Opening")
            picture("32-stock")
            part("Sales")
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Beef Burger", substring = true) and hasClickAction())
            picture("18-sales")
            onNode(hasText("Beef Burger", substring = true) and hasClickAction()).performClick()
            see("Send receipt")
            picture("19-sale")
            tap("Send receipt")
            tap("PDF")
            waitUntil { sent.isNotEmpty() }
            tap("Close")
            onNode(hasText("Beef Burger", substring = true) and hasClickAction()).performClick()
            tap("Change payment method")
            see("What should it be?")
            tap("Airtel")
            see("Changed to Airtel")
            // Whoever owes money is in the message, until it is paid.
            press("Share this report")
            onNode(hasText("Add a link", substring = true)).performClick()
            tap("WhatsApp message")
            waitUntil { sent.size == 2 }
            assertTrue("*Who owes now, K50*\n• Table 4  K50" in sent.removeLast().second.decodeToString())
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Mosi Lager", substring = true) and hasClickAction())
            onNode(hasText("Mosi Lager", substring = true) and hasClickAction()).performClick()
            see("Share bill")
            tap("Take payment")
            see("How was K50 paid?")
            tap("Cash")
            see("Paid K50, Cash")
            assertTrue(app.till.shop.unpaidSales.isEmpty())
            onNode(hasScrollToNodeAction()).performScrollToIndex(0)
            tap("Close shift")
            type("Cash you counted", "140")
            see("K10 short")
            picture("20-shift")
            onAllNodes(hasText("Close shift") and hasClickAction()).onLast().performClick()
            see("Shift closed. K10 short")
            onNode(hasScrollToNodeAction()).performScrollToIndex(0)
            part("Summary")
            press("Day before")
            see("0 sales")
            press("Day after")
            see("Today")
            tap("Week")
            see(" to ")
            see("Days")
            picture("23-week")
            part("Sales")
            app.phone.dateTime(app.phone.now()).first.let { see(shortDate(it, it) + " ") } // each sale with its date
            picture("33-week-sales")
            press("Share this report")
            see("Opens without Mii for 30 days")
            picture("24-share")
            tap("PDF")
            waitUntil { sent.size == 2 }
            press("Share this report")
            tap("Excel")
            waitUntil { sent.size == 3 }
            press("Share this report")
            onNode(hasText("Add a link", substring = true)).performClick()
            tap("WhatsApp message")
            waitUntil { sent.size == 4 }
            // The link opens the same report, for whoever has the part after the #.
            val link = sent[3].second.decodeToString().lines().single { "/r/" in it }
            assertTrue(link.startsWith("$SERVER/r/report-0#"))
            val sealed = java.util.Base64.getDecoder().decode(world.reports.getValue("report-0"))
            val open = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
            val key = java.security.MessageDigest.getInstance("SHA-256").digest(link.substringAfter('#').toByteArray())
            open.init(javax.crypto.Cipher.DECRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "AES"), javax.crypto.spec.GCMParameterSpec(128, sealed, 0, 12))
            val report = summaryFrom(app.phone.fromJson(open.doFinal(sealed, 12, sealed.size - 12).decodeToString()))
            assertEquals(27000L to 4, report.all.total to report.all.count)
            press("Share this report")
            tap("Stop 1 link sent from this phone")
            see("Those links no longer open")
            assertTrue(world.reports.isEmpty())
            // Without a connection it goes without a link.
            online = false
            press("Share this report")
            tap("WhatsApp message")
            waitUntil { sent.size == 5 }
            see("Without the link")
            assertFalse("/r/" in sent[4].second.decodeToString())
            assertTrue("*K270* from 4 sales" in sent[4].second.decodeToString())
        }
        for ((name, content) in sent.take(2)) assertTrue(name.endsWith(".pdf") && content.decodeToString().startsWith("%PDF"))
        assertTrue(sent[2].first.endsWith(".xlsx") && sent[2].second.decodeToString().startsWith("PK"))
        for ((name, at) in listOf("report.pdf" to 1, "report.xlsx" to 2, "report.txt" to 3)) File(System.getProperty("pictures"), name).writeBytes(sent[at].second)
    }

    private fun App.now(change: Shop.() -> Shop) = runBlocking { act { till.save(till.shop.change()) }.join() }

    /** Two customers who owe, one of whom can be reached. */
    private fun owing(app: App) = app.now {
        val shop = addCustomer("Joseph", Stamp("c2", 6, "Mary")).saveContact("c1", "0977 123456", "table4@example.com")
        listOf("c1" to "Beef Burger", "c1" to "Coke 500ml", "c2" to "Mosi Lager").fold(shop) { now, (who, what) ->
            now.change(who, what, 2, app.till.stamp()).let { it.pay(it.openSale(who)!!.id, UNPAID, app.phone.now(), "Mary") }
        }
    }

    @Test
    fun `the count is on the corner of an item, and a bill is paid in two ways`() {
        val (_, app) = phone()
        screen(app) {
            start()
            menu(app)
            val before = onNode(hasText("Beef Burger") and hasClickAction()).getBoundsInRoot()
            repeat(2) { tap("Beef Burger") }
            see("K180")
            val tile = onAllNodes(hasText("Beef Burger") and hasClickAction()).onFirst()
            assertEquals(before, tile.getBoundsInRoot()) // the count takes no room
            val count = onAllNodes(hasText("2"), useUnmergedTree = true).onFirst().getBoundsInRoot()
            assertTrue(count.right > before.right - androidx.compose.ui.unit.Dp(12f) && count.top < before.top + androidx.compose.ui.unit.Dp(6f), "$count is on the corner of $before")
            tap("Pay")
            tap("Split")
            see("K180 left to pay")
            type("Amount", "80")
            tap("Airtel")
            see("K100 left to pay")
            type("Amount", "150")
            tap("Airtel")
            see("Only K100 is left to pay")
            picture("34-split")
            press("Remove Airtel 0977000000 K80")
            see("K180 left to pay")
            type("Amount", "80")
            tap("Airtel")
            see("K100 left to pay")
            type("Amount", "150")
            tap("Cash")
            see("Change K50")
            val sale = app.till.shop.sales.values.single()
            assertEquals(listOf("airtel" to 8000L, "cash" to 10000L), sale.parts.map { it.methodId to it.amount })
            tap("Undo")
            see("Total")
            assertTrue(app.till.shop.sales.values.single().isOpen)
        }
    }

    @Test
    fun `an open bill goes out with a link that follows it, and is printed`() {
        val (_, app) = phone()
        screen(app, 390, 844) {
            start()
            menu(app)
            app.now { saveContact("c1", "0977 123456", "") }
            tap("Table 4")
            tap("Beef Burger")
            see("K90")
            press("Share this bill")
            see("Table 4 · K90")
            picture("35-share-bill")
            type("Message", "So far so good")
            tap("WhatsApp")
            waitUntil(timeoutMillis = 10_000) { chats.isNotEmpty() }
            val (to, parcel) = chats.single()
            assertEquals(Chat.WHATSAPP, to)
            assertTrue(parcel.pdf.decodeToString().startsWith("%PDF"))
            assertTrue("Hello Table 4,\nSo far so good\n\nSo far: K90" in parcel.text, parcel.text)
            assertTrue("$SERVER/b/report-0#" in parcel.text)
            tap("Message to Table 4")
            waitUntil(timeoutMillis = 10_000) { opened.isNotEmpty() }
            assertTrue(opened.single().startsWith("https://wa.me/260977123456?text=Hello%20Table%204%2C%0ASo%20far"), opened.single())
            tap("Printable view")
            waitUntil(timeoutMillis = 10_000) { opened.size == 2 }
            assertTrue(opened[1].startsWith("$SERVER/b/report-0#"))
            tap("Print")
            waitUntil(timeoutMillis = 10_000) { printed.isNotEmpty() }
            for ((paper, box) in listOf(Paper(595, 842) to "[0 0 595 842]", Paper(227, 842) to "[0 0 227 842]")) assertTrue(box in printed.single().second(paper).decodeToString())
            File(System.getProperty("pictures"), "roll.pdf").writeBytes(printed.single().second(Paper(227, 842)))
            tap("Close")
            val first = world.reports.getValue("report-0")
            tap("Coke 500ml")
            waitUntil(timeoutMillis = 10_000) { world.reports["report-0"] != first }
            press("Share this bill")
            tap("Stop the live link")
            see("The link no longer opens")
            assertTrue(world.reports.isEmpty())
            online = false
            press("Share this bill")
            tap("WhatsApp")
            waitUntil(timeoutMillis = 10_000) { chats.size == 2 }
            see("Without the link")
            assertFalse("/b/" in chats[1].second.text)
        }
    }

    @Test
    fun `an admin edits unpaid bills and sends each customer only their own`() {
        val (_, app) = phone()
        screen(app, 390, 844) {
            start()
            menu(app)
            owing(app)
            tap("Report")
            see("2 customers owe K260.")
            picture("36-owing")
            tap("Unpaid bills")
            see("+260977123456 · table4@example.com")
            picture("37-unpaid-bills")
            press("Open the bill of K50 of Joseph")
            tap("Edit bill")
            press("One more Mosi Lager")
            type("Add an item", "water")
            press("Add Water 750ml")
            see("K85")
            picture("38-edit-bill")
            tap("Save changes")
            see("The bill is now K85")
            tap("Close")
            tap("Unpaid bills")
            type("Message", "Please pay by Friday")
            onNode(hasText("WhatsApp, one by one") and hasClickAction()).performScrollTo().performClick()
            see("1 of 2 · 2 bills · K210")
            press("Open WhatsApp for Table 4")
            see("WhatsApp was opened.")
            picture("39-one-by-one")
            chats.single().second.let {
                assertTrue("Please pay by Friday" in it.text && "To pay: K210 for 2 bills" in it.text)
                assertFalse("Joseph" in it.text || "Joseph" in it.pdf.decodeToString())
            }
            tap("Next customer")
            see("2 of 2")
            press("Skip Joseph")
            see("WhatsApp was opened for Table 4.")
            tap("OK")
            // With a server, the e-mails go out by themselves.
            runBlocking { app.act { app.till.startSharing("Test shop", "Till") }.join() }
            waitUntil(timeoutMillis = 10_000) { app.rules.email && app.waiting == 0 }
            tap("Unpaid bills")
            onNode(hasText("E-mail all") and hasClickAction()).performScrollTo().performClick()
            see("On the way.")
            assertEquals("c1", world.emails.values.single()["customer"])
            tap("Done")
        }
    }

    @Test
    fun `a shop prints and sends receipts by itself, and a restaurant does not`() {
        val (_, app) = phone()
        screen(app, 390, 844) {
            start()
            menu(app)
            app.now { saveContact("c1", "0977 123456", "") }
            fun sell() { tap("Sell"); tap("Table 4"); tap("Beef Burger"); tap("Pay"); tap("Cash"); see("Paid K90, Cash") }
            sell()
            assertTrue(printed.isEmpty() && app.sheet == null)
            tap("More")
            picture("40-more")
            tap("Restaurant")
            tap("Retail")
            picture("41-receipts")
            tap("Save")
            see("When a sale is paid: Print, WhatsApp, E-mail")
            sell()
            see("Receipt for Table 4")
            picture("42-receipt")
            assertEquals(1, printed.size)
            tap("Send on WhatsApp")
            waitUntil(timeoutMillis = 10_000) { chats.size == 1 }
            assertTrue("Paid: K90" in chats.single().second.text)
            sell()
            see("Receipt for Table 4")
            tap("Undo")
            gone("Receipt for Table 4") // it is not paid after all
            assertEquals(1, app.till.shop.openSales.size)
        }
        assertTrue(runBlocking { phone().second.also { while (!it.open) delay(10) } }.receipts.prints)
    }

    @Test
    fun `stock is bought, petty cash goes out, and an item is copied`() {
        val (_, app) = phone()
        screen(app, 390, 844) {
            start()
            menu(app)
            tap("Stock")
            tap("Purchases")
            tap("New purchase")
            type("Supplier (optional)", "Shoprite")
            press("Add Coke 500ml")
            type("How many (Nos)", "24")
            type("Cost of one", "9")
            see("K216")
            picture("43-purchase")
            press2("Add to stock")
            see("Choose how it was paid")
            press2("Not paid yet")
            press2("Add to stock")
            see("1 item added to the stock")
            assertEquals(24, app.till.shop.stock().single { it.item.code == "Coke 500ml" }.balance)
            tap("Purchases")
            tap("Shoprite")
            picture("44-bought")
            tap("Cash")
            tap("Mark as paid")
            see("Paid K216")
            tap("More")
            tap("Record an expense")
            type("Amount", "25")
            tap("Transport")
            type("Note (optional)", "Taxi to the market")
            tap("Cash")
            picture("45-expense")
            press2("Save")
            see("K25 recorded")
            see("Spent today: K25")
            tap("Report")
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Money out"))
            picture("46-money-out")
            tap("Items")
            onAllNodes(hasText("Items") and hasClickAction()).onLast().performClick()
            tap("Coke 500ml")
            onNodeWithContentDescription("Make a new item like Coke 500ml").performScrollTo().performClick()
            see("New item")
            press2("Save")
            see("already")
            onNodeWithContentDescription("Item name").performScrollTo()
            type("Item name", "Coke 300ml")
            press2("Save")
            gone("New item")
            app.till.shop.items.getValue("Coke 300ml").let { assertEquals("Drinks" to 1500L, it.group to it.price) }
            // Someone who is no admin sells, and spends, but sees none of the rest.
            runBlocking { app.act { app.till.addUser("Joseph", "4321") }.join() }
            app.lock()
            tap("Switch user")
            tap("Joseph")
            gone("Who is selling?")
            pin("4321")
            tap("Stock")
            see("Count stock")
            assertTrue(onAllNodesWithText("Purchases").fetchSemanticsNodes().isEmpty())
            tap("More")
            tap("See all")
            tap("Transport")
            see("An admin can cancel it.")
            tap("Close")
            tap("Restaurant")
            see("Only an admin can change this")
            press2("Mary")
            see("Only an admin can change another user.")
        }
    }

    @Test
    fun `the profit, the drawer and Fi on a small phone, and only for an admin`() {
        val (_, app) = phone()
        fun ComposeUiTest.fold(name: String) { onNode(hasScrollToNodeAction()).performScrollToNode(hasContentDescription(name) or hasText(name)); onAllNodes(hasText(name) and hasClickAction()).onFirst().performScrollTo().performClick() }
        screen(app, 320, 640) {
            start()
            menu(app)
            runBlocking {
                app.act {
                    app.till.save(app.till.shop.startShift(10_000, app.till.stamp()))
                    var shop = app.till.shop.setOpening("Coke 500ml", 20, 900, 1500, app.till.stamp())
                    shop = shop.change(WALK_IN, "Coke 500ml", 3, app.till.stamp()).change(WALK_IN, "Beef Burger", 1, app.till.stamp())
                    app.till.save(shop.pay(shop.openSale(WALK_IN)!!.id, "cash", app.till.stamp().at, "Mary"))
                }.join()
            }
            runOnUiThread { app.open(Tab.Report) }
            fold("Cash in or out")
            type("Amount", "60")
            tap("To the bank")
            picture("40-cash")
            tap("Save")
            see("K60 taken out")
            assertEquals(-6000L, app.shop.cash.values.single().amount)
            onNode(hasScrollToNodeAction()).performScrollToIndex(0)
            tap("Profit")
            see("Gross profit")
            see("40%")
            see("did not know what 1 piece cost")
            picture("41-profit")
            fold("By item")
            fold("Stock value")
            see("K153")
            fold("Cash")
            see("Taken out")
            picture("42-profit-open")
            runBlocking { app.act { app.till.startSharing("Mii Restaurant", "Till") }.join() }
            runOnUiThread { app.open(Tab.More) }
            see("Connect Fi")
            press2("Connect Fi")
            type("Link from Fi", "fi://link?site=https://fi.example.com&token=once")
            picture("43-fi-connect")
            tap("Connect")
            see("Connected to Test books")
            assertEquals(false, world.fiLinks.single()["past"])
            see("Up to date.")
            onNodeWithContentDescription("Disconnect Fi").performScrollTo()
            picture("44-fi")
            runOnUiThread { app.open(Tab.Report) }
            press("Share this report")
            see("Sales, costs, profit and cash as sums")
            picture("45-share")
            onNode(hasText("Fi") and hasClickAction() or hasContentDescription("Fi") or (hasText("Sales, costs, profit", substring = true) and hasClickAction())).performScrollTo().performClick()
            see("Sent to Fi")
            assertEquals("day", world.fiReport!!["period"])
            runOnUiThread { app.open(Tab.Stock) }
            onAllNodes(hasText("Coke 500ml", substring = true) and hasClickAction()).onFirst().performClick()
            onNodeWithContentDescription("Order price (optional)").assert(hasText("9"))
            tap("Close")
            // Someone who is no admin sees neither the profit nor what things cost.
            runBlocking { app.act { app.till.signIn(app.till.addUser("Joseph", "5678"), "5678") }.join() }
            runOnUiThread { app.open(Tab.Report) }
            waitForIdle()
            onAllNodes(hasText("Profit")).assertCountEquals(0)
            press("Share this report")
            see("Excel")
            onAllNodes(hasText("Add profit", substring = true)).assertCountEquals(0)
            tap("Close")
            runOnUiThread { app.open(Tab.Stock) }
            onAllNodes(hasText("Coke 500ml", substring = true) and hasClickAction()).onFirst().performClick()
            onNodeWithContentDescription("Order price (optional)").assert(hasText("9").not())
        }
    }

    @Test
    fun `everything fits on a small phone, a phone on its side and a tablet`() {
        val (_, app) = phone()
        for ((name, width, height) in listOf(Triple("10-small", 320, 568), Triple("11-sideways", 740, 360), Triple("12-tablet", 1024, 768))) screen(app, width, height) {
            if (app.user == null) {
                alone()
                onNodeWithText("Start").performScrollTo().assertIsDisplayed()
                picture("21-small-start")
                type("Your name", "Mary"); pin("1234"); tap("Start"); see("Add your menu"); menu(app); tap("Nshima with Bream"); tap("Water 750ml")
            }
            see("K85")
            onNode(hasText("Pay") and hasClickAction()).assertIsDisplayed()
            picture(name)
            // The report, with amounts that need all the room there is.
            runBlocking {
                app.act {
                    val stamp = app.till.stamp()
                    var shop = app.till.shop.run { saveItem(items.getValue("T-Bone & Nshima").copy(price = 999_950)) }.change("c1", "T-Bone & Nshima", 1, stamp)
                    shop = shop.pay(shop.openSale("c1")!!.id, if (width == 320) UNPAID else "cash", stamp.at, "Mary")
                    app.till.save(shop)
                }.join()
            }
            runOnUiThread { app.open(Tab.Report) }
            see(if (width == 320) "K9,999.50" else "K19,999")
            picture("$name-report")
            runOnUiThread { app.open(Tab.Sell) }
            waitForIdle()
        }
    }

    private class FakeUpdates : Updates {
        override val app = "com.adawoodjee.mii.test"
        override val version = 8L
        val steps = Channel<Float>(Channel.UNLIMITED)
        val installed = mutableListOf<Long>()
        override suspend fun fetch(update: Update, progress: (Float) -> Unit) {
            for (step in steps) {
                if (step < 0) throw NoUpdate("The download stopped halfway. Try again.")
                progress(step)
                if (step == 1f) return
            }
        }
        override fun install(update: Update) = installed.add(update.code)
    }

    private val newer = mapOf("code" to 9, "name" to "9.9.9", "notes" to "Faster reports.", "path" to "/files/mii%20test.apk", "size" to 7_600_000, "sha256" to "ab".repeat(32))

    @Test
    fun `a newer app is offered quietly, and selling goes on while it comes`() {
        val mine = FakeUpdates().also { updates = it }
        news = newer
        val (_, app) = phone()
        screen(app) {
            start()
            menu(app)
            waitUntil { app.update != null }
            // Only a dot on the page where things are sold.
            onNodeWithText("↑ 9.9.9").assertDoesNotExist()
            onNode(hasText("More") and hasClickAction()).assert(hasStateDescription("Update available"))
            picture("update-dot")
            tap("More")
            press("Update to 9.9.9")
            see("$APP_VERSION → 9.9.9")
            see("Faster reports.")
            see("8 MB")
            picture("update")
            tap("Update")
            mine.steps.trySend(.43f)
            see("43%. You can go on selling.")
            onNode(hasText("Downloading…")).assertIsNotEnabled()
            picture("update-coming")
            mine.steps.trySend(-1f)
            see("The download stopped halfway. Try again.")
            tap("Update")
            tap("Hide")
            tap("Sell")
            tap("Coke 500ml")
            see("Pay")
            // It is here while someone is being served, so nothing jumps up.
            mine.steps.trySend(1f)
            waitUntil { app.updateHere && app.updating == null }
            assertEquals(emptyList(), mine.installed)
            tap("More")
            press("Update to 9.9.9")
            mine.steps.trySend(1f)
            tap("Install")
            waitUntil { mine.installed.isNotEmpty() }
            gone("Update Mii")
            assertEquals(listOf(9L), mine.installed)
        }
    }

    @Test
    fun `without a connection or anything newer nobody hears of updates`() {
        updates = FakeUpdates()
        online = false
        val (_, app) = phone()
        screen(app) {
            start()
            tap("More")
            see("Mii POS $APP_VERSION")
            assertNull(app.toast)
            assertNull(app.problem)
            assertEquals(0, asked)
            // Opened again with a connection. After that it asks a few times a day, not each time.
            online = true
            runOnIdle { app.cameBack() }
            waitUntil { asked == 1 }
            runOnIdle { app.cameBack(); app.cameBack() }
            waitForIdle()
            assertNull(app.update)
            news = newer
            later = 7 * 3_600_000L
            runOnIdle { app.cameBack() }
            waitUntil { app.update != null }
            assertEquals(2, asked)
            assertNull(app.sheet)
        }
    }

    /** What 0.19 brought, on the smallest screen there is. */
    @Test
    fun `stock is counted back in time, and lost`() {
        val (_, app) = phone()
        screen(app, 320, 568) {
            start()
            menu(app)
            runBlocking { app.act { app.till.save(app.till.shop.setOpening("Coke 500ml", 24, 800, 1500, Stamp("o1", app.phone.now() - 3 * 86_400_000, "Mary"))) }.join() }
            tap("Stock")
            tap("Count stock")
            type("Find an item", "coke")
            type("How many Coke 500ml", "20")
            see("Expected 24 · 4 short")
            press2("Counted at another time")
            press("The day before")
            picture("50-counting")
            waitUntil(timeoutMillis = 10_000) { app.till.shop.openCounts.singleOrNull()?.at != null }
            // Closed by mistake, it is still there.
            tap("Close")
            tap("Go on")
            press2("Check the count")
            see("In stock now 24, then 20")
            see("At cost: K32 short")
            picture("51-variances")
            press2("Save this count")
            see("1 item counted")
            gone("Check the count")
            assertEquals(20, app.till.shop.stock().single { it.item.code == "Coke 500ml" }.balance)
            tap("Lost stock")
            type("Which item", "coke")
            press("Add Coke 500ml")
            type("How many", "2")
            tap("Expired")
            press2("Take it off the stock")
            see("2 Coke 500ml taken off")
            tap("Look back")
            tap2("Stock on a past day")
            see("Worth K160 at cost")
            press("The day before")
            see("Worth K192 at cost")
            picture("52-past-stock")
            tap("Close")
            onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Coke 500ml"))
            tap("Coke 500ml")
            press2("Low stock warning")
            onNodeWithContentDescription("Warn at").performScrollTo()
            type("Warn at", "18")
            press2("Save")
            see("Coke 500ml is running low.")
            picture("53-stock")
        }
    }

    @Test
    fun `a customer pays in parts, and a supplier too`() {
        val (_, app) = phone()
        screen(app, 320, 568) {
            start()
            menu(app)
            tap("More")
            tap("See customers")
            press2("New customer")
            type("Name", "Grace")
            press2("Add contact details")
            type("WhatsApp number (optional)", "0977123456")
            press2("Continue")
            see("Owes nothing")
            tap2("Details")
            onNodeWithContentDescription("May owe at most (optional)").performScrollTo()
            type("May owe at most (optional)", "50")
            press2("Save")
            see("Limit K50")
            tap("Close")
            val grace = app.till.shop.findCustomer("Grace")!!
            assertEquals("0977123456", grace.phone)
            runBlocking { app.act { app.till.save(app.till.shop.change(grace.id, "Chicken & Chips", 1, app.till.stamp())) }.join() }
            tap("Sell")
            app.serve(grace.id)
            tap("Pay")
            press2("Only a part now")
            type("Amount now", "25")
            picture("54-part")
            onAllNodes(hasText("Cash") and hasClickAction()).onLast().performScrollTo().performClick()
            see("Over the limit")
            press2("Allow it this time")
            see("Unpaid: K60, Grace")
            tap("More")
            tap("See customers")
            type("Find a customer", "0977")
            tap("Grace")
            see("Owes K60")
            press2("Take payment")
            type("Amount", "10")
            onAllNodes(hasText("Cash") and hasClickAction()).onLast().performScrollTo().performClick()
            see("Owes K50")
            picture("55-customer")
            press2("Statement")
            see("To pay K50")
            tap("PDF")
            waitUntil(timeoutMillis = 10_000) { sent.isNotEmpty() }
            tap("Close")

            runBlocking { app.act { app.till.buy("Zambeef", "A1", listOf(PurchaseLine("Mosi Lager", "Mosi Lager", "Nos", 10, 1200)), UNPAID) }.join() }
            tap("Stock")
            tap("Purchases")
            tap("Suppliers")
            see("You owe K120")
            tap("Zambeef")
            press2("Pay Zambeef")
            type("Amount", "50")
            tap("Cash")
            press2("Save payment")
            see("You owe K70")
            onNode(hasText("70 left to pay", substring = true) and hasClickAction()).performScrollTo().performClick()
            see("Still to pay")
            picture("56-purchase")
            press2("Return goods")
            type("Mosi Lager (10 at most)", "2")
            press2("Return them")
            see("They left your stock")
            tap("Report")
            tap("Sales")
            see("Part of K85")
            picture("57-sales")
        }
        val shop = app.till.shop
        assertEquals(4600, shop.supplierAccount("Zambeef").owed)
        assertEquals(8, shop.stock().single { it.item.code == "Mosi Lager" }.balance)
        assertEquals(5000, shop.owedBy(shop.findCustomer("Grace")!!.id))
    }
}
