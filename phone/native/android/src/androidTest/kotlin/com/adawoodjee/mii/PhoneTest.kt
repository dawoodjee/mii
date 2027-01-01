package com.adawoodjee.mii

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.*
import android.media.ExifInterface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import java.io.File
import mii.Android
import mii.AndroidUpdates
import mii.BarcodeReader
import mii.Chat
import mii.PHOTO_SIDE
import mii.Parcel
import mii.formatMoney
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** What only Android does: photos and sending files. */
@RunWith(AndroidJUnit4::class)
class AndroidTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    @Test
    fun aPhotoIsCutSmallAndTurnedAsItWasHeld() {
        val wide = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
        Canvas(wide).apply { drawColor(Color.BLUE); clipRect(0, 0, 800, 800); drawColor(Color.RED) }
        val file = File(context.cacheDir, "photo.jpg").apply { outputStream().use { wide.compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        // A phone held upright: the left of the stored picture is the top.
        ExifInterface(file.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, "${ExifInterface.ORIENTATION_ROTATE_90}"); saveAttributes() }
        val small = Android(context).thumbnail(file.readBytes())!!.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
        assertEquals(PHOTO_SIDE to PHOTO_SIDE, small.width to small.height)
        assertTrue(small.getPixel(160, 20).let { Color.red(it) > 200 && Color.blue(it) < 50 })
        assertTrue(small.getPixel(160, 300).let { Color.blue(it) > 200 && Color.red(it) < 50 })
        assertNull(Android(context).thumbnail("no picture".toByteArray()))
    }

    @Test
    fun aBarcodeIsReadUprightAndTurned() {
        val bars = MultiFormatWriter().encode("6001234567899", BarcodeFormat.EAN_13, 400, 200)
        fun bright(at: (Int, Int) -> Boolean, width: Int, height: Int) = ByteArray(width * height) { if (at(it % width, it / width)) 20 else 230.toByte() }
        fun black(x: Int, y: Int) = x in 40 until 440 && y in 40 until 240 && bars.get(x - 40, y - 40)
        assertEquals("6001234567899", BarcodeReader().read(bright(::black, 480, 280), 480, 280))
        assertEquals("6001234567899", BarcodeReader().read(bright({ x, y -> black(y, x) }, 280, 480), 280, 480))
        assertNull(BarcodeReader().read(ByteArray(480 * 280), 480, 280))
    }

    @Test
    fun onlyANewerVersionOfThisAppMayReplaceIt() {
        val updates = AndroidUpdates(context)
        val mine = File(context.packageCodePath)
        assertEquals("The download is not a newer version.", updates.problemWith(mine, updates.version))
        assertEquals("The download is not a newer version.", updates.problemWith(mine, updates.version + 1))
        // The tests are an app of their own.
        assertEquals("The download is not this app.", updates.problemWith(File(InstrumentationRegistry.getInstrumentation().context.packageCodePath), 9))
        assertEquals("The download is not this app.", updates.problemWith(File(context.cacheDir, "nothing.apk"), 9))
    }

    @Test
    fun aBillCarriesItsWordsAndStaysReadableAfterTheNext() {
        val went = mutableListOf<Intent>()
        val android = Android(object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { went += intent }
        })
        for (n in 1..2) android.send(Parcel("bill-$n.pdf", "%PDF$n".toByteArray(), "Hello $n", "Bill $n", "mary@example.com"), Chat.EMAIL)
        went.forEachIndexed { i, mail ->
            assertEquals("Hello ${i + 1}", mail.getStringExtra(Intent.EXTRA_TEXT))
            assertEquals("Bill ${i + 1}", mail.getStringExtra(Intent.EXTRA_SUBJECT))
            assertArrayEquals(arrayOf("mary@example.com"), mail.getStringArrayExtra(Intent.EXTRA_EMAIL))
            assertEquals("mailto", mail.selector!!.data!!.scheme)
            assertEquals("%PDF${i + 1}", context.contentResolver.openInputStream(mail.clipData!!.getItemAt(0).uri)!!.use { it.readBytes().decodeToString() })
        }
        assertEquals(2, went.size)
    }

    @Test
    fun anotherAppCanReadWhatIsSent() {
        var chooser: Intent? = null
        Android(object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { chooser = intent }
        }).share("receipt-2026-12-26-14h05.pdf", "application/pdf", "%PDF".toByteArray()) {}
        val uri = chooser!!.clipData!!.getItemAt(0).uri
        assertEquals("application/pdf", context.contentResolver.getType(uri))
        assertEquals("%PDF", context.contentResolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        assertTrue(chooser!!.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
    }
}

/** The first sale on a real Android, with its own storage and PIN check. The rest is tested in ui/src/jvmTest. */
@RunWith(AndroidJUnit4::class)
class PhoneTest {
    @get:Rule
    val screen = createAndroidComposeRule<MainActivity>()

    private fun see(text: String) = screen.waitUntil(20_000) { screen.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) { see(text); screen.onAllNodes(hasText(text) and hasClickAction()).onLast().performScrollToIfNeeded().performClick() }
    private fun type(label: String, text: String) = screen.onNodeWithContentDescription(label).performTextInput(text)

    private fun SemanticsNodeInteraction.performScrollToIfNeeded() = apply { runCatching { performScrollTo() } }

    @Test
    fun theWebsiteCanOpenTheApp() {
        for (link in listOf("mii://open", "mii://join/12345678")) {
            val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(screen.activity.packageName)
            assertEquals(MainActivity::class.java.name, screen.activity.packageManager.resolveActivity(intent, 0)!!.activityInfo.name)
        }
    }

    @Test
    fun firstSale() {
        see("Which shop is this for?")
        // Registering would make a shop on the real server, so this phone goes on alone, as with a backup.
        val fresh = (screen.activity.application as MiiApplication).app
        screen.runOnUiThread { fresh.act { fresh.till.restore(mii.Backup(fresh.till.shop, "ZMW")) } }
        see("Add yourself to start selling.")
        type("Your name", "Mary")
        "1234".forEach { tap("$it") }
        tap("Start")
        tap("Add item")
        type("Item name", "Coke 500ml")
        type("Selling price", "15")
        tap("Drinks")
        tap("Save")
        // The field in the panel that is just closing says Coke 500ml too.
        screen.waitUntil(20_000) { screen.onAllNodes(hasText("New item")).fetchSemanticsNodes().isEmpty() }
        repeat(2) { tap("Coke 500ml") }
        see("K30")
        tap("Pay")
        tap("Add payment method")
        tap("Save")
        see("How was K30 paid?")
        tap("Cash")
        see("Paid K30, Cash")
        val app = (screen.activity.application as MiiApplication).app
        assertEquals("K30", formatMoney(app.shop.sales.values.single().total))
        tap("Stock")
        see("-2 in stock")
        tap("Report")
        see("Paid by")
        tap("Sell")
        // The PIN is checked again after locking.
        screen.runOnUiThread { app.lock() }
        see("Switch user")
        "1234".forEach { tap("$it") }
        // Once a day, as long as the sales are only on this phone.
        tap("Not today")
        see("Coke 500ml")
    }
}
