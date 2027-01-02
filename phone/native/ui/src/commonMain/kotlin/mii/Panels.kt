@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Choice(title: String, detail: String = "", right: String = "", picture: ImageBitmap? = null, action: () -> Unit) = Column(Modifier.clickable(role = Role.Button, onClick = action)) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        if (picture != null) Image(picture, null, Modifier.size(40.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
        Column(Modifier.weight(1f)) {
            Say(title, bold = true)
            if (detail.isNotEmpty()) Note(detail)
        }
        if (right.isNotEmpty()) Say(right, lines = 1)
    }
    Line()
}

@Composable
internal fun Pills(content: @Composable FlowRowScope.() -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)

/** Something to turn on or off, with a line about what it does. */
@Composable
internal fun Check(title: String, about: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox, onValueChange = change).padding(vertical = 6.dp),
    Arrangement.spacedBy(12.dp),
) {
    Tick(on)
    Column {
        Say(title, bold = true)
        Note(about)
    }
}

@Composable
private fun Tick(on: Boolean) = Canvas(Modifier.padding(top = 1.dp).size(22.dp)) {
    val corner = CornerRadius(5.dp.toPx())
    if (!on) return@Canvas drawRoundRect(Moss.quiet, Offset(1.dp.toPx(), 1.dp.toPx()), Size(size.width - 2.dp.toPx(), size.height - 2.dp.toPx()), corner, Stroke(1.5.dp.toPx()))
    drawRoundRect(Moss.strong, cornerRadius = corner)
    val points = listOf(Offset(.24f, .52f), Offset(.43f, .71f), Offset(.77f, .30f)).map { Offset(it.x * size.width, it.y * size.height) }
    drawPoints(points, PointMode.Polygon, Color.White, 2.5.dp.toPx(), StrokeCap.Round)
}

/** How a sale was paid, and the change when it was cash. */
@Composable
internal fun MethodChoice(app: App, sale: Sale, unpaid: (() -> Unit)?, part: Boolean, add: () -> Unit, split: () -> Unit, then: (Payment, Money) -> Unit) {
    val methods = app.shop.activeMethods
    val received = rememberTextFieldState()
    val now = rememberTextFieldState()
    val sum = parseMoney(now.value)
    val wrong = now.value.isNotBlank() && (sum == null || sum !in 1..sale.owing)
    val target = sum?.takeIf { !wrong } ?: sale.owing
    if (methods.any { it.type == PayType.CASH }) {
        Field("Cash received (optional)", received, hint = "To work out the change", keyboard = KeyboardType.Decimal, last = true)
        parseMoney(received.value)?.minus(target)?.let {
            Say(if (it < 0) "${formatMoney(-it)} short" else "Change ${formatMoney(it)}", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, 20.sp, bold = true)
        }
    }

    /** The change to give back, or null when the cash is not enough. */
    fun changeFor(m: PayMethod): Money? {
        if (m.type != PayType.CASH || received.value.isBlank()) return 0
        val given = parseMoney(received.value)
        if (given == null) app.say("Enter the cash received, like 25.50") else if (given < target) app.say("${formatMoney(target - given)} short")
        return given?.minus(target)?.takeIf { it >= 0 }
    }
    if (part) Fold("Only a part now") {
        Field("Amount now", now, keyboard = KeyboardType.Decimal, last = true)
        Note("The rest stays owed.")
    }
    Column {
        for (m in methods) MethodRow(m) { if (wrong) app.say("Enter a part of ${formatMoney(sale.owing)}") else changeFor(m)?.let { then(Payment(m.id, target), it) } }
        if (methods.size > 1) Choice("Split", "Pay with more than one method", "›", action = split)
        if (unpaid != null) Choice("Unpaid", "Still owed", action = unpaid)
    }
    Link("Add payment method", Modifier.fillMaxWidth(), action = add)
}

/** Asks for a customer. [known] gets the id of a suggestion, [typed] the name that was entered. */
@Composable
fun NameChoice(app: App, known: (String) -> Unit, typed: suspend (name: String, phone: String, email: String) -> Unit) {
    val name = rememberTextFieldState()
    Field("Name", name, last = true, focus = true)
    val found = app.shop.customerPills().filter { it.id != WALK_IN && it.name.contains(name.value.trim(), ignoreCase = true) }.take(8)
    if (found.isNotEmpty()) Pills { for (c in found) Pill(c.name) { known(c.id) } }
    // Out of the way, while a name is all that is needed.
    val phone = rememberTextFieldState()
    val email = rememberTextFieldState()
    Fold("Add contact details") {
        Field("WhatsApp number (optional)", phone, hint = "+260 977 123456", keyboard = KeyboardType.Phone)
        Field("E-mail (optional)", email, hint = "name@example.com", keyboard = KeyboardType.Email, last = true)
    }
    Submit("Continue", app) { typed(name.value, phone.value, email.value) }
}

@Composable
fun JoinShop(app: App, invited: String = "", join: suspend (code: String, phone: String) -> Unit) {
    val code = rememberTextFieldState(invited)
    val phone = rememberTextFieldState(app.phoneName)
    var scanning by remember { mutableStateOf(false) }
    Note("From the other phone: More, Add a phone. Or your recovery code.")
    if (scanning) Viewfinder { seen -> app.invitationIn(seen)?.let { code.setTextAndPlaceCursorAtEnd(it); scanning = false } }
    else Pill("Scan the QR code", Modifier.fillMaxWidth()) { scanning = true }
    Field("Code", code, hint = "8 digits or your recovery code")
    Field("Name of this phone", phone, hint = "For example, Waiter", last = true)
    val items = app.shop.items.size
    val sales = app.shop.sales.size
    if (items + sales > 0) Note("This phone's $items ${if (items == 1) "item" else "items"} and $sales ${if (sales == 1) "sale" else "sales"} are added to the shop. Count your stock again after joining.")
    Submit("Join", app) { join(code.value, phone.value) }
}
