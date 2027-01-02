@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

// What was earned, the cash in the drawer, and Fi

@Composable
private fun Rows(list: List<SumRow>) = Column {
    for (r in list) if (r.text == null) Amounts(r.label, r.sum, bold = r.bold, first = 2f) else Columns(r.label, listOf(r.text), first = 2f)
}

/** The report's page for an admin: gross profit first, and the rest behind its name. */
@Composable
internal fun ProfitPart(app: App, span: Span) = Column(Modifier.padding(top = 12.dp), Arrangement.spacedBy(8.dp)) {
    val shop = app.shop
    if (app.rules.stock) {
        Note("ERPNext keeps your stock and what it cost, so look there for the profit and the stock value.")
        CashFold(remember(shop, span) { shop.cashBook(span.from, span.until) })
        return@Column
    }
    val f = remember(shop, span) { shop.finances(span) }
    val p = f.profit
    if (p.items.isEmpty() && p.missing.isEmpty()) Note("Nothing sold.") else {
        Rows(p.rows())
        if (p.missing.isNotEmpty()) {
            Note("Mii did not know what ${countOf(p.missing.sumOf { it.qty }, "piece")} cost when they were sold, so they are not in the profit.")
            Fold("Sold without a known cost") {
                Column { for (i in p.missing) Amounts("${i.name} × ${i.qty}", i.sales, first = 2f) }
                Note("Record what you buy, or add the order price when you count. It counts from then on.")
            }
        }
        if (p.items.isNotEmpty()) Fold("By item") {
            Column {
                Columns(" ", listOf("Profit", "Margin"), quiet = true, first = 1.6f)
                for (i in p.items) Columns("${i.name} × ${i.qty}", listOf(formatMoney(i.gross), marginText(i.gross, i.sales) ?: "–"), first = 1.6f)
            }
        }
    }
    Fold("After expenses") {
        Rows(p.afterwards())
        if (p.unvalued > 0) Note("Lost or miscounted stock without a known cost is not in this.")
        Note("Stock you buy is no expense here. It counts when you sell it.")
    }
    Fold("Stock value") {
        Say(formatMoney(f.stockValue), size = 20.sp, bold = true)
        Note("What the stock cost you, ${if (span.until > app.phone.now()) "now" else "at the end of this time"}.")
        if (f.uncosted.isNotEmpty()) Note("Not in it, because nobody entered what they cost: ${f.uncosted.take(10).joinToString { it.item.name }}${if (f.uncosted.size > 10) " and ${f.uncosted.size - 10} more" else ""}.")
        Column { for (w in f.stock.filter { it.value != null }.take(50)) Amounts("${w.item.name} × ${w.qty}", w.value!!, first = 2f) }
    }
    CashFold(f.cash)
    Fold("How this is worked out") {
        Note(p.moneyText())
        Note("A sale counts on the day it was closed, paid or not. Each item costs the average of what you paid for the stock you had then.")
    }
}

@Composable
private fun CashFold(cash: CashBook) = Fold("Cash") { if (cash.isEmpty) Note("No cash came in or went out.") else Rows(cash.rows()) }

/** Change that goes in, or money that goes to the bank. */
internal fun App.moveCash(): Unit = show("Cash in or out") { close ->
    val app = this@moveCash
    val amount = rememberTextFieldState()
    val note = rememberTextFieldState()
    var out by remember { mutableStateOf(true) }
    var why by remember { mutableStateOf("") }
    Note("For money you did not spend, like change or cash for the bank. Expenses go under More, Petty cash.")
    Pills { for ((label, value) in listOf("Take out" to true, "Put in" to false)) Pill(label, on = out == value) { out = value; why = "" } }
    Field("Amount", amount, keyboard = KeyboardType.Decimal, focus = true)
    Pills { for (r in if (out) CASH_OUT else CASH_IN) Pill(r, on = r == why) { why = r } }
    Field("Note (optional)", note, last = true)
    val moves = shop.openShift(user?.name ?: "")?.let { shop.cashMoves(it) }.orEmpty()
    if (moves.isNotEmpty()) Fold("This shift") { CashMoves(app, moves, close) }
    Submit("Save", app) {
        val sum = price(amount.value, "amount")
        till.moveCash(if (out) -sum else sum, why, note.value)
        close()
        say("${formatMoney(sum)} ${if (out) "taken out" else "put in"}")
    }
}

