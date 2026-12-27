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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun App.time(at: Long) = phone.dateTime(at).second.take(5)

private fun App.shiftTime(at: Long) = if (at >= today) time(at) else "${phone.dateTime(at).first} ${time(at)}"

/** A name with one or more numbers behind it, each in a column of its own. With [open], a tap on it opens more. */
@Composable
private fun Columns(name: String, cells: List<String>, bold: Boolean = false, quiet: Boolean = false, line: Boolean = true, open: (() -> Unit)? = null) =
    Column(if (open == null) Modifier else Modifier.clickable(role = Role.Button, onClick = open)) {
        val size = if (quiet) 13.sp else 15.sp
        val color = if (quiet) Moss.quiet else Moss.ink
        Row(Modifier.padding(vertical = if (quiet) 6.dp else 11.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp)) {
            if (name.isNotEmpty() || cells.size < 3) Say(name, Modifier.weight(1.2f), size, if (open == null) color else Moss.strong, bold)
            for (cell in cells) Say(cell, Modifier.weight(1f), size, color, bold, TextAlign.End, lines = 1)
        }
        if (line) Line(Moss.faint)
    }

@Composable
private fun Amounts(name: String, vararg sums: Money, bold: Boolean = false, line: Boolean = true, open: (() -> Unit)? = null) =
    Columns(name, sums.map { if (it == 0L) "–" else formatMoney(it) }, bold, line = line, open = open)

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

