package mii

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun App.time(at: Long) = phone.dateTime(at).second.take(5)

private fun App.shiftTime(at: Long) = if (at >= today) time(at) else "${phone.dateTime(at).first} ${time(at)}"

/** The parts of the report, below its totals. */
internal enum class ReportPart { Summary, Items, Sales, Stock }

/** How many sales of each person a report longer than a day shows at first. */
private const val FIRST_SALES = 10

/** A number that gets smaller where there is little room, because it must never be cut off. */
@Composable
private fun Number(text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp, color: Color = Moss.ink, bold: Boolean = false, align: TextAlign = TextAlign.End) = BasicText(
    text, modifier, TextStyle(color, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, textAlign = align, fontFeatureSettings = "tnum"),
    maxLines = 1, autoSize = TextAutoSize.StepBased(9.sp, size, .5.sp),
)

/** A name with one or more numbers behind it, each in a column of its own. With [open], a tap on it opens more. */
@Composable
private fun Columns(name: String, cells: List<String>, bold: Boolean = false, quiet: Boolean = false, line: Boolean = true, first: Float = 1.2f, open: (() -> Unit)? = null) =
    Column(if (open == null) Modifier else Modifier.clickable(role = Role.Button, onClick = open)) {
        val size = if (quiet) 13.sp else 15.sp
        val color = if (quiet) Moss.quiet else Moss.ink
        Row(Modifier.padding(vertical = if (quiet) 6.dp else 11.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp)) {
            if (name.isNotEmpty() || cells.size < 3) Say(name, Modifier.weight(first), size, if (open == null) color else Moss.strong, bold)
            for (cell in cells) Number(cell, Modifier.weight(1f), size, color, bold)
        }
        if (line) Line(Moss.faint)
    }

@Composable
private fun Amounts(name: String, vararg sums: Money, bold: Boolean = false, line: Boolean = true, first: Float = 1.2f, open: (() -> Unit)? = null) =
    Columns(name, sums.map { if (it == 0L) "–" else formatMoney(it) }, bold, line = line, first = first, open = open)

/** The quiet name of a part of the report, with room above it. */
private fun LazyListScope.heading(title: String) = item("part $title") { Box(Modifier.padding(top = 36.dp, bottom = 4.dp)) { Say(title, Modifier.semantics { heading() }, 13.sp, Moss.quiet, bold = true) } }

@Composable
internal fun Reminder(text: String, button: String, modifier: Modifier = Modifier.padding(bottom = 12.dp), action: () -> Unit) = Row(
    modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Moss.on).padding(12.dp, 10.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Say(text, Modifier.weight(1f), 14.sp)
    Pill(button, action = action)
}

@Composable
private fun Periods(app: App) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(Moss.side)) {
    for (p in Period.entries) {
        val on = p == app.reportPeriod
        Box(
            Modifier.weight(1f).clip(RoundedCornerShape(22.dp)).background(if (on) Moss.on else Color.Transparent).selectable(on, role = Role.Button) {
                // From a week to a day: the last one of it that is not in the future.
                app.reportDay = app.reportDay?.takeIf { it < app.today }
                app.reportPeriod = p
            }.heightIn(min = 44.dp),
            Alignment.Center,
        ) { Say(p.label, size = 14.sp, color = if (on) Moss.ink else Moss.quiet, bold = on, lines = 1) }
    }
}

@Composable
private fun Arrow(sign: String, label: String, enabled: Boolean = true, action: () -> Unit) = Box(
    Modifier.alpha(if (enabled) 1f else .35f).clip(CircleShape).clickable(enabled, role = Role.Button, onClick = action).semantics { contentDescription = label }.size(44.dp),
    Alignment.Center,
) { Say(sign, size = 22.sp) }

/** True when the amounts are too long for three columns. */
private val Summary.isWide get() = listOf(all.paid, all.unpaid, all.total).any { formatMoney(it).length > 9 }

