@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

internal val host = SERVER.substringAfter("//")

/** Asks the server for something to show. What goes wrong is said by [failed]. */
internal suspend fun <T> tryTo(failed: (String) -> Unit = {}, ask: suspend () -> T): T? = try {
    ask()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    failed(e.message ?: "That did not work")
    null
}

@Composable
internal fun Sharing(app: App) {
    val team = app.team ?: return Section("Phones") {
        Note("Keep a copy on the server and sell from more phones.")
        Pills {
            Pill("Share this shop") { app.startSharing() }
            Pill("Join with a code") { app.joinShop() }
        }
    }
    val server = app.till.server
    // Asked again when a panel closes, because most of them change something here.
    val closed = app.sheet == null
    var phones by remember(team) { mutableStateOf(emptyList<TeamPhone>()) }
    var recovery by remember(team) { mutableStateOf<Pair<Boolean, Int?>>(false to null) }
    LaunchedEffect(team, closed) {
        if (!closed) return@LaunchedEffect
        app.till.sharer.soon(0)
        tryTo { phones = server.teamPhones(team) }
        tryTo { recovery = true to server.recoveryAge(team) }
    }
    Section("Phones") {
        Say(team.shop, bold = true)
        val n = app.waiting
        val left = if (n == 1) "1 change is" else "$n changes are"
        Note(
            when {
                app.problem != null -> app.problem + if (n > 0) " $left waiting." else ""
                n > 0 -> "Sending. $left waiting."
                app.sharedAt == 0L -> "Connecting."
                else -> "Up to date. Last checked ${app.phone.dateTime(app.sharedAt).second.take(5)}."
            },
        )
        Column { for (p in phones) Choice(p.name.ifBlank { "No name" }, if (p.me) "This phone" else seenText(p.seen)) { if (p.me) app.stopSharing() else app.cutOff(team, p) } }
        Pills {
            Pill("Add a phone") { app.invite(team) }
            Pill("Stop sharing") { app.stopSharing() }
        }
        val (asked, age) = recovery
        if (asked) Reminder(
            if (age == null) "If you lose this phone, a recovery code brings your shop back." else "Recovery code made ${agoText(age)}.",
            if (age == null) "Get the code" else "Make a new one",
        ) { if (age == null) app.recovery() else app.renewRecovery() }
    }
    val plan = app.rules.plan
    if (plan.name != null || plan.ask) Section("Privacy and support") {
        Choice(
            plan.name ?: "Choose a plan",
            when {
                plan.name == null -> "Nothing is analysed until you choose."
                plan.ask -> "Paid until ${plan.until}. Nothing is analysed now."
                plan.waiting -> "Waiting for your payment. Nothing is analysed."
                plan.until != null -> "Paid until ${plan.until}"
                else -> "Tap to see what we do with your data."
            },
        ) { app.choosePlan() }
    }
    Section("ERPNext") { ErpNextPart(app, team) }
    if (app.isAdmin) Section("Fi") { FiPart(app, team) }
}

// Phones

internal fun App.startSharing(title: String = "Share this shop", why: String? = null): Unit = show(title) { close ->
    val name = rememberTextFieldState()
    val phoneName = rememberTextFieldState(this@startSharing.phoneName)
    if (why != null) Say(why)
    Note("Items and sales are copied to $host. Other phones can join.")
    Field("Shop name", name, focus = why == null)
    Field("Name of this phone", phoneName, hint = "For example, Till", last = true)
    Submit("Start sharing", this@startSharing) { till.startSharing(name.value, phoneName.value.ifBlank { "Phone" }); close(); recovery() }
    if (why != null) Link("Not today", Modifier.fillMaxWidth()) { close() }
}

/** A code large enough to read out, or a line until it is there. */
@Composable
internal fun Code(code: String?) = Say(code ?: "…", Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, 26.sp, bold = true, align = TextAlign.Center)

/** The code is shown once: the server keeps no copy that could be read. */
private fun App.recovery(): Unit = show("Recovery code") { close ->
    var code by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { code = tryTo(::say) { till.server.recoveryCode(checkNotNull(till.team)).chunked(4).joinToString(" ") } }
    Code(code)
    Note("Lost your phone? Enter this on a new one under Restore a shop. Keep it private: it opens your shop.")
    Pill("Send it to myself", Modifier.fillMaxWidth(), strong = true, enabled = code != null) {
        phone.shareText("Recovery code of ${team?.shop} for Mii POS ($host/pos): $code") { close() }
    }
}

private fun App.renewRecovery(): Unit = show("Make a new code?") { _ ->
    Say("The old code stops working.")
    Pill("Make a new code", Modifier.fillMaxWidth(), strong = true) { recovery() }
}

/** As long as the server keeps an invitation, less the time that it took to get here. */
private const val INVITE_TIME = 590_000L

