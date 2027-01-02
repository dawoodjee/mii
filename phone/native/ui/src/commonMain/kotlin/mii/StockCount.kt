@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop

internal fun App.whenText(at: Long): String = phone.dateTime(at).let { (date, time) -> "${shortDate(date, phone.dateTime(today).first)}, ${time.take(5)}" }

/** What belongs together in the small line of a list. */
internal fun dots(vararg parts: String?) = parts.filter { !it.isNullOrEmpty() }.joinToString(" · ")

/** The one number that a panel is about. */
@Composable
internal fun Big(text: String) = Say(text, size = 20.sp, bold = true)

/** What is waiting for someone, above the items on the Stock page. */
@Composable
internal fun StockNews(app: App) = Column {
    val shop = app.shop
    val me = app.user?.name ?: ""
    val low = remember(shop) { shop.lowStock() }
    if (low.isNotEmpty()) Reminder(if (low.size == 1) "${low[0].item.name} is running low." else "${low.size} items are running low.", "Shopping list") { app.shoppingList() }
    for (c in shop.openCounts) {
        if (c.state == CountState.WAITING) Reminder(if (c.owner == me) "Your count waits for an admin." else "${c.owner} counted ${countOf(c.lines.size, "item")}.", if (app.isAdmin) "Check it" else "See it") { app.countDetails(c.id) }
        else if (c.owner == me && c.lines.isNotEmpty()) Reminder("Your count of ${countOf(c.lines.size, "item")} is not finished.", "Go on") { app.countStock(c) }
    }
    Pills {
        Pill("Count stock") { app.countStock(shop.openCounts.firstOrNull { it.state == CountState.DRAFT && it.owner == me } ?: Count(app.till.stamp().id, me, app.phone.now())) }
        Pill("Lost stock") { app.lostStock() }
        Pill("Look back") { app.lookBack() }
    }
}

/** A day to go back to, with a tap for each day and for each month. */
@Composable
internal fun DayField(app: App, day: Long, change: (Long) -> Unit) = Column {
    fun go(to: Long) = change(minOf(to, app.today))
    val (date, today) = app.phone.dateTime(day).first to app.phone.dateTime(app.today).first
    Row(verticalAlignment = Alignment.CenterVertically) {
        Arrow("‹", "The day before") { go(startOfDay(day, -1)) }
        Say(if (date == today) "Today" else shortDate(date, today), Modifier.weight(1f), bold = true, align = TextAlign.Center)
        Arrow("›", "The day after", enabled = date != today) { go(startOfDay(day, 1)) }
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
        Link("A month back") { go(startOfDay(day, -30)) }
        if (date != today) Link("Today") { go(app.today) }
    }
}

/** A day and a time. A day that is over was counted after its last sale, unless someone says otherwise. */
internal class Moment(private val app: App, at: Long) {
    var day by mutableStateOf(startOfDay(at))
        private set
    val time = TextFieldState(app.time(at))

    fun choose(new: Long) {
        day = new
        time.setTextAndPlaceCursorAtEnd(if (new >= app.today) app.time(app.phone.now()) else "23:59")
    }

    /** Null while it is no moment, or one that is still to come. */
    val at: Long? get() = momentOf(app.phone.dateTime(day).first, time.value, app.phone.now(), ::startOfDay, app.phone::dateTime)?.takeIf { it <= app.phone.now() }
}

@Composable
private fun MomentFields(app: App, moment: Moment) {
    DayField(app, moment.day, moment::choose)
    Field("Time", moment.time, hint = "23:59", last = true)
}

/** How many items a count shows at first. A phone is slow with hundreds of fields. */
private const val FIRST_ITEMS = 40

