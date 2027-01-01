@file:OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import kotlin.io.encoding.Base64
import kotlinx.coroutines.flow.drop
import org.jetbrains.compose.resources.decodeToImageBitmap

@Composable
fun MiiApp(app: App) {
    LifecycleEventEffect(Lifecycle.Event.ON_START) { app.cameBack() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { app.wentAway() }
    val sheet = app.sheet
    BackHandler(sheet != null) { app.close(sheet) }
    BoxWithConstraints(Modifier.fillMaxSize().background(Moss.page)) {
        val roomy = maxWidth >= 560.dp && (maxWidth >= 760.dp || maxHeight <= 480.dp)
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
            val broken = app.broken
            when {
                broken != null -> Middle {
                    Heading("Mii POS can't open", size = 22.sp)
                    Say(broken, align = TextAlign.Center)
                    Pill("Try again", strong = true) { app.start() }
                }
                !app.open -> Unit
                app.user == null -> if (app.users.isEmpty()) FirstUser(app) else Lock(app)
                else -> {
                    // A panel that is open shows what there is to say itself.
                    val said = app.toast.takeIf { sheet == null }
                    val here = remember { FocusRequester() }
                    LaunchedEffect(sheet == null) { if (sheet == null) here.requestFocus() } // for a scanner that types
                    val places = rememberSaveableStateHolder() // each tab stays where it was scrolled to
                    Box(Modifier.weight(1f).onPreviewKeyEvent(remember { TypedBarcodes(app::scanned) }::key).focusRequester(here).focusable()) {
                        places.SaveableStateProvider(app.tab.name) {
                            when (app.tab) {
                                Tab.Sell -> Sell(app, roomy, said)
                                Tab.Items -> ItemsPage(app)
                                Tab.Stock -> StockPage(app)
                                Tab.Report -> ReportPage(app)
                                Tab.More -> MorePage(app)
                            }
                        }
                    }
                    if (app.tab != Tab.Sell) Message(app, said)
                    Tabs(app)
                }
            }
        }
        if (sheet != null) key(sheet) { Panel(app, sheet) }
        LaunchedEffect(app.rules.plan.ask, app.user, sheet == null) { app.askForPlan() }
    }
}

@Composable
private fun Middle(content: @Composable ColumnScope.() -> Unit) = Box(Modifier.fillMaxSize().imePadding(), Alignment.Center) {
    Column(
        Modifier.widthIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally, content,
    )
}

@Composable
private fun Logo() {
    // Smaller on a short screen, so that the keys fit below it.
    val short = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 640.dp.roundToPx() }
    Image(remember { Base64.decode(LOGO).decodeToImageBitmap() }, "Mii POS", Modifier.width(if (short) 80.dp else 180.dp).semantics { heading() })
}

@Composable
private fun FirstUser(app: App) = Middle {
    val name = rememberTextFieldState()
    var pin by remember { mutableStateOf("") }
    Logo()
    Prompt(app, if (app.shop.items.isEmpty()) "Add yourself to start selling." else "Your items and sales are here. Add yourself.")
    Field("Name", name, last = true)
    Note("4-digit PIN", Modifier.fillMaxWidth())
    Keypad("4-digit PIN", pin, small = true) { pin = it }
    Submit("Start", app) { app.till.addFirstUser(name.value, pin) }
    val choose = filePicker(app::restore)
    Link("Restore backup", action = choose)
}

/** One person's name and the keys. Whoever signed in last on this phone comes first. */
@Composable
private fun Lock(app: App) = Middle {
    val who = app.atTheDoor ?: return@Middle
    var pin by remember(who.id) { mutableStateOf("") }
    Logo()
    Heading(who.name, size = 20.sp)
    Prompt(app, "Enter your PIN")
    Keypad("PIN", pin) {
        // The fourth digit is checked at once, and meanwhile the keys do nothing.
        if (pin.length < 4) {
            pin = it
            if (it.length == 4) app.signIn(who, it) { pin = "" }
        }
    }
    Link("Switch user") { app.switchUser() }
}

@Composable
private fun Tabs(app: App) = Column(Modifier.background(Moss.side)) {
    Line()
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))) {
        for (tab in Tab.entries) {
            val on = tab == app.tab
            // A dot says that there is something new, and nothing more.
            val news = tab == Tab.More && app.update != null
            Box(
                Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(if (on) Moss.on else Color.Transparent)
                    .selectable(on, role = Role.Tab) { app.open(tab) }.heightIn(min = 44.dp)
                    .then(if (news) Modifier.semantics { stateDescription = "Update available" } else Modifier),
                Alignment.Center,
            ) {
                Say(tab.name, size = 14.sp, color = if (on) Moss.ink else Moss.quiet, bold = on, lines = 1)
                if (news) Box(Modifier.align(Alignment.TopEnd).padding(top = 8.dp, end = 10.dp).size(7.dp).clip(RoundedCornerShape(4.dp)).background(Moss.strong))
            }
        }
    }
}