private fun App.invite(team: Team): Unit = show("Add a phone") { close ->
    var code by remember { mutableStateOf<String?>(null) }
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(late) {
        if (late) return@LaunchedEffect
        val before = tryTo(::say) {
            code = till.server.inviteCode(team)
            till.server.teamPhones(team).map { it.id }.toSet()
        } ?: return@LaunchedEffect
        val until = phone.now() + INVITE_TIME
        while (true) {
            delay(3000)
            if (phone.now() > until) { code = null; late = true; break }
            // Losing the connection for a moment is no reason to stop looking.
            val new = tryTo { till.server.teamPhones(team).firstOrNull { it.id !in before } } ?: continue
            close()
            say("${new.name} joined")
            break
        }
    }
    Note("Open Mii on the other device, choose Join a shop, and scan this.")
    if (late) Pill("This code is too old. Make a new one", Modifier.fillMaxWidth(), strong = true) { late = false } else {
        Box(Modifier.fillMaxWidth().height(240.dp), Alignment.Center) { code?.let { QrPicture(inviteLink(SERVER, it), "QR code to join ${team.shop}", Modifier.size(240.dp)) } }
        Code(code?.chunked(4)?.joinToString(" "))
        Note("Or enter the code. It works once, for 10 minutes.")
    }
}

private fun App.stopSharing(): Unit = show("Stop sharing?") { close ->
    Say("This phone keeps what it has, but gets nothing new.")
    if (waiting > 0) Say(if (waiting == 1) "1 change was not sent yet." else "$waiting changes were not sent yet.")
    Submit("Stop sharing", this@stopSharing) {
        val old = till.team
        till.leaveTeam()
        close()
        if (old != null) phone.start({}) { till.server.removePhone(old, old.phone) }
    }
}

private fun App.cutOff(team: Team, other: TeamPhone): Unit = show(other.name) { close ->
    Say("It keeps its sales, but gets nothing new.")
    Submit("Remove ${other.name}", this@cutOff) { till.server.removePhone(team, other.id); close() }
}

private fun seenText(seconds: Int?) = if (seconds == null) "Not seen yet" else "Seen ${agoText(seconds)}"

private fun agoText(seconds: Int) = when {
    seconds < 60 -> "just now"
    seconds < 3600 -> "${seconds / 60} min ago"
    seconds < 86_400 -> "${seconds / 3600} h ago"
    else -> "${seconds / 86_400} days ago"
}

// Plans

/** Says plainly what a free shop gives, and what a paying one keeps to itself. */
internal fun App.choosePlan(): Unit = show("Privacy and support") { close ->
    val app = this@choosePlan
    val links = LocalUriHandler.current
    var offers by remember { mutableStateOf<Offers?>(null) }
    var problem by remember { mutableStateOf("Loading.") }
    LaunchedEffect(Unit) { offers = tryTo({ problem = it }) { till.server.offers(checkNotNull(till.team)) } }
    Say("On the free plan we analyse what your shop shares. Paid plans limit that or stop it.")
    val now = offers
    if (now == null) Note(problem) else {
        for (o in now.plans) Column(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(8.dp)) {
            Line()
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceBetween) { Heading(o.title, Modifier.weight(1f)); Say(o.price, bold = true) }
            Say(o.privacy)
            Note(o.support)
            if (o.title == rules.plan.name && !rules.plan.ask) Note("Your plan")
            else Pill(if (o.free) "Agree and use for free" else "Choose ${o.title}", Modifier.fillMaxWidth()) {
                act {
                    till.choosePlan(o.title)
                    close()
                    if (o.free) say("You can change this in More") else howToPay(o, now)
                }
            }
        }
        val contact = now.contact
        if (now.left == 0) Note("All founder places are taken, so the private plans are not on offer now." + if (contact.isEmpty()) "" else " Write to $contact to be told when they are back.")
        else if (now.left != null) Note("Founder places left: ${now.left}. A place is yours once your payment is in.")
        else if (now.plans.all { it.free }) Note("The private plans have no price yet." + if (contact.isEmpty()) "" else " Write to $contact.")
        Note("We use it to improve Mii and to learn how shops sell. Tell your customers and staff if their names are included. The free plan always includes this. To end it, choose another plan or stop sharing.")
        Link("Privacy page") { links.openUri("$SERVER/privacy") }
    }
    Link("Not now", Modifier.fillMaxWidth()) { app.close(app.sheet) }
}

private fun App.howToPay(o: Offer, offers: Offers): Unit = show("${o.title}: ${o.price}") { close ->
    Say(offers.howToPay.ifEmpty { "We will tell you how to pay." })
    if (offers.contact.isNotEmpty()) Say("Questions: ${offers.contact}")
    Note("Nothing of your shop is analysed from now on, also while your payment is on its way.")
    Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
}

// ERPNext