/** Type how many there are. What is left empty is not counted, and 0 is a count. */
internal fun App.countStock(from: Count): Unit = show("Count stock") { close ->
    if (shop.activeItems.isEmpty()) {
        Say("Add items first, then count them.")
        Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
        return@show
    }
    var lines by remember { mutableStateOf(from.lines) }
    var earlier by remember { mutableStateOf(from.at != null) }
    val moment = remember { Moment(this@countStock, from.at ?: phone.now()) }
    val find = rememberTextFieldState()
    var scanning by remember { mutableStateOf(false) }
    var scanned by remember { mutableStateOf("") }
    var group by remember { mutableStateOf<String?>(null) }
    var most by remember { mutableStateOf(FIRST_ITEMS) }
    /** The count as it is now, or null while its moment is not right. */
    fun whole(): Count? = if (!earlier) from.copy(lines = lines, at = null) else moment.at?.let { from.copy(lines = lines, at = it) }

    // Kept at once, so that nothing is lost when the phone is locked or put away.
    // Only what someone changes makes it another count: the minute that is now would be a new moment every time.
    val now = remember(lines, earlier, moment.day, moment.time.value) { whole() }
    val kept = remember { object { var last = from } }
    fun keep(count: Count?) {
        if (count == null || count == kept.last) return
        kept.last = count
        act { till.saveCount(count) }
    }
    LaunchedEffect(now) { delay(400); keep(now) }
    val latest by rememberUpdatedState(now)
    DisposableEffect(Unit) { onDispose { keep(latest) } }

    Note("Enter how many there are. Leave empty what you did not count.")
    Fold("Counted at another time", earlier, { earlier = it }) {
        MomentFields(this@countStock, moment)
        Note(if (moment.at == null) "Enter a time that is over, like 18:30." else "Everything sold or bought after that is taken into account.")
    }
    Field("Find an item", find, hint = "Name or barcode", last = true)
    Pills {
        Pill(if (scanning) "Stop scanning" else "Scan") { scanning = !scanning }
        if (shop.groups.size > 1) for (g in listOf(null) + shop.groups) Pill(g ?: "All", on = g == group) { group = g; most = FIRST_ITEMS }
    }
    if (scanning) Viewfinder { code ->
        val item = shop.scanned(code)
        if (item == null) say("No item has this barcode") else { group = null; find.setTextAndPlaceCursorAtEnd(item.name); scanned = item.code; scanning = false }
    }
    val text = find.value.trim()
    val found = shop.activeItems.filter { (group == null || it.group == group) && (it.name.contains(text, true) || (text.isNotEmpty() && it.barcode.contains(text))) }
    val variances = remember(shop, now) { now?.let { shop.variances(it).associateBy { v -> v.code } } ?: emptyMap() }
    Column {
        for (i in found.take(most)) key(i.code) {
            CountRow(i, lines.firstOrNull { it.code == i.code }?.qty, variances[i.code], focus = i.code == scanned) { qty ->
                lines = lines.filter { it.code != i.code } + listOfNotNull(qty?.let { Counted(i.code, it, phone.now()) })
            }
        }
    }
    if (found.isEmpty()) Note("Nothing found.")
    if (found.size > most) Link("Show more items", Modifier.fillMaxWidth()) { most += FIRST_ITEMS }
    Submit("Check the count", this@countStock) {
        val count = requireNotNull(now) { "Enter a time that is over, like 18:30" }
        require(count.lines.isNotEmpty()) { "Count at least one item" }
        kept.last = count
        till.saveCount(count)
        checkCount(count)
    }
    if (from.id in shop.counts) Link("Throw this count away", Modifier.fillMaxWidth()) {
        now?.let { kept.last = it }
        act { till.cancelCount(from.id); close() }
    }
}

@Composable
private fun CountRow(item: Item, qty: Int?, v: Variance?, focus: Boolean, change: (Int?) -> Unit) {
    val field = rememberTextFieldState(qty?.toString() ?: "")
    val latest by rememberUpdatedState(change)
    LaunchedEffect(field) { snapshotFlow { field.value }.drop(1).collect { latest(it.trim().toIntOrNull()?.takeIf { n -> n >= 0 }) } }
    Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Say(item.name, bold = true)
            if (field.value.isNotBlank()) Note(v?.let { "Expected ${it.expected} · ${varianceText(it.difference)}" } ?: if (qty == null) "Enter a whole number" else "")
        }
        // Its name is said to a screen reader, and stands next to it for everyone else.
        Bare("How many ${item.name}", field, Modifier.width(96.dp), item.uom, KeyboardType.Number, focus)
    }
    Line()
}

