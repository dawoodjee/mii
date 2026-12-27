package com.adawoodjee.mii

import android.content.ContextWrapper
import android.content.Intent
import android.graphics.*
import android.media.ExifInterface
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import mii.Android
import mii.PHOTO_SIDE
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
    fun anotherAppCanReadWhatIsSent() {
        var chooser: Intent? = null
        Android(object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) { chooser = intent }
        }).share("receipt-2026-12-26-14h05.pdf", "application/pdf", "%PDF".toByteArray())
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
    fun firstSale() {
        see("Add yourself to start selling.")
        type("Name", "Mary")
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
        "1234".forEach { tap("$it") }
        see("Coke 500ml")
    }
}