// Selling

/** With room for it, the sale is next to the items instead of below them. */
@Composable
private fun Sell(app: App, roomy: Boolean, said: Toast?) {
    val sale = app.shop.openSale(app.customerId)
    if (roomy) Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(1f)) {
            Menu(app, sale, Modifier.weight(1f))
            Message(app, said)
        }
        if (sale != null) Cart(app, sale, Modifier.width(320.dp).fillMaxHeight(), null)
    } else BoxWithConstraints {
        val room = maxHeight * .36f
        Column(Modifier.fillMaxSize()) {
            Menu(app, sale, Modifier.weight(1f))
            Message(app, said) // takes its room from the items, so that Pay stays where it is
            if (sale != null) Cart(app, sale, Modifier.fillMaxWidth(), room)
        }
    }
}

@Composable
private fun Menu(app: App, sale: Sale?, modifier: Modifier) = Column(modifier) {
    val shop = app.shop
    LazyRow(
        Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 8.dp).semantics { contentDescription = "Customers" },
        contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Pill("+", label = "New customer") { app.newCustomer() } }
        items(shop.customerPills(), { it.id }) { c -> Pill(c.name, on = c.id == app.customerId, more = shop.openSale(c.id)?.let { formatMoney(it.total) }) { app.serve(c.id) } }
    }
    if (shop.activeItems.isEmpty()) return@Column Welcome(app)

    // The first page shows what sells best in every category. With one category it would only repeat it.
    val groups = shop.groups
    val pages = if (groups.size > 1) listOf<String?>(null) + groups else groups
    if (app.group !in pages) app.group = pages.first()
    val at = pages.indexOf(app.group).coerceAtLeast(0)
    val pager = rememberPagerState(at) { pages.size }
    // Swiping changes the category, and choosing a category moves the pages.
    LaunchedEffect(pages, at) { if (pager.targetPage != at) if (pager.pageCount == pages.size) pager.animateScrollToPage(at) else pager.scrollToPage(at) }
    LaunchedEffect(pages) { snapshotFlow { pager.settledPage }.drop(1).collect { app.group = pages.getOrNull(it) } }

    val names = rememberLazyListState()
    LaunchedEffect(at) { if (names.layoutInfo.visibleItemsInfo.none { it.index == at && it.offset >= 0 && it.offset + it.size <= names.layoutInfo.viewportEndOffset }) names.animateScrollToItem(at) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        LazyRow(Modifier.weight(1f), names, PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            items(pages.size) { i ->
                val on = i == at
                Box(
                    Modifier.selectable(on, role = Role.Tab) { app.group = pages[i] }.heightIn(min = 44.dp)
                        .drawBehind { if (on) drawLine(Moss.strong, Offset(0f, size.height - 1.dp.toPx()), Offset(size.width, size.height - 1.dp.toPx()), 2.dp.toPx()) },
                    Alignment.Center,
                ) { Say(pages[i] ?: "Popular", color = if (on) Moss.ink else Moss.quiet, bold = on) }
            }
        }
        if (shop.activeItems.any { it.barcode.isNotEmpty() }) Link("Scan", Modifier.padding(end = if (app.group == null) 8.dp else 0.dp), label = "Scan barcodes") { app.scanSale() }
        if (app.group != null) Link(if (app.asList) "Grid" else "List", Modifier.padding(horizontal = 8.dp), label = if (app.asList) "Show as a grid" else "Show as a list") { app.showAsList(!app.asList) }
    }
    Line()

    val stock = remember(shop) { shop.stock().associate { it.item.code to it.balance } }
    val counted = remember(shop) { shop.counted }
    val inSale = sale?.lines.orEmpty().groupBy { it.code }.mapValues { (_, lines) -> lines.sumOf { it.qty } }
    @Composable
    fun tile(item: Item, kind: Tile) =
        ItemTile(app, item, inSale[item.code] ?: 0, if (!app.rules.stock || item.code in counted) stock[item.code] else null, kind)

    HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth(), key = { pages.getOrNull(it) ?: "" }) { n ->
        val group = pages.getOrNull(n)
        val grid = rememberLazyGridState()
        val pinch = Modifier.pointerInput(pages) {
            twoFingers(
                spread = { y ->
                    if (group == null) grid.layoutInfo.visibleItemsInfo.lastOrNull { it.key.toString().startsWith("group ") && it.offset.y <= y }
                        .let { found -> app.group = found?.key?.toString()?.removePrefix("group ") ?: groups.first() }
                },
                pinch = { if (group != null && pages.size > 1) app.group = null },
            )
        }
        val around = PaddingValues(16.dp, 12.dp)
        if (group == null) {
            val popular = remember(shop, app.today) { shop.popular(app.today) }
            LazyVerticalGrid(PopularCells, pinch.fillMaxSize(), grid, around, verticalArrangement = Arrangement.spacedBy(8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((name, best) in popular) {
                    item("group $name", { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.heightIn(min = 44.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                            Heading(name, Modifier.weight(1f))
                            val all = shop.activeItems.count { it.group == name }
                            if (all > best.size) Link("See all $all", label = "See all $name") { app.group = name }
                        }
                    }
                    items(best, { "item ${it.code}" }) { tile(it, Tile.Small) }
                }
            }
        } else {
            val list = remember(shop.items, group) { shop.activeItems.filter { it.group == group } }
            if (app.asList) LazyColumn(pinch.fillMaxSize(), contentPadding = PaddingValues(16.dp, 0.dp)) { items(list, { it.code }) { tile(it, Tile.Row) } }
            else LazyVerticalGrid(GridCells.Adaptive(104.dp), pinch.fillMaxSize(), grid, around, verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(list, { it.code }) { tile(it, Tile.Large) }
            }
        }
    }
}

@Composable
private fun Welcome(app: App) = Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp, 40.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
    Say("Add your menu to start selling.", color = Moss.quiet)
    Pill("Add item", strong = true) { app.editItem(null) }
    if (app.team == null) {
        Say("Already have a shop?", Modifier.padding(top = 16.dp), color = Moss.quiet)
        Pill("Join with a code") { app.joinShop() }
    }
}