/** Paid, unpaid and both together. */
@Composable
private fun Totals(r: Summary) = Column(Modifier.fillMaxWidth().padding(top = 20.dp), Arrangement.spacedBy(8.dp)) {
    @Composable
    fun card(title: String, sum: Money, count: Int, modifier: Modifier) = Column(
        modifier.clip(RoundedCornerShape(14.dp)).background(if (title == "Total") Moss.on else Moss.side).padding(10.dp, 14.dp).semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(4.dp),
    ) {
        Note(title)
        // The same height whatever its size, so that the cards end on one line.
        Box(Modifier.height(with(LocalDensity.current) { 22.sp.toDp() }), Alignment.CenterStart) { Number(formatMoney(sum), size = 17.sp, bold = true, align = TextAlign.Start) }
        Note(countOf(count, "sale"))
    }
    val cards = listOf(Triple("Paid", r.all.paid, r.paidCount), Triple("Unpaid", r.all.unpaid, r.all.count - r.paidCount), Triple("Total", r.all.total, r.all.count))
    if (r.isWide) for ((title, sum, count) in cards) card(title, sum, count, Modifier.fillMaxWidth())
    else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { for ((title, sum, count) in cards) card(title, sum, count, Modifier.weight(1f)) }
    if (r.open.count > 0) Note("Still open: ${countOf(r.open.count, "sale")}, ${formatMoney(r.open.total)}, not counted.")
    if (r.owed.count > 0) Note("Owed from other days: ${countOf(r.owed.count, "sale")}, ${formatMoney(r.owed.total)}.")
}

@Composable
private fun PartTabs(parts: List<ReportPart>, part: ReportPart, choose: (ReportPart) -> Unit) = Column(Modifier.padding(top = 12.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        for (p in parts) Box(
            Modifier.selectable(p == part, role = Role.Tab) { choose(p) }.heightIn(min = 44.dp)
                .drawBehind { if (p == part) drawLine(Moss.strong, Offset(0f, size.height), Offset(size.width, size.height), 2.dp.toPx()) },
            Alignment.Center,
        ) { Say(p.name, size = 15.sp, color = if (p == part) Moss.ink else Moss.quiet, bold = p == part, lines = 1) }
    }
    Line()
}

private val DOWNLOAD = PathParser().parsePathString("M10 2h2v10.2l3.8-3.8 1.4 1.4-6.2 6.2-6.2-6.2 1.4-1.4 3.8 3.8zM3 14h2v4h12v-4h2v6H3z").toPath()

@Composable
private fun ShareButton(action: () -> Unit) = Box(
    Modifier.clip(CircleShape).background(Moss.pill).clickable(role = Role.Button, onClick = action).semantics { contentDescription = "Share this report" }.size(44.dp),
    Alignment.Center,
) { Canvas(Modifier.size(22.dp)) { scale(size.width / 22, Offset.Zero) { drawPath(DOWNLOAD, Moss.ink) } } }

/** Sales by person or by day. */
private fun LazyListScope.parts(title: String, r: Summary, list: List<Part>, open: ((Part) -> Unit)? = null) {
    if (list.isEmpty()) return
    // Amounts too long for three columns get a line of their own, below the name.
    val wide = r.isWide
    heading(title)
    item("list $title") {
        @Composable
        fun line(p: Part, last: Boolean, sum: Boolean = false) {
            val tap = open?.takeIf { !sum }?.let { { it(p) } }
            if (wide) Say(p.name, Modifier.padding(top = 14.dp), 15.sp, if (tap == null) Moss.ink else Moss.strong, bold = true)
            Amounts(if (wide) "" else p.name, p.paid, p.unpaid, p.total, bold = sum, line = !last, open = tap)
        }
        Column {
            Columns(if (wide) "" else " ", listOf("Paid", "Unpaid", "Total"), quiet = true)
            for (p in list) line(p, list.size == 1)
            if (list.size > 1) line(r.all, last = true, sum = true)
        }
    }
}

