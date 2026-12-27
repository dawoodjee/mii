package mii

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.key.Key as Press
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.time.TimeSource

/** The picture of the camera. It gives every barcode it sees to [found], many times a second, or says why it can't. */
@Composable
expect fun Camera(modifier: Modifier, found: (String) -> Unit, problem: (String) -> Unit)

internal const val NO_CAMERA_ALLOWED = "Mii needs the camera to scan. Allow it in your phone's settings."

/** The camera on a panel. A barcode that stays in sight counts once. */
@Composable
internal fun Viewfinder(found: (String) -> Unit) {
    var problem by remember { mutableStateOf<String?>(null) }
    val latest by rememberUpdatedState(found)
    val once = remember { Once() }
    Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(14.dp)).background(Moss.pill), Alignment.Center) {
        if (problem == null) Camera(Modifier.fillMaxSize(), { if (once.isNew(it)) latest(it.trim()) }) { problem = it }
        problem?.let { Say(it, Modifier.padding(24.dp), align = TextAlign.Center) }
    }
}

private class Once {
    private var last = ""
    private var seen = TimeSource.Monotonic.markNow()

    fun isNew(code: String): Boolean {
        if (code.isBlank()) return false
        val again = code == last && seen.elapsedNow().inWholeMilliseconds < 1200
        last = code
        seen = TimeSource.Monotonic.markNow()
        return !again
    }
}

/** Scans one item after another into the sale, and says what was added. */
internal fun App.scanSale(): Unit = show("Scan") { close ->
    var said by remember { mutableStateOf("") }
    Viewfinder { code ->
        act {
            val item = till.shop.scanned(code)
            if (item == null) said = "No item has the barcode $code" else {
                save(till.shop.change(customerId, item.code, 1, till.stamp()))
                val n = till.shop.openSale(customerId)!!.lines.filter { it.code == item.code }.sumOf { it.qty }
                said = if (n > 1) "$n × ${item.name}" else item.name
            }
        }
    }
    Say(said, Modifier.heightIn(min = 26.dp).semantics { liveRegion = LiveRegionMode.Polite }, 20.sp, bold = true)
    Note(shop.openSale(customerId)?.let { "Total ${formatMoney(it.total)}" } ?: "Hold a barcode in front of the camera.")
    Pill("Done", Modifier.fillMaxWidth(), strong = true) { close() }
}

/** A scanner with a cable or Bluetooth types the barcode like a very fast keyboard, and ends with Enter. */
internal class TypedBarcodes(private val found: (String) -> Unit) {
    private var typed = ""
    private var at = TimeSource.Monotonic.markNow()

    fun key(event: KeyEvent): Boolean {
        val enter = event.key == Press.Enter || event.key == Press.NumPadEnter
        if (event.type != KeyEventType.KeyDown) return enter && typed.isEmpty() && at.elapsedNow().inWholeMilliseconds < 120
        if (at.elapsedNow().inWholeMilliseconds > 120) typed = ""
        at = TimeSource.Monotonic.markNow()
        if (enter && typed.length >= 4) {
            typed.also { typed = "" }.let(found)
            return true
        }
        val letter = event.utf16CodePoint
        if (letter in 33..126) typed += letter.toChar()
        return false
    }
}