/** Four next to each other, because there are four best sellers. On a narrow phone three, or their names would be cut up. */
private object PopularCells : GridCells {
    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val n = if (availableSize < 320.dp.roundToPx()) 3 else 4
        val room = availableSize - spacing * (n - 1)
        return List(n) { room / n + if (it < room % n) 1 else 0 }
    }
}

private enum class Tile { Small, Large, Row }

@Composable
private fun ItemTile(app: App, item: Item, qty: Int, left: Int?, kind: Tile) {
    val picture = app.picture(item.image)
    val stock = left?.let(::left)
    val touch = Modifier.clickable(role = Role.Button) { app.tap(item.code, 1) }.semantics { if (qty > 0) stateDescription = "$qty in this sale" }
    @Composable
    fun badge(modifier: Modifier = Modifier) = Box(modifier.clip(RoundedCornerShape(12.dp)).background(Moss.strong).sizeIn(minWidth = 24.dp, minHeight = 24.dp).padding(horizontal = 6.dp), Alignment.Center) {
        Say("$qty", size = 13.sp, color = Color.White, bold = true)
    }
    if (kind == Tile.Row) return Column(Modifier.background(if (qty > 0) Moss.on else Color.Transparent).then(touch)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            if (picture != null) Image(picture, null, Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop)
            Say(item.name, Modifier.weight(1f), 15.sp, bold = true)
            Say(formatMoney(item.price), lines = 1)
            if (stock != null) Note(stock)
            if (qty > 0) badge()
        }
        Line()
    }
    val small = kind == Tile.Small
    Box {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(if (qty > 0) Moss.on else Moss.side).then(touch)
                .heightIn(min = if (small) 76.dp else 88.dp).padding(if (small) 6.dp else 10.dp, if (small) 8.dp else 10.dp),
            Arrangement.spacedBy(2.dp),
        ) {
            if (picture != null) Image(
                picture, null, Modifier.fillMaxWidth().height(if (small) 52.dp else 72.dp).padding(bottom = 4.dp).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop,
            )
            Say(item.name, size = if (small) 14.sp else 15.sp, bold = true)
            Say(formatMoney(item.price), size = if (small) 13.sp else 16.sp, lines = 1)
            if (stock != null && !small) Note(stock)
        }
        // On the corner, where it covers neither the name nor the price.
        if (qty > 0) badge(Modifier.align(Alignment.TopEnd).offset(4.dp, (-6).dp))
    }
}

/**
 * Spread two fingers to open the category that is there, pinch them to go back. Two fingers never count as a tap on an
 * item. It happens once the fingers are off the screen, so that nothing new appears under them.
 */