@Composable
internal fun ReportPage(app: App) {
    val shop = app.shop
    val today = app.today
    val span = app.span(app.reportPeriod, app.reportDay ?: today)
    val oneDay = span.period == Period.DAY
    val isToday = oneDay && today in span
    val isNow = today in span
    val sold = remember(shop, span) { shop.sold(span.from, span.until) }
    // On this phone the methods have their whole number.
    val report = remember(shop, span, today, app.team) { app.summary(span).copy(methods = shop.paidByMethod(sold.paid)) }
    val mine = shop.openShift(app.user?.name ?: "")
    // The stock is what is left now, so an earlier period has none.
    val parts = ReportPart.entries.filter { it != ReportPart.Stock || isNow }
    val part = app.reportPart.takeIf { it in parts } ?: ReportPart.Summary

    Page("Report", { ShareButton { app.shareReport(span) } }) {
        item("periods") { Periods(app) }
        if (span.period != Period.ALL) item("days") {
            fun go(at: Long) { app.reportDay = at.takeIf { it < today && today !in app.span(span.period, it) } }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Arrow("‹", "${span.period.label} before") { go(startOfDay(span.from, -1)) }
                Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (isToday) Say("Today", bold = true)
                    if (isToday) Note(span.title) else Say(span.title, bold = true, align = TextAlign.Center)
                }
                Arrow("›", "${span.period.label} after", enabled = today !in span) { go(span.until) }
            }
        }
        if (isToday && shop.needsBackup(app.lastBackup, today, app.till.sync::hasSale)) item("backup") {
            Reminder(if (app.team == null) "Earlier sales have no backup." else "Some sales are only on this phone.", "Save backup", Modifier.padding(top = 12.dp)) { app.backup() }
        }
        if (isToday && mine != null) item("my shift") {
            Reminder("Your shift since ${app.shiftTime(mine.openedAt)}", "Close shift", Modifier.padding(top = 12.dp)) { app.closeShift(mine) }
        }
        item("totals") { Totals(report) }
        item("tabs") { PartTabs(parts, part) { app.reportPart = it } }
        when (part) {
            ReportPart.Summary -> {
                summary(app, report)
                shifts(app, span, isToday, mine)
                if (report.all.count == 0 && !isToday && shop.shiftsClosed(span.from, span.until).isEmpty()) nothing("No sales.")
            }
            ReportPart.Items -> if (report.items.isEmpty()) nothing("Nothing sold.") else itemsSold(report)
            ReportPart.Sales -> sales(app, sold, if (isNow) shop.unpaidSales - sold.unpaid.toSet() else emptyList(), oneDay)
            ReportPart.Stock -> stock(app)
        }
    }
}

private fun LazyListScope.nothing(text: String) = item("nothing") { Note(text, Modifier.padding(top = 20.dp)) }

/** What was paid by whom, how and when. */
private fun LazyListScope.summary(app: App, report: Summary) {
    parts("Sales people", report, report.people)
    if (report.methods.isNotEmpty()) {
        heading("Paid by")
        item("methods") {
            Column {
                val one = report.methods.size == 1
                for ((label, sum) in report.methods) Amounts(label, sum, line = !one, first = 2f)
                if (!one) Amounts("Total", report.all.paid, bold = true, line = false)
            }
        }
    }
    parts(if (report.isByMonth) "Months" else "Days", report, report.days) { part ->
        app.reportDay = startOfDay(part.at).takeIf { it < app.today }
        app.reportPeriod = if (report.isByMonth) Period.MONTH else Period.DAY
    }
    if (report.taxes.isNotEmpty()) {
        heading("Tax in these sales")
        item("taxes") { Column { report.taxes.forEachIndexed { n, (label, sum) -> Amounts(label, sum, line = n < report.taxes.lastIndex) } } }
    }
}

private fun LazyListScope.itemsSold(report: Summary) = itemsIndexed(report.items, { n, _ -> "sold $n" }) { n, i ->
    Column(if (n == 0) Modifier.padding(top = 12.dp) else Modifier) {
        Row(Modifier.padding(vertical = 11.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Say(i.name, Modifier.weight(1f, fill = false), 15.sp); Note("× ${i.qty}") }
            Say(formatMoney(i.amount), size = 15.sp, lines = 1)
        }
        if (n < report.items.lastIndex) Line(Moss.faint)
    }
}

