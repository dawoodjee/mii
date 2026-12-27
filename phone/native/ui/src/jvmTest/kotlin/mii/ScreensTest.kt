@file:OptIn(ExperimentalTestApi::class)

package mii

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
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

/** The screens as someone at the till uses them, on real SQLite and with the small server of the till's own tests. */
class ScreensTest {
    private val file = File.createTempFile("mii", ".db")
    private val world = TestServer()
    private var online = true
    private val sent = mutableListOf<Pair<String, ByteArray>>()
    /** How much later it is than the clock says. */
    private var later = 0L
    private val thread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val jobs = mutableListOf<CoroutineScope>()

    private fun phone(database: File = file): Pair<Phone, App> {
        val scope = CoroutineScope(SupervisorJob() + thread).also { jobs += it }
        lateinit var phone: Phone
        val platform = object : JavaPlatform() {
            override val name = "Android"
            override val database = database.path
            override fun thumbnail(photo: ByteArray) = photo.takeIf { it.isNotEmpty() }
            override fun share(name: String, type: String, content: ByteArray) { sent += name to content }
            override suspend fun post(url: String, headers: Map<String, String>, body: String): Reply? {
                assertTrue(url.startsWith("$SERVER/api/method/mii.api."))
                if (!online) return null
                return Reply(200, phone.toJson(mapOf("message" to world.answer(url.substringAfterLast('.'), headers["X-Mii-Phone"], phone.fromJson(body)))))
            }
        }
        phone = Phone(platform, scope) { System.currentTimeMillis() + later }
        return phone to App(phone, scope)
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
    private fun ComposeUiTest.press(label: String) = onNodeWithContentDescription(label).performClick()
    private fun ComposeUiTest.type(label: String, text: String) = onNodeWithContentDescription(label).run { performTextClearance(); performTextInput(text) }
    private fun ComposeUiTest.pin(digits: String) = digits.forEach { d -> onNode(hasText("$d") and hasClickAction() and hasAnyAncestor(hasStateDescriptionOf4)).performClick() }
    private val hasStateDescriptionOf4 = SemanticsMatcher("is the keypad") { it.config.getOrNull(SemanticsProperties.StateDescription)?.endsWith("of 4") == true }

    private fun ComposeUiTest.picture(name: String) {
        waitForIdle()
        val folder = File(System.getProperty("pictures")).apply { mkdirs() }
        ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(folder, "$name.png"))
    }

    private fun ComposeUiTest.start() {
        see("Add yourself to start selling.")
        type("Name", "Mary")
        pin("1234")
        tap("Start")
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
            picture("1-first-user")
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
            see("Mary")
            pin("1111")
            see("Wrong PIN")
            assertNull(app.user)
            picture("2-lock")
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
    fun `two phones share a shop, also after one was offline`() {
        val other = File.createTempFile("mii", ".db")
        val (_, a) = phone()
        val (_, b) = phone(other)
        screen(a) {
            start()
            menu(a)
            runBlocking { a.act { a.till.startSharing("Test shop", "Till") }.join() }
        }
        screen(b) {
            see("Add yourself")
            type("Name", "Joseph")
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
            see("Opening stock")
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

    @Test
    fun `the report of a day, with a shift, a correction and a PDF`() {
        val (_, app) = phone()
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
            scrollTo("Sub-total")
            onNode(hasText("Beef Burger", substring = true) and hasClickAction()).performScrollTo()
            picture("18-sales")
            onNode(hasText("Beef Burger", substring = true) and hasClickAction()).performClick()
            see("Send receipt")
            picture("19-sale")
            tap("Send receipt")
            waitUntil { sent.isNotEmpty() }
            tap("Change payment method")
            see("What should it be?")
            tap("Airtel")
            see("Changed to Airtel")
            // Whoever owes money pays it.
            onNode(hasText("Mosi Lager", substring = true) and hasClickAction()).performScrollTo().performClick()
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
            press("PDF sales report")
            tap("Last 7 days")
            waitUntil { sent.size == 2 }
            onNode(hasScrollToNodeAction()).performScrollToIndex(0)
            press("Day before")
            see("0 sales")
            press("Day after")
            see("Today, ")
        }
        assertTrue(sent.all { (name, pdf) -> name.endsWith(".pdf") && pdf.decodeToString().startsWith("%PDF") })
        File(System.getProperty("pictures"), "report.pdf").writeBytes(sent.last().second)
    }

    @Test
    fun `everything fits on a small phone, a phone on its side and a tablet`() {
        val (_, app) = phone()
        for ((name, width, height) in listOf(Triple("10-small", 320, 568), Triple("11-sideways", 740, 360), Triple("12-tablet", 1024, 768))) screen(app, width, height) {
            if (app.user == null) {
                see("Add yourself to start selling.")
                onNodeWithText("Start").assertIsDisplayed()
                picture("21-small-start")
                start(); menu(app); tap("Nshima with Bream"); tap("Water 750ml")
            }
            see("K85")
            onNode(hasText("Pay") and hasClickAction()).assertIsDisplayed()
            picture(name)
        }
    }
}
