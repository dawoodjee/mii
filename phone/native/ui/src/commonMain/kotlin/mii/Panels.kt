@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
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

/** How a sale was paid, and the change when it was cash. */
@Composable
fun MethodChoice(app: App, sale: Sale, unpaid: (() -> Unit)?, add: () -> Unit, then: (PayMethod, Money) -> Unit) {
    val methods = app.shop.activeMethods
    val received = rememberTextFieldState()
    if (methods.any { it.type == PayType.CASH }) {
        Field("Cash received (optional)", received, hint = "To work out the change", keyboard = KeyboardType.Decimal, last = true)
        parseMoney(received.value)?.minus(sale.total)?.let {
            Say(if (it < 0) "${formatMoney(-it)} short" else "Change ${formatMoney(it)}", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, 20.sp, bold = true)
        }
    }

    /** The change to give back, or null when the cash is not enough. */
    fun changeFor(m: PayMethod): Money? {
        if (m.type != PayType.CASH || received.value.isBlank()) return 0
        val given = parseMoney(received.value)
        if (given == null) app.say("Enter the cash received, like 25.50") else if (given < sale.total) app.say("${formatMoney(sale.total - given)} short")
        return given?.minus(sale.total)?.takeIf { it >= 0 }
    }
    Column {
        for (m in methods) Choice(if (m.type == PayType.CASH) m.type.label else m.network, listOf(m.title, m.number).filter { it.isNotEmpty() }.joinToString(" · ")) {
            changeFor(m)?.let { then(m, it) }
        }
        if (unpaid != null) Choice("Unpaid", "Still owed", action = unpaid)
    }
    Link("Add payment method", Modifier.fillMaxWidth(), action = add)
}

@Composable
fun NewMethod(app: App, save: suspend (type: PayType, network: String, title: String, number: String) -> Unit) {
    var type by remember { mutableStateOf(PayType.CASH) }
    val network = rememberTextFieldState()
    val title = rememberTextFieldState()
    val number = rememberTextFieldState()
    Pills { for (t in PayType.entries) Pill(t.label, on = t == type) { type = t } }
    if (type != PayType.CASH) {
        val mobile = type == PayType.MOBILE
        Field(if (mobile) "Network" else "Bank", network)
        if (mobile) Pills { for (n in listOf("Airtel", "MTN", "Zamtel")) Pill(n) { network.setTextAndPlaceCursorAtEnd(n) } }
        Field("Account title", title)
        Field(if (mobile) "Phone number" else "Account number", number, keyboard = KeyboardType.Phone, last = true)
    }
    Submit("Save", app) { save(type, network.value, title.value, number.value) }
}

/** Asks for a customer. [known] gets the id of a suggestion, [typed] the name that was entered. */
@Composable
fun NameChoice(app: App, known: (String) -> Unit, typed: suspend (String) -> Unit) {
    val name = rememberTextFieldState()
    Field("Name", name, last = true, focus = true)
    val found = app.shop.customerPills().filter { it.id != WALK_IN && it.name.contains(name.value.trim(), ignoreCase = true) }.take(8)
    if (found.isNotEmpty()) Pills { for (c in found) Pill(c.name) { known(c.id) } }
    Submit("Continue", app) { typed(name.value) }
}

@Composable
fun JoinShop(app: App, join: suspend (code: String, phone: String) -> Unit) {
    val code = rememberTextFieldState()
    val phone = rememberTextFieldState(app.phoneName)
    Note("From the other phone: More, Add a phone. Or your recovery code.")
    Field("Code", code, hint = "8 digits or your recovery code", focus = true)
    Field("Name of this phone", phone, hint = "For example, Waiter", last = true)
    val items = app.shop.items.size
    val sales = app.shop.sales.size
    if (items + sales > 0) Note("This phone's $items ${if (items == 1) "item" else "items"} and $sales ${if (sales == 1) "sale" else "sales"} are added to the shop. Count your stock again after joining.")
    Submit("Join", app) { join(code.value, phone.value) }
}