/** Every sale of the period for each sales person, then what is owed from [earlier] days. */
private fun LazyListScope.sales(app: App, sold: Sold, earlier: List<Sale>, oneDay: Boolean) {
    val phone = app.phone
    fun date(at: Long) = shortDate(phone.dateTime(at).first, phone.dateTime(app.today).first)
    // Short amounts leave more room for what was sold.
    val owed = earlier.sumOf { it.total }
    val first = if (listOf(sold.paidTotal, sold.unpaidTotal, owed).any { formatMoney(it).length > 7 }) 1.2f else 2f
    val people = sold.byPerson()
    if (people.isEmpty()) nothing("No sales.") else {
        item("sales head") { Box(Modifier.padding(top = 12.dp)) { Columns(" ", listOf("Paid", "Unpaid"), quiet = true, first = first) } }
        people.forEachIndexed { n, (who, part) ->
            if (people.size > 1) item("sales of $n") { Say(who, Modifier.padding(top = 16.dp, bottom = 6.dp), 15.sp, bold = true) }
            val list = part.all.sortedByDescending { it.paidAt ?: it.closedAt }
            items(if (oneDay || app.allSales) list else list.take(FIRST_SALES), { it.id }) {
                val at = it.paidAt ?: it.closedAt!!
                SoldRow(app, it, (if (oneDay) "" else "${date(at)} ") + app.time(at), first)
            }
            item("sum of $n") { Amounts(if (people.size > 1) "Sub-total" else "Total", part.paidTotal, part.unpaidTotal, bold = true, line = false, first = first) }
        }
        if (!oneDay && people.any { it.second.all.size > FIRST_SALES }) item("all sales") {
            Link(if (app.allSales) "Show fewer" else "Show all ${countOf(sold.all.size, "sale")}") { app.allSales = !app.allSales }
        }
        item("hint") { Note("Tap a sale to correct it, send a receipt or mark it paid.", Modifier.padding(top = 8.dp)) }
    }
    if (earlier.isNotEmpty()) {
        heading("Owed from earlier days")
        items(earlier, { it.id }) { SoldRow(app, it, date(it.closedAt!!), first) }
        item("owed") { Amounts("Total", 0, owed, bold = true, line = false, first = first) }
    }
}

private fun LazyListScope.stock(app: App) {
    val theirs = app.rules.stock
    item("stock head") { Box(Modifier.padding(top = 12.dp)) { Columns("Item", if (theirs) listOf("Left") else listOf("Opening", "Sold", "Balance"), quiet = true, first = 1.8f) } }
    val counted = app.shop.counted
    items(app.shop.stock().filter { !theirs || it.item.code in counted }, { "stock ${it.item.code}" }) { line ->
        Columns(line.item.name, (if (theirs) listOf(line.balance) else listOf(line.opening, line.sold, line.balance)).map { "$it" }, first = 1.8f)
    }
    item("stock hint") { Note(if (theirs) "From ERPNext, less what was just sold." else "Sold since the last count, open sales included.", Modifier.padding(top = 8.dp)) }
}

internal fun App.span(period: Period, at: Long) = spanOf(period, at, ::startOfDay) { phone.dateTime(it).first }

private fun App.summary(span: Span, now: Stamp = till.stamp()) = shop.summary(span, team?.shop ?: "", now, phone::dateTime)