private suspend fun PointerInputScope.twoFingers(spread: (Float) -> Unit, pinch: () -> Unit) = awaitPointerEventScope {
    while (true) {
        var gap = 0f
        var both = false
        var then: (() -> Unit)? = null
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val down = event.changes.filter { it.pressed }
            if (down.size > 1) {
                val apart = (down[0].position - down[1].position).getDistance()
                if (!both) { both = true; gap = apart }
                val y = (down[0].position.y + down[1].position.y) / 2
                if (then == null && gap > 0) if (apart / gap > 1.3f) then = { spread(y) } else if (apart / gap < .75f) then = pinch
            }
            if (both) event.changes.forEach { it.consume() }
            if (down.isEmpty()) break
        }
        then?.invoke()
    }
}

/** [room] is how high the list may get, or null when there is a whole side of the screen for it. */
@Composable
private fun Cart(app: App, sale: Sale, modifier: Modifier, room: Dp?) = Column(
    modifier.background(Moss.side).drawBehind { if (room == null) drawLine(Moss.line, Offset.Zero, Offset(0f, size.height), 1.dp.toPx()) else drawLine(Moss.line, Offset.Zero, Offset(size.width, 0f), 1.dp.toPx()) }
        .padding(16.dp, 8.dp).semantics { contentDescription = "Cart" },
) {
    Column((if (room == null) Modifier.weight(1f) else Modifier.heightIn(max = room)).verticalScroll(rememberScrollState())) {
        for (line in sale.lines) key(line.code, line.rate) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Say(line.name, Modifier.weight(1f))
                Step("−", "One less ${line.name}") { app.tap(line.code, -1, line.rate) }
                Say("${line.qty}", Modifier.widthIn(min = 24.dp), bold = true, align = TextAlign.Center)
                Step("+", "One more ${line.name}") { app.tap(line.code, 1, line.rate) }
                Say(formatMoney(line.amount), Modifier.widthIn(min = 74.dp), align = TextAlign.End, lines = 1)
            }
            Line()
        }
    }
    for ((tax, sum) in sale.taxes) if (!tax.included) Row(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.SpaceBetween) { Note(tax.label); Note(formatMoney(sum)) }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics(mergeDescendants = true) {}, Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Say("Total")
        Say(formatMoney(sale.total), size = 22.sp, bold = true)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Pill("Later", Modifier.weight(1f)) { app.later(sale.customerId) }
        Pill("Share", Modifier.weight(1f), label = "Share this bill") { app.share(sale.customerId) }
        Pill("Pay", Modifier.weight(1f), strong = true) { app.pay(sale.customerId) }
    }
}

@Composable
internal fun Step(sign: String, label: String, action: () -> Unit) = Box(
    Modifier.size(44.dp).clip(RoundedCornerShape(22.dp)).clickable(role = Role.Button, onClick = action).semantics { contentDescription = label }, Alignment.Center,
) { Say(sign, size = 20.sp) }

// On top of the page

@Composable
private fun Panel(app: App, sheet: Sheet) {
    fun close() = app.close(sheet)
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Color(0x4D2B2D26)).pointerInput(sheet) { detectTapGestures { close() } }
            .windowInsetsPadding(WindowInsets.statusBars).imePadding(),
    ) {
        val wide = maxWidth >= 760.dp
        val corner = 20.dp
        Column(
            Modifier.align(if (wide) Alignment.Center else Alignment.BottomCenter).widthIn(max = 480.dp).fillMaxWidth().heightIn(max = maxHeight * .94f)
                .clip(if (wide) RoundedCornerShape(corner) else RoundedCornerShape(topStart = corner, topEnd = corner)).background(Moss.page)
                .pointerInput(Unit) { detectTapGestures {} } // a tap between the fields is not a tap outside
                .semantics { paneTitle = sheet.title },
        ) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Heading(sheet.title, Modifier.weight(1f))
                Link("Close") { close() }
            }
            Message(app, app.toast, Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp))
            Column(
                Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 16.dp)
                    .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)),
                Arrangement.spacedBy(12.dp),
            ) { sheet.content(this, ::close) }
        }
    }
}

/** What just happened. It has a place of its own on the page, so that it never lies over anything. */
@Composable
private fun Message(app: App, said: Toast?, modifier: Modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
    if (said != null) Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Moss.ink).heightIn(min = 44.dp).padding(horizontal = 16.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically,
    ) {
        Say(said.text, Modifier.weight(1f).padding(vertical = 10.dp), 15.sp, Color.White)
        if (said.action != null) Link(said.action, color = Moss.on) { app.clearToast(); said.run() }
    }
}

/** The line above the keys, which makes way for what there is to say, so that the keys stay where they are. */
@Composable
private fun Prompt(app: App, text: String) {
    val said = app.toast.takeIf { app.sheet == null }
    Say(said?.text ?: text, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (said == null) Moss.quiet else Moss.ink, bold = said != null, align = TextAlign.Center)
}
