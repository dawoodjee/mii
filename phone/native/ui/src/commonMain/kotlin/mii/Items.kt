package mii

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Opens the phone's photos when the function it returns is called. [then] gets the file of the one that was chosen. */
@Composable
expect fun photoPicker(then: (ByteArray) -> Unit): () -> Unit

/** The same for any file. */
@Composable
expect fun filePicker(then: (ByteArray) -> Unit): () -> Unit

/** A page with its name at the top, and buttons that belong to all of it. */
@Composable
internal fun Page(title: String, buttons: @Composable RowScope.() -> Unit = {}, content: LazyListScope.() -> Unit) = Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).heightIn(min = 44.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Heading(title, Modifier.weight(1f), 22.sp)
        buttons()
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp), content = content)
}

/** The name of a part of a page, with a line under it. */
internal fun LazyListScope.part(title: String, key: String = "part $title") = item(key) {
    Column(Modifier.padding(top = 20.dp)) {
        Heading(title, Modifier.padding(bottom = 6.dp))
        Line()
    }
}

internal fun LazyListScope.empty(text: String) = item { Say(text, Modifier.fillMaxWidth().padding(vertical = 40.dp), color = Moss.quiet, align = TextAlign.Center) }

internal fun left(balance: Int) = if (balance < 0) "$balance in stock" else "$balance left"

private fun LazyListScope.itemRows(app: App, rows: List<Item>, right: (Item) -> String, open: ((Item) -> Unit)?) {
    for ((group, list) in rows.sortedWith(compareBy({ it.group.lowercase() }, { it.name.lowercase() })).groupBy { it.group }) {
        part(group)
        items(list, { "item ${it.code}" }) { i ->
            if (open != null) Choice(i.name, i.uom, right(i), app.picture(i.image)) { open(i) }
            else Column {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) { Say(i.name, Modifier.weight(1f)); Say(right(i)) }
                Line()
            }
        }
    }
}

@Composable
internal fun ItemsPage(app: App) = Page("Items", { if (!app.rules.items) Pill("+", label = "Add item") { app.editItem(null) } }) {
    val shop = app.shop
    if (shop.items.isEmpty()) empty("No items yet. Tap + to add one.")
    itemRows(app, shop.activeItems, { formatMoney(it.price) }, app::editItem)
    val hidden = shop.items.values.filter { it.disabled }.sortedBy { it.name.lowercase() }
    if (hidden.isNotEmpty()) {
        part("Hidden", "hidden")
        items(hidden, { "hidden ${it.code}" }) { Choice(it.name) { app.editItem(it) } }
    }
}

@Composable
internal fun StockPage(app: App) {
    val shop = app.shop
    val balance = remember(shop) { shop.stock().associate { it.item.code to it.balance } }
    fun right(i: Item) = left(balance[i.code] ?: 0)
    // When ERPNext keeps the stock there is nothing to count here.
    if (app.rules.stock) Page("Stock") {
        item { Note("From ERPNext, less what was just sold. Count it there.") }
        val counted = shop.counted
        itemRows(app, shop.activeItems.filter { it.code in counted }, ::right, null)
    } else Page("Stock", { if (app.isAdmin) Pill("Purchases") { app.purchases() } }) {
        if (shop.activeItems.isEmpty()) empty("Add items first, then count them here.") else item("news") { StockNews(app) }
        itemRows(app, shop.activeItems, ::right, app::countItem)
    }
}

internal fun priceText(m: Money) = formatMoney(m).removePrefix(moneySign)

internal fun price(text: String, what: String): Money = requireNotNull(parseMoney(text)) { "Enter the $what, like 25.50" }

/** An order price is worth knowing, but nobody should have to look one up to count the stock. */
private fun orderPrice(text: String): Money = if (text.isBlank()) 0 else price(text, "order price")

internal fun count(text: String): Int = requireNotNull(text.trim().toIntOrNull()?.takeIf { it >= 0 }) { "Enter a whole number" }

internal fun App.countItem(item: Item): Unit = show(item.name) { close ->
    val app = this@countItem
    val qty = rememberTextFieldState()
    val order = rememberTextFieldState(remember { if (isAdmin) shop.unitCost(item.code) else null }?.let(::priceText) ?: "")
    val selling = rememberTextFieldState(priceText(item.price))
    val low = rememberTextFieldState(item.low?.toString() ?: "")
    val buy = rememberTextFieldState(item.orderQty.takeIf { it > 0 }?.toString() ?: "")
    Note("Count what you have now.")
    Field("Quantity (${item.uom})", qty, keyboard = KeyboardType.Number, focus = true)
    Field("Order price (optional)", order, keyboard = KeyboardType.Decimal)
    Field("Selling price", selling, keyboard = KeyboardType.Decimal, last = true)
    if (isAdmin) Fold("Low stock warning", item.low != null) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("Warn at", low, Modifier.weight(1f), "No warning", KeyboardType.Number)
            Field("Buy this many", buy, Modifier.weight(1f), "Mii decides", KeyboardType.Number, last = true)
        }
    }
    Link("History", Modifier.fillMaxWidth()) { itemHistory(item) }
    Submit("Save", app) {
        val warn = if (low.value.isBlank()) null else count(low.value)
        val many = if (buy.value.isBlank()) 0 else count(buy.value)
        // Someone who only sets the warning has counted nothing.
        if ((warn == item.low && many == item.orderQty) || qty.value.isNotBlank() || item.price != price(selling.value, "selling price"))
            save(till.shop.setOpening(item.code, count(qty.value), orderPrice(order.value), price(selling.value, "selling price"), till.stamp()))
        if (warn != item.low || many != item.orderQty) till.saveLow(item.code, warn, many)
        close()
    }
}