/** What was expected, what is there, and what that does to the stock of this moment. */
@Composable
private fun Variances(app: App, count: Count) {
    val found = remember(app.shop, count) { app.shop.variances(count) }
    Column {
        Columns("Item", listOf("Expected", "Counted", " "), quiet = true)
        for (v in found.sortedBy { it.difference == 0 }) {
            val moves = !count.isOver && v.after != v.before
            Columns(v.name, listOf("${v.expected}", "${v.counted}", varianceText(v.difference)), line = !moves)
            if (moves) { Note("In stock now ${v.before}, then ${v.after}", Modifier.padding(bottom = 8.dp)); Line(Moss.faint) }
        }
    }
    val (short, over) = found.values()
    if (app.isAdmin && found.any { it.difference != 0 }) Note(if (short == 0L && over == 0L) "Nobody entered what these items cost, so there is no value." else "At cost: ${formatMoney(-short)} short, ${formatMoney(over)} over.")
}

private fun App.checkCount(count: Count): Unit = show("Check the count") { close ->
    val note = rememberTextFieldState(count.note)
    Note(if (count.at == null) "Counted just now." else "Counted ${whenText(count.at)}. What moved after that is taken into account.")
    Variances(this@checkCount, count)
    Field("Note (optional)", note, last = true)
    Submit(if (isAdmin) "Save this count" else "Send to an admin", this@checkCount) {
        till.finishCount(count.copy(note = note.value.trim()))
        till.note("count")
        close()
        say(if (isAdmin) "${countOf(count.lines.size, "item")} counted" else "An admin has to approve it")
    }
    Link("Go on counting", Modifier.fillMaxWidth()) { countStock(count) }
}

internal fun App.countDetails(id: String): Unit = show("Stock count") { close ->
    val c = shop.counts.getValue(id)
    Note("Counted ${whenText(c.countedAt)} by ${c.owner}." + (c.decidedAt?.let { " ${if (c.state == CountState.APPROVED) "Approved" else "Cancelled"} ${whenText(it)} by ${c.decidedBy}." } ?: ""))
    if (c.note.isNotEmpty()) Say(c.note)
    Variances(this@countDetails, c)
    if (c.state == CountState.WAITING && isAdmin) {
        Submit("Approve", this@countDetails) { till.approveCount(id); close(); say("${countOf(c.lines.size, "item")} counted") }
        Pill("Give it back to ${c.owner}", Modifier.fillMaxWidth()) { act { till.returnCount(id); close() } }
    }
    Pill("Save as PDF", Modifier.fillMaxWidth()) { go { phone.share("stock-count-${phone.dateTime(c.countedAt).first}.pdf", "application/pdf", shop.countPdf(c, team?.shop ?: "", phone::dateTime)) } }
    if (c.state != CountState.CANCELLED && isAdmin) Link("Cancel this count", Modifier.fillMaxWidth()) {
        show("Cancel this count?") { done ->
            Say("Your stock goes back to what it was without it.")
            Submit("Cancel count", this@countDetails) { till.cancelCount(id); done(); say("Count cancelled") }
        }
    }
}

// Lost stock

private fun App.lostStock(): Unit = show("Lost stock") { close ->
    var item by remember { mutableStateOf<Item?>(null) }
    var reason by remember { mutableStateOf("") }
    val qty = rememberTextFieldState()
    val note = rememberTextFieldState()
    Note("For what is damaged, expired or wasted. It leaves your stock.")
    item?.let { Big(it.name) } ?: ItemPicker(shop, "Which item") { item = it }
    Field("How many", qty, keyboard = KeyboardType.Number)
    Pills { for (r in LOSS_REASONS) Pill(r, on = r == reason) { reason = r } }
    Field("Note (optional)", note, last = true)
    Submit("Take it off the stock", this@lostStock) {
        val it = requireNotNull(item) { "Choose an item" }
        val many = count(qty.value)
        till.lose(it.code, many, reason, note.value)
        till.note("loss")
        close()
        say("$many ${it.name} taken off")
    }
}

// Looking back

private fun App.lookBack(): Unit = show("Look back") { _ ->
    val counts = shop.pastCounts
    val lost = shop.losses.size
    Column {
        Choice("Stock on a past day", "What you had, and what it was worth", "›") { stockOn() }
        Choice("Counts", if (counts.isEmpty()) "None yet" else "Last ${whenText(counts[0].countedAt)}", "›") { pastCounts() }
        Choice("Lost stock", if (lost == 0) "Nothing yet" else if (lost == 1) "1 entry" else "$lost entries", "›") { losses() }
    }
}

