package com.adawoodjee.mii

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import mii.formatMoney
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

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
        // The PIN is checked again after locking.
        screen.runOnUiThread { app.lock() }
        "1234".forEach { tap("$it") }
        see("Coke 500ml")
    }
}