/** Adds an item, or changes [item]. [like] is the one that a new item is a copy of. */
@OptIn(ExperimentalLayoutApi::class)
internal fun App.editItem(item: Item?, scanned: String = "", like: Item? = null): Unit = show(item?.name ?: "New item") { close ->
    val from = item ?: like
    val app = this@editItem
    val theirs = rules.items && item != null
    val theirTax = theirs && shop.activeTaxes.any { it.id.startsWith("E-") }
    val name = rememberTextFieldState(from?.name ?: "")
    val price = rememberTextFieldState(from?.let { priceText(it.price) } ?: "")
    val category = rememberTextFieldState(from?.group ?: lastCategory)
    val unit = rememberTextFieldState(from?.uom ?: "Nos")
    val opening = rememberTextFieldState()
    val order = rememberTextFieldState()
    val barcode = rememberTextFieldState(item?.barcode ?: scanned)
    var tax by remember { mutableStateOf(from?.tax ?: "") }
    var image by remember { mutableStateOf(from?.image ?: "") }

    if (theirs) Note("Name, price, category, unit${if (theirTax) ", tax" else ""} and barcode come from ERPNext. Change them there.")
    Field("Item name", name, hint = "Coke 500ml, Chicken & Chips", focus = item == null, replace = like != null, enabled = !theirs)
    Field("Selling price", price, keyboard = KeyboardType.Decimal, enabled = !theirs)
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Field("Category", category, Modifier.weight(2f), "Drinks, Food", replace = item == null, enabled = !theirs)
        Field("Unit", unit, Modifier.weight(1f), enabled = !theirs)
    }
    if (!theirs) Pills { for (g in (shop.groups + listOf("Drinks", "Food")).distinct()) Pill(g) { category.setTextAndPlaceCursorAtEnd(g) } }
    val counts = item == null && !rules.stock
    if (counts) {
        Field("Opening stock (optional)", opening, hint = "How many you have now", keyboard = KeyboardType.Number)
        Field("Order price (optional)", order, hint = "What one costs you", keyboard = KeyboardType.Decimal)
    }
    Field("Barcode (optional)", barcode, last = true, enabled = !theirs)
    if (!theirs) {
        // In this panel, because another one would throw away what was filled in.
        var looking by remember { mutableStateOf(false) }
        if (looking) Viewfinder { barcode.setTextAndPlaceCursorAtEnd(cleanBarcodes(barcode.value + " " + it)); looking = false }
        Pill(if (looking) "Stop scanning" else "Scan the barcode") { looking = !looking }
    }
    val taxes = shop.activeTaxes
    if (taxes.isNotEmpty()) {
        Note("Tax")
        val usual = shop.usualTax
        // An item whose own tax is no longer in use is sold without one.
        val now = if (tax.isEmpty() || tax == usual?.id) usual?.id ?: NO_TAX else tax.takeIf { id -> taxes.any { it.id == id } } ?: NO_TAX
        Pills { for ((id, label) in taxes.map { it.id to it.label } + (NO_TAX to "No tax")) Pill(label, on = id == now, enabled = !theirTax) { tax = if (id == usual?.id) "" else id } }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        picture(image)?.let { Image(it, null, Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop) }
        val choose = photoPicker { photo -> act { image = phone.thumbnail(photo) } }
        Pill(if (image.isEmpty()) "Add photo" else "Change photo", action = choose)
    }
    if (item != null && item.code != item.name) Note("Item code: ${item.code}")

    suspend fun store(hide: Boolean = false) {
        val amount = price(price.value, "selling price")
        val next = till.shop.saveItem(Item(item?.code ?: "", name.value, category.value, unit.value, amount, image, hide, tax, barcode.value))
        save(if (!counts || opening.value.isBlank()) next else next.setOpening(name.value.trim(), count(opening.value), orderPrice(order.value), amount, till.stamp()))
        lastCategory = category.value.trim()
    }
    Submit("Save", app) { store(item?.disabled ?: false); close() }
    if (item == null) Pill("Save and add another", Modifier.fillMaxWidth()) { act { store(); editItem(null) } }
    else Link(if (item.disabled) "Show in menu" else "Hide from menu", Modifier.fillMaxWidth()) { act { store(!item.disabled); close() } }
    if (item != null && !rules.items) Link("Duplicate", Modifier.fillMaxWidth(), label = "Make a new item like ${item.name}") { editItem(null, like = shop.copyOf(item)) }
}