private fun App.stockOn(): Unit = show("Stock on a past day") { _ ->
    val moment = remember { Moment(this@stockOn, today - 1) }
    MomentFields(this@stockOn, moment)
    val until = moment.at?.plus(1) ?: return@show Note("Enter a time that is over, like 18:30.")
    if (isAdmin) Big("Worth ${formatMoney(remember(shop, until) { shop.stockValue(until) })} at cost")
    Column { for (l in remember(shop, until) { shop.stock(until) }) Columns(l.item.name, listOf("${l.balance}"), first = 3f) }
}

private fun App.pastCounts(): Unit = show("Counts") { _ ->
    val list = shop.pastCounts.take(60)
    if (list.isEmpty()) Note("Your counts are kept here.")
    Column {
        for (c in list) Choice(
            whenText(c.countedAt), dots(countOf(c.lines.size, "item"), c.owner, if (c.state == CountState.CANCELLED) "Cancelled" else ""),
            if (!isAdmin || c.state == CountState.CANCELLED) "" else formatMoney(remember(shop, c) { shop.variances(c).values().let { (short, over) -> short + over } }),
        ) { countDetails(c.id) }
    }
}

private fun App.losses(): Unit = show("Lost stock") { _ ->
    val list = shop.losses.values.sortedByDescending { it.at }
    if (list.isEmpty()) Note("Nothing was lost.")
    else if (isAdmin) Note("Last 30 days: ${formatMoney(list.filter { !it.cancelled && it.at >= startOfDay(today, -30) }.sumOf { it.value })} at cost")
    Column {
        for (l in list.take(100)) Choice("${l.qty} ${l.name}", dots(l.reason, whenText(l.at), l.owner, if (l.cancelled) "Cancelled" else ""), if (isAdmin && !l.cancelled) formatMoney(l.value) else "") { lossDetails(l) }
    }
}

private fun App.lossDetails(l: Loss): Unit = show("${l.qty} ${l.name}") { close ->
    Note(dots(l.reason, whenText(l.at), l.owner, if (l.cancelled) "Cancelled" else ""))
    if (l.note.isNotEmpty()) Say(l.note)
    if (!l.cancelled && isAdmin) Link("It was not lost", Modifier.fillMaxWidth()) { act { till.cancelLoss(l.id); close(); say("${l.qty} ${l.name} put back") } }
    else if (!l.cancelled) Note("Wrong? An admin can put it back.")
}

internal fun App.itemHistory(item: Item): Unit = show("${item.name}: history") { _ ->
    var all by remember { mutableStateOf(false) }
    val list = remember(shop) { shop.historyOf(item.code) { phone.dateTime(it).first } }
    if (list.isEmpty()) Note("Nothing happened to it yet.")
    Column {
        for (e in if (all) list else list.take(40)) {
            val day = if (e.what == "Sold") shortDate(phone.dateTime(e.at).first, phone.dateTime(today).first) else whenText(e.at)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Say(e.what, bold = true); Note(dots(day, e.by, if (e.change > 0) "+${e.change}" else "${e.change}")) }
                Say("${e.balance}")
            }
            Line()
        }
    }
    if (!all && list.size > 40) Link("Show all ${list.size}") { all = true }
}

internal fun App.shoppingList(): Unit = show("Shopping list") { _ ->
    val low = remember(shop) { shop.lowStock() }
    if (low.isEmpty()) return@show Note("Nothing is running low. Tap an item under Stock to set when to warn you.")
    Column {
        for (l in low) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Say("${l.qty} × ${l.item.name}", bold = true); Note(dots("${l.balance} left", shop.offerText(l.item.code))) }
                l.cost?.let { Say(formatMoney(it * l.qty), lines = 1) }
            }
            Line()
        }
    }
    Pill("Send the list", Modifier.fillMaxWidth(), strong = true) { till.note("list"); phone.shareText(shoppingList(low, team?.shop ?: "")) }
    if (isAdmin) Pill("Record it as bought", Modifier.fillMaxWidth()) { withMethod { newPurchase(low) } }
}