@Composable
private fun CashMoves(app: App, moves: List<CashMove>, close: () -> Unit) = Column {
    val mine = app.shop.openShift(app.user?.name ?: "")?.let { app.shop.cashMoves(it) }.orEmpty()
    for (m in moves) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        val name = "${m.why}, ${formatMoney(m.amount)}"
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Say(name, bold = true)
            Note(listOf(app.time(m.at), m.note).filter { it.isNotEmpty() }.joinToString(" · "))
        }
        if (m in mine || app.isAdmin) Link("Cancel", label = "Cancel $name") { app.act { app.till.cancelCash(m.id); close(); app.say("Cancelled") } }
    }
}

/** What belongs to the cash of a shift, below its sums. */
@Composable
internal fun ShiftCash(app: App, s: Shift, close: () -> Unit) {
    val moves = app.shop.cashMoves(s)
    if (moves.isNotEmpty()) Fold("Cash put in and taken out") { CashMoves(app, moves, close) }
    val changed = app.shop.changedSince(s)
    if (changed != 0L) Note("Something of this shift was corrected or came in after it was closed. There should now have been ${formatMoney(s.expected + changed)}: ${differenceText(s.counted - s.expected - changed)}.")
}

// Fi

@Composable
internal fun FiPart(app: App, team: Team) {
    val till = app.till
    var now by remember(team) { mutableStateOf<Fi?>(null) }
    var problem by remember(team) { mutableStateOf("Connecting.") }
    var again by remember { mutableStateOf(0) }
    LaunchedEffect(team, again) {
        if (again > 0) delay(4000) // the server needs a moment to try
        tryTo({ if (now == null) problem = it }) { now = till.fiStatus() }
    }
    val show = { fi: Fi -> now = fi }
    val fi = now ?: return Note(problem)
    if (!fi.connected) {
        Note("Send your expenses and purchases to your own Fi.")
        Pill("Connect Fi") { app.connectFi(show) }
        return
    }
    Say(fi.name, bold = true)
    Note(fi.site.substringAfter("//"))
    val sending = fi.waiting - fi.failed.size
    Note(
        when {
            fi.problem != null -> "${fi.problem} It will retry."
            sending > 0 -> "Sending. $sending waiting."
            fi.failed.isNotEmpty() -> "Fi refused ${fi.failed.size}."
            else -> "Up to date."
        },
    )
    for ((error, records) in fi.failed.groupBy { it.error }) Column {
        Say(records.joinToString(", ") { app.shop.spentName(it) }, bold = true)
        Note(error)
    }
    Pills {
        Pill("What is sent") {
            app.show("What is sent") { close ->
                var expenses by remember { mutableStateOf(fi.expenses) }
                var purchases by remember { mutableStateOf(fi.purchases) }
                FiChoice(expenses, purchases, { expenses = it }) { purchases = it }
                Note("What is in Fi already stays there.")
                Submit("Save", app) { show(till.fiUse(expenses, purchases)); close() }
            }
        }
        if (fi.failed.isNotEmpty() || fi.problem != null) Pill("Try again") { app.act { show(till.fiRetry()); again++ } }
        Pill("Disconnect", label = "Disconnect Fi") {
            app.show("Disconnect Fi?") { close ->
                Say("Nothing more is sent. What is in Fi stays there.")
                Submit("Disconnect", app) { show(till.fiDisconnect()); close() }
            }
        }
    }
}

@Composable
private fun FiChoice(expenses: Boolean, purchases: Boolean, setExpenses: (Boolean) -> Unit, setPurchases: (Boolean) -> Unit) {
    Check("Expenses", "What for, the note, amount and day", expenses, setExpenses)
    Check("Purchases", "Supplier, items, and what was paid on them", purchases, setPurchases)
}

private fun App.connectFi(show: (Fi) -> Unit): Unit = show("Connect Fi") { close ->
    val link = rememberTextFieldState()
    var expenses by remember { mutableStateOf(true) }
    var purchases by remember { mutableStateOf(true) }
    var past by remember { mutableStateOf(false) }
    Note("In Fi, choose Link Device and copy the link. It works once, for 10 minutes. Anyone who has it can use your Fi, so paste it only here.")
    Field("Link from Fi", link, hint = "fi://link?site=…", keyboard = KeyboardType.Uri, last = true, focus = true)
    FiChoice(expenses, purchases, { expenses = it }) { purchases = it }
    Check("Also what is here already", "Otherwise only what you record from now on", past) { past = it }
    Submit("Connect", this@connectFi) {
        val fi = till.fiConnect(link.value, expenses, purchases, past)
        close()
        show(fi)
        say("Connected to ${fi.name}")
    }
}
