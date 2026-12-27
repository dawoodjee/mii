package mii

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private fun sales(n: Int) = if (n == 1) "1 sale" else "$n sales"

private fun App.time(at: Long) = phone.dateTime(at).second.take(5)

private fun App.shiftTime(at: Long) = if (at >= today) time(at) else "${phone.dateTime(at).first} ${time(at)}"

/** A name with one or more numbers behind it, each in a column of its own. */
@Composable
private fun Columns(name: String, cells: List<String>, bold: Boolean = false, quiet: Boolean = false) = Column {
    val size = if (quiet) 13.sp else 15.sp
    val color = if (quiet) Moss.quiet else Moss.ink
    Row(Modifier.padding(vertical = 9.dp).semantics(mergeDescendants = true) {}, Arrangement.spacedBy(8.dp)) {
        if (name.isNotEmpty() || cells.size < 3) Say(name, Modifier.weight(1.2f), size, color, bold)
        for (cell in cells) Say(cell, Modifier.weight(1f), size, color, bold, TextAlign.End, lines = 1)
    }
    Line()
}

@Composable
private fun Amounts(name: String, vararg sums: Money, bold: Boolean = false) = Columns(name, sums.map { if (it == 0L) "–" else formatMoney(it) }, bold)

@Composable
internal fun Reminder(text: String, button: String, action: () -> Unit) = Row(
    Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(RoundedCornerShape(14.dp)).background(Moss.on).padding(12.dp, 10.dp),
    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
) {
    Say(text, Modifier.weight(1f), 14.sp)
    Pill(button, action = action)
}

@Composable
private fun Total(title: String, list: List<Sale>, modifier: Modifier) = Column(modifier.clip(RoundedCornerShape(14.dp)).background(Moss.side).padding(8.dp, 12.dp).semantics(mergeDescendants = true) {}) {
    Note(title)
    Say(formatMoney(list.sumOf { it.total }), size = 17.sp, bold = true, lines = 1)
    Note(sales(list.size))
}

@Composable
internal fun ReportPage(app: App) {
    val shop = app.shop
    val today = app.today
    val day = app.reportDay ?: today
    val isToday = day == today
    val end = startOfDay(day, 1)
    val sold = remember(shop, day) { shop.sold(day, end) }
    val people = remember(sold) { sold.byPerson() }
    val mine = shop.openShift(app.user?.name ?: "")
    val earlier = if (isToday) shop.unpaidSales - sold.unpaid.toSet() else emptyList()
    // Amounts too long for three columns: Total goes below Paid and Unpaid, and names above their amounts.
    val wide = listOf(sold.paidTotal, sold.unpaidTotal, sold.total, earlier.sumOf { it.total }).any { formatMoney(it).length > 9 }

    Page("Report", { Pill("PDF", label = "PDF sales report") { app.pdfReport() } }) {
        item("day") {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Pill("‹", label = "Day before") { app.reportDay = startOfDay(day, -1) }
                Say(if (isToday) "Today, ${dayName(day)}" else dayName(day), Modifier.weight(1f), bold = true, align = TextAlign.Center)
                Pill("›", label = "Day after", enabled = !isToday) { app.reportDay = end.takeIf { it < today } }
            }
        }
        if (isToday && shop.needsBackup(app.lastBackup, today, app.till.sync::hasSale)) item("backup") {
            Reminder(if (app.team == null) "Earlier sales have no backup." else "Some sales are only on this phone.", "Save backup") { app.backup() }
        }
        if (isToday && mine != null) item("my shift") { Reminder("Your shift since ${app.shiftTime(mine.openedAt)}", "Close shift") { app.closeShift(mine) } }
        item("totals") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Total("Paid", sold.paid, Modifier.weight(1f))
                Total("Unpaid", sold.unpaid, Modifier.weight(1f))
                if (!wide) Total("Total", sold.all, Modifier.weight(1f))
            }
            if (wide) Total("Total", sold.all, Modifier.fillMaxWidth().padding(top = 8.dp))
        }
        val open = shop.openSales
        if (isToday && open.isNotEmpty()) item("open") {
            Note("Still open: ${sales(open.size)}, ${formatMoney(open.sumOf { it.total })}, not counted.", Modifier.padding(top = 8.dp))
        }
        if (people.isNotEmpty()) {
            part("Sales people")
            item("people") {
                Columns(if (wide) "" else " ", listOf("Paid", "Unpaid", "Total"), quiet = true)
                @Composable
                fun line(name: String, part: Sold, bold: Boolean = false) {
                    if (wide) Say(name, Modifier.padding(top = 12.dp), 15.sp, bold = true)
                    Amounts(if (wide) "" else name, part.paidTotal, part.unpaidTotal, part.total, bold = bold)
                }
                for ((who, part) in people) line(who, part)
                if (people.size > 1) line("Total", sold, bold = true)
            }
        }
        if (sold.paid.isNotEmpty()) {
            part("Paid by")
            item("methods") {
                val methods = shop.paidByMethod(sold.paid)
                for ((label, sum) in methods) Amounts(label, sum)
                if (methods.size > 1) Amounts("Total", sold.paidTotal, bold = true)
            }
        }
        val taxes = taxesIn(sold.all)
        if (taxes.isNotEmpty()) {
            part("Tax in these sales")
            item("taxes") { for ((tax, sum) in taxes) Amounts(tax.label, sum) }
        }
        shifts(app, day, isToday, mine)
        if (people.isNotEmpty()) {
            part("Sales")
            item("sales head") { Columns(" ", listOf("Paid", "Unpaid"), quiet = true) }
            people.forEachIndexed { n, (who, part) ->
                if (people.size > 1) item("sales of $n") { Say(who, Modifier.padding(top = 16.dp, bottom = 6.dp), 15.sp, bold = true) }
                items(part.all.sortedByDescending { it.paidAt ?: it.closedAt }, { it.id }) { SoldRow(app, it) }
                item("sum of $n") { Amounts(if (people.size > 1) "Sub-total" else "Total", part.paidTotal, part.unpaidTotal, bold = true) }
            }
            item("hint") { Note("Tap a sale to correct it, send a receipt or mark it paid.", Modifier.padding(top = 8.dp)) }
        }
        if (earlier.isNotEmpty()) {
            part("Owed from earlier days")
            items(earlier, { it.id }) { SoldRow(app, it, app.phone.dateTime(it.closedAt!!).first) }
            item("owed") { Amounts("Total", 0, earlier.sumOf { it.total }, bold = true) }
        }
        if (isToday) {
            val theirs = app.rules.stock
            part("Stock")
            item("stock head") { Columns("Item", if (theirs) listOf("Left") else listOf("Opening", "Sold", "Balance"), quiet = true) }
            val counted = shop.counted
            items(shop.stock().filter { !theirs || it.item.code in counted }, { "stock ${it.item.code}" }) { line ->
                Columns(line.item.name, (if (theirs) listOf(line.balance) else listOf(line.opening, line.sold, line.balance)).map { "$it" })
            }
            item("stock hint") { Note(if (theirs) "From ERPNext, less what was just sold." else "Sold since the last count, open sales included.", Modifier.padding(top = 8.dp)) }
        }
    }
}