/** Shares what the page shows. All but the link works without internet. */
internal fun App.shareReport(span: Span): Unit = show("Share report") { close ->
    val report = remember { summary(span) }
    val link = remember { mutableStateOf(withLink) }
    Note(span.title)
    Row(
        Modifier.fillMaxWidth().toggleable(link.value, role = Role.Checkbox) { link.value = it }.padding(vertical = 6.dp),
        Arrangement.spacedBy(12.dp),
    ) {
        Tick(link.value)
        Column {
            Say("Add a link to the full report", bold = true)
            Note("Opens without Mii for $REPORT_DAYS days, for anyone who has it. The link shows no customers.")
        }
    }
    /** Large reports take a moment, which must not hold up the screens. */
    fun file(name: String, ending: String, type: String, write: () -> ByteArray) = act {
        till.note(name)
        val content = withContext(Dispatchers.Default) { write() }
        close()
        phone.share("sales-${span.file}.$ending", type, content)
    }
    Column {
        Choice("WhatsApp message", "Totals, who owes and top items", "›") {
            act {
                wantLink(link.value)
                till.note("text")
                var why: String? = null
                val address = if (!link.value) null else try {
                    linkTo(report)
                } catch (e: Refused) {
                    why = e.message
                    null
                }
                close()
                why?.let { say("Without the link: $it") }
                phone.shareText(report.asText(address, till.shop.dues()))
            }
        }
        Choice("PDF", "Every sale, to read or print", "›") { file("pdf", "pdf", "application/pdf") { report.asPdf(till.shop, span, phone::dateTime) } }
        Choice("Excel", "Every sale, to sort and add up", "›") { file("excel", "xlsx", EXCEL) { report.asExcel(till.shop, span, phone::dateTime) } }
    }
    val sent = workingLinks
    if (sent.isNotEmpty()) Link("Stop ${countOf(sent.size, "link")} sent from this phone", Modifier.fillMaxWidth()) {
        act { stopLinks(); close(); say("Those links no longer open") }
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

/** A sale with its amount under Paid or under Unpaid. [first] is how wide its name is, next to an amount. */
@Composable
private fun SoldRow(app: App, s: Sale, time: String, first: Float) = Column(Modifier.clickable(role = Role.Button) { if (s.isUnpaid) app.settle(s) else app.saleDetails(s) }) {
    val shop = app.shop
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(first)) {
            Say(shop.customers[s.customerId]?.name ?: "", size = 15.sp, bold = true)
            Note(listOf(time, if (s.isUnpaid) "" else shop.methodLabel(s), s.lines.joinToString { "${it.qty} ${it.name}" }).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        for (cell in if (s.isUnpaid) listOf("", formatMoney(s.total)) else listOf(formatMoney(s.total), "")) Number(cell, Modifier.weight(1f))
    }
    Line(Moss.faint)
}

/** The shifts closed in this time, and today also the ones that are open. Without any, only an offer to start one. */
private fun LazyListScope.shifts(app: App, span: Span, isToday: Boolean, mine: Shift?) {
    val shop = app.shop
    val closed = shop.shiftsClosed(span.from, span.until)
    val open = if (isToday) shop.shifts.values.filter { it.isOpen }.sortedBy { it.openedAt } else emptyList()
    if (closed.isEmpty() && !isToday) return
    heading("Shifts")
    items(closed + open, { "shift ${it.id}" }) { s ->
        Choice(
            s.owner.ifEmpty { "No name" }, if (s.isOpen) "Since ${app.shiftTime(s.openedAt)}" else "${app.shiftTime(s.openedAt)} to ${app.time(s.closedAt!!)}",
            if (s.isOpen) "Open" else differenceText(s.difference),
        ) { if (s.isOpen && s.id == mine?.id) app.closeShift(s) else app.shiftDetails(s) }
    }
    if (isToday && mine == null) item("start shift") {
        Note("Count the cash when you start and when you stop, to see if it is right.", Modifier.padding(vertical = 10.dp))
        Pill("Start shift") { app.startShift() }
    }
}

internal fun App.startShift(): Unit = show("Start shift") { close ->
    val cash = rememberTextFieldState()
    Field("Cash you start with", cash, hint = "0 if there is none", keyboard = KeyboardType.Decimal, last = true, focus = true)
    Submit("Start shift", this@startShift) {
        save(till.shop.startShift(price(cash.value, "cash you start with"), till.stamp()))
        close()
        say("Shift started")
    }
}

internal fun App.closeShift(shift: Shift): Unit = show("Close shift") { close ->
    val cash = rememberTextFieldState()
    val note = rememberTextFieldState()
    val counted = parseMoney(cash.value)
    // What it should be is shown only once something is entered, so that people count first.
    if (counted == null) Note("Count all the cash, also what you started with.") else {
        val expected = shop.expectedCash(shift)
        Say(differenceText(counted - expected), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, 20.sp, bold = true)
        Note("Started with ${formatMoney(shift.float)}, cash sales ${formatMoney(expected - shift.float)}, so ${formatMoney(expected)}.")
    }
    Field("Cash you counted", cash, keyboard = KeyboardType.Decimal, focus = true)
    Field("Note (optional)", note, hint = "K50 for charcoal", last = true)
    Submit("Close shift", this@closeShift) {
        save(till.shop.closeShift(shift.id, price(cash.value, "cash you counted"), note.value, phone.now()))
        close()
        say("Shift closed. ${differenceText(till.shop.shifts.getValue(shift.id).difference)}", "Undo") { act { save(till.shop.reopenShift(shift.id)) } }
    }
}

internal fun App.shiftDetails(s: Shift): Unit = show(s.owner.ifEmpty { "Shift" }) { close ->
    Note("Since ${shiftTime(s.openedAt)}" + if (s.isOpen) "" else ", closed ${shiftTime(s.closedAt!!)}")
    Column {
        Amounts("Started with", s.float)
        for ((label, sum) in shop.paidByMethod(shop.salesOf(s))) Amounts(label, sum)
        if (!s.isOpen) {
            Amounts("Cash there should be", s.expected, bold = true)
            Amounts("Cash counted", s.counted, bold = true)
        }
    }
    if (!s.isOpen) Say(differenceText(s.difference), size = 20.sp, bold = true)
    if (s.note.isNotEmpty()) Say(s.note)
    if (!s.isOpen && s.owner == user?.name && shop.openShift(s.owner) == null) Link("Open the shift again", Modifier.fillMaxWidth()) { act { save(till.shop.reopenShift(s.id)); close() } }
}

/** Records the money for a sale that was closed unpaid. */
internal fun App.settle(sale: Sale) = askMethod(sale, null) { m, change ->
    act {
        save(till.shop.settle(sale.id, m.id, phone.now(), user?.name ?: ""))
        say("Paid ${formatMoney(sale.total)}, ${m.label}" + changeText(change), "Undo") { act { save(till.shop.unsettle(sale.id)) } }
    }
}

internal fun App.saleDetails(sale: Sale): Unit = show(shop.customers[sale.customerId]?.name ?: "Sale") { close ->
    val date = phone.dateTime(sale.paidAt!!).first
    val time = time(sale.paidAt!!)
    Note(listOf("$date $time", shop.methodLabel(sale), sale.owner).filter { it.isNotEmpty() }.joinToString(" · "))
    Column {
        for (l in sale.lines) Columns("${l.qty} × ${l.name}", listOf(formatMoney(l.amount)))
        for ((tax, sum) in sale.taxes) if (!tax.included) Columns(tax.label, listOf(formatMoney(sum)))
    }
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) { Say("Total"); Say(formatMoney(sale.total), size = 22.sp, bold = true) }
    for ((tax, sum) in sale.taxes) if (tax.included) Note("${tax.label} in the total: ${formatMoney(sum)}")
    Pill("Send receipt", Modifier.fillMaxWidth(), strong = true) {
        act { till.note("receipt"); phone.share("receipt-$date-${time.replace(":", "h")}.pdf", "application/pdf", receipt(till.shop, sale, phone::dateTime)) }
    }
    Pill("Change payment method", Modifier.fillMaxWidth()) {
        askMethod(sale, null, "What should it be?") { m, _ -> act { save(till.shop.changeMethod(sale.id, m.id)); say("Changed to ${m.label}") } }
    }
    Link("Open the sale again", Modifier.fillMaxWidth()) { close(); sellAgain(sale) }
}