/** The one large number of the report, and what it is made of. */
@Composable
private fun Totals(r: Summary) = Column(Modifier.fillMaxWidth().padding(top = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    BasicText(
        formatMoney(r.all.total), style = TextStyle(Moss.ink, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, fontFeatureSettings = "tnum"),
        maxLines = 1, autoSize = TextAutoSize.StepBased(16.sp, 44.sp, 1.sp),
    )
    Note(countOf(r.all.count, "sale"), Modifier.padding(top = 6.dp))
    if (r.all.count > 0) Row(Modifier.fillMaxWidth().padding(top = 24.dp).height(IntrinsicSize.Min)) {
        @Composable
        fun half(title: String, sum: Money) = Column(Modifier.weight(1f).semantics(mergeDescendants = true) {}, horizontalAlignment = Alignment.CenterHorizontally) {
            Note(title)
            Say(formatMoney(sum), size = 18.sp, bold = true, lines = 1)
        }
        half("Paid", r.all.paid)
        Box(Modifier.width(1.dp).fillMaxHeight().background(Moss.line))
        half("Unpaid", r.all.unpaid)
    }
    @Composable
    fun line(text: String) = Say(text, Modifier.padding(top = 12.dp), 13.sp, Moss.quiet, align = TextAlign.Center)
    if (r.open.count > 0) line("Still open: ${countOf(r.open.count, "sale")}, ${formatMoney(r.open.total)}, not counted.")
    if (r.owed.count > 0) line("Owed from other days: ${countOf(r.owed.count, "sale")}, ${formatMoney(r.owed.total)}.")
}

/** Sales by person or by day. Without anything unpaid there is only the one amount. */
private fun LazyListScope.parts(title: String, r: Summary, list: List<Part>, open: ((Part) -> Unit)? = null) {
    if (list.isEmpty()) return
    // Amounts too long for three columns get a line of their own, below the name.
    val wide = listOf(r.all.paid, r.all.unpaid, r.all.total).any { formatMoney(it).length > 9 }
    val split = r.all.unpaid > 0
    heading(title)
    item("list $title") {
        @Composable
        fun line(p: Part, last: Boolean, sum: Boolean = false) {
            val tap = open?.takeIf { !sum }?.let { { it(p) } }
            if (!split) return Amounts(p.name, p.total, bold = sum, line = !last, open = tap)
            if (wide) Say(p.name, Modifier.padding(top = 14.dp), 15.sp, if (tap == null) Moss.ink else Moss.strong, bold = true)
            Amounts(if (wide) "" else p.name, p.paid, p.unpaid, p.total, bold = sum, line = !last, open = tap)
        }
        Column {
            if (split) Columns(if (wide) "" else " ", listOf("Paid", "Unpaid", "Total"), quiet = true)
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
    val report = remember(shop, span, today, app.team) { app.summary(span) }
    val sold = remember(shop, span) { shop.sold(span.from, span.until) }
    val mine = shop.openShift(app.user?.name ?: "")

    Page("Report", { Pill("Share", label = "Share this report") { app.shareReport(span) } }) {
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
        parts("Sales people", report, report.people)
        if (report.methods.isNotEmpty()) {
            heading("Paid by")
            item("methods") {
                Column {
                    val one = report.methods.size == 1
                    for ((label, sum) in report.methods) Amounts(label, sum, line = !one)
                    if (!one) Amounts("Total", report.all.paid, bold = true, line = false)
                }
            }
        }
        parts(if (report.isByMonth) "Months" else "Days", report, report.days) { part ->
            app.reportDay = startOfDay(part.at).takeIf { it < today }
            app.reportPeriod = if (report.isByMonth) Period.MONTH else Period.DAY
        }
        if (report.items.isNotEmpty()) {
            heading("Items sold")
            val shown = if (app.allItems) report.items else report.items.take(TOP_ITEMS)
            itemsIndexed(shown, { n, _ -> "sold $n" }) { n, i ->
                Column {
                    Row(Modifier.padding(vertical = 11.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        Row(Modifier.weight(1f), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) { Say(i.name, Modifier.weight(1f, fill = false), 15.sp); Note("× ${i.qty}") }
                        Say(formatMoney(i.amount), size = 15.sp, lines = 1)
                    }
                    if (n < shown.lastIndex) Line(Moss.faint)
                }
            }
            if (report.items.size > TOP_ITEMS) item("more items") { Link(if (app.allItems) "Show fewer" else "Show all ${report.items.size}") { app.allItems = !app.allItems } }
        }
        if (report.taxes.isNotEmpty()) {
            heading("Tax in these sales")
            item("taxes") { Column { report.taxes.forEachIndexed { n, (label, sum) -> Amounts(label, sum, line = n < report.taxes.lastIndex) } } }
        }
        shifts(app, span, isToday, mine)
        if (!oneDay) return@Page
        val people = sold.byPerson()
        if (people.isNotEmpty()) {
            heading("Sales")
            val split = sold.unpaid.isNotEmpty()
            if (split) item("sales head") { Columns(" ", listOf("Paid", "Unpaid"), quiet = true) }
            people.forEachIndexed { n, (who, part) ->
                if (people.size > 1) item("sales of $n") { Say(who, Modifier.padding(top = 16.dp, bottom = 6.dp), 15.sp, bold = true) }
                items(part.all.sortedByDescending { it.paidAt ?: it.closedAt }, { it.id }) { SoldRow(app, it, split) }
                if (split) item("sum of $n") { Amounts(if (people.size > 1) "Sub-total" else "Total", part.paidTotal, part.unpaidTotal, bold = true, line = false) }
                else if (people.size > 1) item("sum of $n") { Amounts("Sub-total", part.total, bold = true, line = false) }
            }
            item("hint") { Note("Tap a sale to correct it, send a receipt or mark it paid.", Modifier.padding(top = 8.dp)) }
        }
        val earlier = if (isToday) shop.unpaidSales - sold.unpaid.toSet() else emptyList()
        if (earlier.isNotEmpty()) {
            heading("Owed from earlier days")
            items(earlier, { it.id }) { SoldRow(app, it, false, app.phone.dateTime(it.closedAt!!).first) }
            item("owed") { Amounts("Total", earlier.sumOf { it.total }, bold = true, line = false) }
        }
        if (isToday) {
            val theirs = app.rules.stock
            heading("Stock")
            item("stock head") { Columns("Item", if (theirs) listOf("Left") else listOf("Opening", "Sold", "Balance"), quiet = true) }
            val counted = shop.counted
            items(shop.stock().filter { !theirs || it.item.code in counted }, { "stock ${it.item.code}" }) { line ->
                Columns(line.item.name, (if (theirs) listOf(line.balance) else listOf(line.opening, line.sold, line.balance)).map { "$it" })
            }
            item("stock hint") { Note(if (theirs) "From ERPNext, less what was just sold." else "Sold since the last count, open sales included.", Modifier.padding(top = 8.dp)) }
        }
    }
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
            Note("Opens without Mii for $REPORT_DAYS days, for anyone who has it. Shows no customers.")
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
        Choice("WhatsApp message", "Totals, sales people and top items", "›") {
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
                phone.shareText(report.asText(address))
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

/** A sale with its amount, which with [split] is under Paid or under Unpaid. */
@Composable
private fun SoldRow(app: App, s: Sale, split: Boolean, time: String = app.time(s.paidAt ?: s.closedAt!!)) = Column(Modifier.clickable(role = Role.Button) { if (s.isUnpaid) app.settle(s) else app.saleDetails(s) }) {
    val shop = app.shop
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1.2f)) {
            Say(shop.customers[s.customerId]?.name ?: "", size = 15.sp, bold = true)
            Note(listOf(time, if (s.isUnpaid) "" else shop.methodLabel(s), s.lines.joinToString { "${it.qty} ${it.name}" }).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        for (cell in if (!split) listOf(formatMoney(s.total)) else if (s.isUnpaid) listOf("", formatMoney(s.total)) else listOf(formatMoney(s.total), "")) Say(cell, Modifier.weight(1f), 15.sp, align = TextAlign.End, lines = 1)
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