/** A sale with its amount under Paid or under Unpaid. */
@Composable
private fun SoldRow(app: App, s: Sale, time: String = app.time(s.paidAt ?: s.closedAt!!)) = Column(Modifier.clickable(role = Role.Button) { if (s.isUnpaid) app.settle(s) else app.saleDetails(s) }) {
    val shop = app.shop
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), Arrangement.spacedBy(8.dp)) {
        Column(Modifier.weight(1.2f)) {
            Say(shop.customers[s.customerId]?.name ?: "", size = 15.sp, bold = true)
            Note(listOf(time, if (s.isUnpaid) "" else shop.methodLabel(s), s.lines.joinToString { "${it.qty} ${it.name}" }).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        for (cell in if (s.isUnpaid) listOf("", formatMoney(s.total)) else listOf(formatMoney(s.total), "")) Say(cell, Modifier.weight(1f), 15.sp, align = TextAlign.End, lines = 1)
    }
    Line()
}

/** The shifts closed on this day, and today also the ones that are open. Without any, only an offer to start one. */
private fun LazyListScope.shifts(app: App, day: Long, isToday: Boolean, mine: Shift?) {
    val shop = app.shop
    val closed = shop.shiftsClosed(day, startOfDay(day, 1))
    val open = if (isToday) shop.shifts.values.filter { it.isOpen }.sortedBy { it.openedAt } else emptyList()
    if (closed.isEmpty() && !isToday) return
    part("Shifts")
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

internal fun App.pdfReport(): Unit = show("Sales report") { close ->
    Note("A PDF to keep or send.")
    val shown = reportDay
    val choices = listOf("Today" to today, "Last 7 days" to startOfDay(today, -6), "All sales" to 0L)
    for ((label, from) in if (shown == null) choices else listOf(dayName(shown) to shown) + choices) Pill(label, Modifier.fillMaxWidth()) {
        act {
            till.note("pdf")
            val now = till.stamp()
            val date = phone.dateTime(now.at).first
            val first = phone.dateTime(from).first
            val period = when (from) {
                today -> date
                shown -> first
                0L -> "All sales up to $date"
                else -> "$first to $date"
            }
            close()
            val name = if (from == shown) "sales-$period.pdf" else "sales-$date-${label.lowercase().replace(' ', '-')}.pdf"
            val until = if (from == shown) startOfDay(from, 1) else Long.MAX_VALUE
            phone.share(name, "application/pdf", salesReport(till.shop, period, from, now, until, phone::dateTime))
        }
    }
}