@Composable
private fun ErpNextPart(app: App, team: Team) {
    val server = app.till.server
    var now by remember(team) { mutableStateOf<ErpNext?>(null) }
    var problem by remember(team) { mutableStateOf("Connecting.") }
    var again by remember { mutableStateOf(0) }
    LaunchedEffect(team, again) {
        if (again > 0) delay(4000) // the server needs a moment to try
        tryTo({ if (now == null) problem = it }) { now = server.erpStatus(team) }
    }
    val show = { erp: ErpNext -> now = erp }
    val erp = now ?: return Note(problem)
    if (!erp.connected) {
        Note("Send your sales to your own ERPNext.")
        if (erp.here) Note("For the ERPNext on $host, open Mii Settings there. It needs no API key.")
        Pill("Connect ERPNext") { app.connectErpNext(team, show) }
        return
    }
    Say(erp.company, bold = true)
    Note(erp.url.substringAfter("//"))
    val sending = erp.waiting - erp.failed.size
    Note(
        when {
            erp.problem != null -> "${erp.problem} It will retry."
            sending > 0 -> "Sending. $sending waiting."
            erp.failed.isNotEmpty() -> "ERPNext refused ${erp.failed.size}. Fix it there, then try again."
            else -> "Up to date."
        },
    )
    for ((error, records) in erp.failed.groupBy { it.error }) Column {
        Say(records.joinToString(", ") { app.recordName(it) }, bold = true)
        Note(error)
    }
    Column {
        Choice("Items and prices", erp.priceList ?: "Mii's own") {
            app.useErpNext(
                "Items and prices", erp.priceList, "Use ERPNext's items",
                "Items, prices, customers and payment methods come from ERPNext. You change them there.", "Which price list?", { on, name -> server.erpItems(team, on, name) }, show,
            )
        }
        Choice("Stock", erp.warehouse ?: "Mii's own") {
            app.useErpNext(
                "Stock", erp.warehouse, "Use ERPNext's stock",
                "Phones show ERPNext's stock, and each new sale is taken out of it. You count it there.", "Which warehouse?", { on, name -> server.erpStock(team, on, name) }, show,
            )
        }
    }
    Pills {
        Pill(if (erp.failed.isNotEmpty() || erp.problem != null) "Try again" else "Check now") { app.act { show(server.erpRetry(team)); again++ } }
        Pill("Disconnect") {
            app.show("Disconnect ERPNext?") { close ->
                Say("New sales are no longer sent.")
                Submit("Disconnect", app) { show(server.erpDisconnect(team)); close() }
            }
        }
    }
}

/** A question that only comes up when ERPNext has several of something. */
@Composable
private fun Which(question: String, names: List<String>, picked: String?, pick: (String) -> Unit) {
    if (names.isEmpty()) return
    Note(question)
    Pills { for (name in names) Pill(name, on = name == picked) { pick(name) } }
}

/** Turns a part of the link on, with the price list or warehouse to use, or off if it is on. [now] is the one in use. */
private fun App.useErpNext(
    title: String, now: String?, start: String, what: String, which: String,
    use: suspend (Boolean, String?) -> ErpNext, show: (ErpNext) -> Unit,
): Unit = show(title) { close ->
    fun done(erp: ErpNext) {
        close()
        show(erp)
        till.sharer.soon(0)
    }
    if (now != null) {
        Say("Now from $now.")
        Submit("Use Mii's own", this@useErpNext) { done(use(false, null)) }
        return@show
    }
    var names by remember { mutableStateOf(emptyList<String>()) }
    var picked by remember { mutableStateOf<String?>(null) }
    Note(what)
    Which(which, names, picked) { picked = it }
    Submit(start, this@useErpNext) {
        val erp = use(true, picked)
        if (erp.choices.isEmpty()) done(erp) else names = erp.choices
    }
}

private fun App.recordName(r: ErpRefusal): String = when (r.kind) {
    "item" -> shop.items[r.id]?.name
    "customer" -> shop.customers[r.id]?.name
    "method" -> shop.methods[r.id]?.label
    else -> shop.sales[r.id]?.let { s -> "Sale of ${formatMoney(s.total)} to ${shop.customers[s.customerId]?.name}" }
} ?: "A ${r.kind}"

private fun App.connectErpNext(team: Team, show: (ErpNext) -> Unit): Unit = show("Connect ERPNext") { close ->
    val url = rememberTextFieldState()
    val key = rememberTextFieldState()
    val secret = rememberTextFieldState()
    var names by remember { mutableStateOf(emptyList<String>()) }
    var picked by remember { mutableStateOf<String?>(null) }
    Note("In ERPNext: your user, Settings, API Access, Generate Keys. The user must be allowed to make items, customers, invoices and payments.")
    Field("ERPNext address", url, hint = "https://shop.example.com", keyboard = KeyboardType.Uri, focus = true)
    Field("API key", key)
    Field("API secret", secret, last = true)
    Which("Which company is this shop?", names, picked) { picked = it }
    Submit("Connect", this@connectErpNext) {
        val erp = till.server.erpConnect(team, url.value, key.value, secret.value, picked)
        if (erp.choices.isNotEmpty()) { names = erp.choices; return@Submit }
        close()
        show(erp)
        till.sharer.soon(0)
        say("Connected to ${erp.company}")
    }
}
