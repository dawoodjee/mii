package mii

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.ImageBitmap
import kotlin.io.encoding.Base64
import kotlinx.coroutines.*
import org.jetbrains.compose.resources.decodeToImageBitmap

enum class Tab { Sell, Items, Stock, Report, More }

/** A panel over the page. [content] gets a function that closes it. */
class Sheet(val title: String, val content: @Composable ColumnScope.(close: () -> Unit) -> Unit)

class Toast(val text: String, val action: String?, val run: () -> Unit)

/** A link to a report, sent [at]. Whoever has [stop] can make it stop working. */
class SentLink(val id: String, val stop: String, val at: Long)

private const val AWAY = 5 * 60_000L
/** How long until the server is asked again for a newer app. */
private const val LOOK_AGAIN = 6 * 3_600_000L

/** What is on the screens, and what happens when someone touches them. There is one for as long as the app runs. */
class App(internal val phone: Phone, private val scope: CoroutineScope) : Screen {
    val till = Till(phone, this)

    // What the screens show of the till. Only [refresh] sets these, so that a screen never shows something that is not stored.
    var shop by mutableStateOf(Shop())
        private set
    var users by mutableStateOf(emptyList<User>())
        private set
    var user by mutableStateOf<User?>(null)
        private set
    var team by mutableStateOf<Team?>(null)
        private set
    var rules by mutableStateOf(Rules())
        private set
    val isAdmin: Boolean get() = user?.admin == true
    /** What happens by itself after a payment on this phone. */
    var receipts by mutableStateOf(Receipts())
        private set
    /** Why sharing does not work at the moment. */
    var problem by mutableStateOf<String?>(null)
        private set

    /** How many changes the server does not have yet. */
    var waiting by mutableStateOf(0)
        private set
    /** When the server last had everything, or 0. */
    var sharedAt by mutableStateOf(0L)
        private set
    /** When a backup was last saved from this phone, or 0. */
    var lastBackup by mutableStateOf(0L)
        private set

    var open by mutableStateOf(false)
        private set
    /** What has to happen before this phone can sell. */
    var door by mutableStateOf(Door.LOCKED)
        private set
    /** Sales that only this phone has. */
    var unsynced by mutableStateOf(0)
        private set
    /** Where someone is on the pages before the till. */
    internal val setup = SetupState()
    /** Why the app can't open at all. */
    var broken by mutableStateOf<String?>(null)
        private set
    var today by mutableStateOf(startOfDay(phone.now()))
        private set
    var tab by mutableStateOf(Tab.Sell)
        private set
    /** The day the report shows, or one in its week or month, as its first moment. Null is today, also after midnight passes. */
    var reportDay by mutableStateOf<Long?>(null)
    var reportPeriod by mutableStateOf(Period.DAY)
    internal var reportPart by mutableStateOf(ReportPart.Summary)
    /** Whether a report longer than a day shows every sale. */
    var allSales by mutableStateOf(false)
    /** The links to reports that this phone sent and that may still work. */
    var sentLinks by mutableStateOf(emptyList<SentLink>())
        private set
    /** Whether a report was last sent with a link. */
    var withLink by mutableStateOf(true)
        private set
    /** Whether a bill was last sent with a link. */
    internal var withBillLink = true
        private set
    /** What the person wrote last with a bill, until the app is closed, so that it need not be typed for each one. */
    internal val written = mutableMapOf<BillState, String>()
    var customerId by mutableStateOf(WALK_IN)
        private set
    /** The category that is shown, or null for the most popular items. */
    var group by mutableStateOf<String?>(null)
    var asList by mutableStateOf(false)
        private set
    var sheet by mutableStateOf<Sheet?>(null)
        private set
    var toast by mutableStateOf<Toast?>(null)
        private set

    /** A newer app that the server offers. */
    var update by mutableStateOf<Update?>(null)
        private set
    /** How much of it is here while it is downloaded, from 0 to 1. */
    var updating by mutableStateOf<Float?>(null)
        private set
    /** Whether it only has to be installed. */
    var updateHere by mutableStateOf(false)
        private set
    var updateProblem by mutableStateOf<String?>(null)
        private set
    private var looking = false
    private var lookedAt = 0L

    /** Who the PIN screen asks for. */
    private var expected by mutableStateOf<String?>(null)
    val atTheDoor: User? get() = users.firstOrNull { it.id == expected } ?: users.firstOrNull()

    private var toastTimer: Job? = null
    /** What went wrong last. It goes away as soon as something works. */
    private var complaint: Toast? = null
    private var leftAt = 0L

    val phoneName get() = phone.name

    init { start() }

    fun start() {
        broken = null
        scope.launch {
            try {
                till.open()
                asList = phone.recall("list") == "1"
                expected = phone.recall("user")
                lastBackup = phone.recall("backup")?.toLongOrNull() ?: 0
                withLink = phone.recall("link") != "0"
                withBillLink = phone.recall("bill link") != "0"
                sentLinks = phone.recall("links").orEmpty().lines().map { it.split(" ") }.filter { it.size == 3 }.map { (id, stop, at) -> SentLink(id, stop, at.toLong()) }
                till.sharer.onStatus = ::refresh
                refresh()
                open = true
                answerInvitation()
                if (till.team != null) till.sharer.soon(0)
                lookForUpdate()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                broken = e.message ?: "Unknown problem"
            }
        }
        scope.launch {
            while (true) { // moves on from "Today" at midnight
                delay(30_000)
                today = startOfDay(phone.now())
            }
        }
    }

    private fun refresh() {
        shop = till.shop
        users = till.users
        user = till.user
        team = till.team
        rules = till.rules
        receipts = till.receipts
        problem = till.sharer.problem
        door = till.door
        unsynced = if (till.team == null) 0 else unsyncedSales(till.shop, till.sync)
        waiting = if (till.team == null) 0 else waiting(till.shop, till.sync).size
        sharedAt = till.sharer.lastDone
        if (customerId !in shop.customers) customerId = WALK_IN
    }

    /** Runs actions one after another, so quick taps never overwrite each other, and shows the result only once saved. */
    fun act(block: suspend () -> Unit): Job = scope.launch {
        try {
            phone.inTurn(block)
            if (toast === complaint) toast = null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            till.note("error")
            say(e.message ?: "That did not work")
            complaint = toast
        }
        refresh()
    }

    /** Starts something that waits for the server, without holding up the taps that come after it. */
    internal fun go(block: suspend () -> Unit) = phone.start({ till.note("error"); say(it.message ?: "That did not work") }, block)

    internal suspend fun save(next: Shop) = till.save(next)

    override fun changed() = refresh()
    override fun cutOff(name: String) { refresh(); say("No longer sharing $name. Sales stay here.") }
    override fun usersForgotten() { lockScreens(); refresh() }
    override fun paidTwice(text: String) = say(text, "OK")
    override fun failed(text: String) = say(text, "OK")

    // What is on top of the page

    fun say(text: String, action: String? = null, run: () -> Unit = {}) {
        val new = Toast(text, action, run)
        toast = new
        toastTimer?.cancel()
        val time = if (action != null) 8_000L else 3_500L
        toastTimer = scope.launch {
            delay(time)
            // A print window or WhatsApp lay over it, and Undo is still worth a look.
            if (!phone.visible) { while (!phone.visible) delay(500); delay(time) }
            if (toast === new) toast = null
        }
    }

    fun clearToast() { toast = null }

    fun show(title: String, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) { sheet = Sheet(title, content) }

    /** Closes the panel [which], unless another one took its place already. */
    fun close(which: Sheet?) { if (sheet === which) sheet = null }

    fun open(next: Tab) { tab = next; reportDay = null; till.note(next.name) }

    // Coming and going

    /** Locks after the app was out of sight for five minutes. */
    fun cameBack() {
        phone.visible = true
        today = startOfDay(phone.now())
        if (user != null && leftAt > 0 && phone.now() - leftAt > AWAY) lock()
        if (open) till.wake()
        if (open && till.team != null) till.sharer.soon(0)
        if (open) lookForUpdate()
    }

    fun wentAway() {
        phone.visible = false
        leftAt = phone.now()
    }

    // A newer app

    /** At the start and a few times a day. Without a connection nobody hears of it, and the next time is when the app is opened again. */
    private fun lookForUpdate() {
        val mine = phone.updates ?: return
        if (looking || updating != null || (lookedAt > 0 && phone.now() - lookedAt in 0 until LOOK_AGAIN)) return
        looking = true
        scope.launch {
            try {
                val found = phone.findUpdate(mine)
                lookedAt = phone.now()
                if (found?.sha256 != update?.sha256) { updateHere = false; updateProblem = null }
                update = found
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // It is not worth a word.
            } finally {
                looking = false
            }
        }
    }

    /** Downloads the update, and then lets Android ask whether to install it. Selling goes on meanwhile. */
    internal fun getUpdate() {
        val mine = phone.updates ?: return
        val next = update ?: return
        if (updating != null) return
        updating = 0f
        updateProblem = null
        val panel = sheet
        scope.launch {
            try {
                mine.fetch(next) { updating = it }
                updateHere = true
                // Nothing may jump up over another app, or over a sale that was begun since.
                if (phone.visible && sheet === panel) {
                    if (mine.install(next)) close(panel) else throw NoUpdate("This phone can't open the update.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                updateHere = false
                updateProblem = (e as? NoUpdate)?.message ?: "That did not work. Try again."
            } finally {
                updating = null
            }
        }
    }

    private fun lockScreens() {
        sheet = null
        toast = null
    }

    fun lock() {
        lockScreens()
        expected = user?.id ?: expected
        till.signOut()
        refresh()
    }

    /** [wrong] is called when that was not the PIN. */
    fun signIn(who: User, pin: String, wrong: () -> Unit) = act {
        if (!till.signIn(who, pin)) { say("Wrong PIN"); wrong(); return@act }
        phone.remember("user", who.id)
        refresh()
        if (setup.invitation != null) { answerInvitation(); return@act }
        if (door != Door.OPEN) return@act
        if (till.team == null && till.shop.sales.values.any { !it.isOpen } && onceADay("safety")) {
            // Before selling starts, as long as a lost phone would take the sales with it.
            startSharing("Keep your sales safe", "If this phone is lost or the app removed, your sales are gone.")
        }
    }

    fun switchUser() = show("Who is selling?") { close ->
        if (users.size == 1) Say("Only ${users.single().name} uses this phone. To add someone, sign in and open More.")
        else Column { for (u in users) Choice(u.name) { expected = u.id; clearToast(); close() } }
    }

    /** True the first time on a day. */
    private suspend fun onceADay(what: String): Boolean {
        val day = phone.dateTime(phone.now()).first
        return (phone.recall(what) != day).also { if (it) phone.remember(what, day) }
    }

    /** Asks at most once a day, and never while someone is in the middle of something. */
    suspend fun askForPlan() {
        if (!rules.plan.ask || door != Door.OPEN || setup.justDone || team == null || sharedAt == 0L || sheet != null || shop.openSale(customerId) != null) return
        if (onceADay("plan")) choosePlan()
    }

    // Barcodes

    /** From a scanner that types like a keyboard. On Items and Stock it opens the item, everywhere else it sells it. */
    fun scanned(code: String) {
        if (user == null || sheet != null) return
        val item = shop.scanned(code) ?: return say("No item has the barcode $code", if (rules.items) null else "Add item") { editItem(null, code) }
        when (tab) {
            Tab.Items -> editItem(item)
            Tab.Stock -> if (!rules.stock) countItem(item)
            else -> { tab = Tab.Sell; tap(item.code, 1) }
        }
    }

    // Reports

    /** Puts a locked copy of the report on the server, and returns the address that opens it. Null when this phone can't. */
    internal suspend fun linkTo(report: Summary): String? {
        val made = till.linkTo(report) ?: return null
        keepLinks(sentLinks + SentLink(made.id, made.stop, phone.now()))
        return SERVER + made.path
    }

    internal suspend fun wantLink(yes: Boolean) { withLink = yes; phone.remember("link", if (yes) "1" else "0") }

    internal suspend fun wantBillLink(yes: Boolean) { withBillLink = yes; phone.remember("bill link", if (yes) "1" else "0") }

    internal suspend fun stopLinks() {
        for (one in workingLinks) { till.server.stopReport(one.id, one.stop); keepLinks(sentLinks - one) }
    }

    internal val workingLinks get() = sentLinks.filter { phone.now() - it.at < REPORT_DAYS * 86_400_000L }

    private suspend fun keepLinks(links: List<SentLink>) {
        phone.remember("links", links.joinToString("\n") { "${it.id} ${it.stop} ${it.at}" })
        sentLinks = links
    }

    // Backup

    fun backup() = act {
        val now = phone.now()
        phone.share("mii-pos-${phone.dateTime(now).first}.json", "application/json", till.backup().encodeToByteArray()) {
            act { phone.remember("backup", "$now"); lastBackup = now }
        }
    }

    /** Reads the whole file first, and asks before it replaces anything. */
    fun restore(file: ByteArray) = act {
        val backup = till.readBackup(file.decodeToString())
        show("Replace everything?") { close ->
            fun text(s: Shop) = "${count(s.items.size, "item")} and ${count(s.sales.size, "sale")}"
            Say("${text(shop)} here become ${text(backup.shop)} from the backup.")
            Submit("Replace", this@App) { till.restore(backup); customerId = WALK_IN; close(); say("Backup restored") }
        }
    }

    // Selling

    fun serve(customer: String) { customerId = customer; clearToast() }

    fun showAsList(list: Boolean) {
        asList = list
        act { phone.remember("list", if (list) "1" else "") }
    }

    fun tap(code: String, delta: Int, rate: Money? = null) {
        val to = customerId
        clearToast() // the last sale's Undo must not lie over this sale's buttons
        act { save(till.shop.change(to, code, delta, till.stamp(), rate)) }
    }

    /** After the taps before it are saved, so that the panel has the whole sale. */
    private fun whole(customer: String, then: (Sale) -> Unit) = act { till.shop.openSale(customer)?.let(then) }

    fun pay(customer: String) = whole(customer) { askPayment(it) }

    fun share(customer: String) = whole(customer) { shareBill(it) }

    internal fun changeText(change: Money) = if (change > 0) ". Change ${formatMoney(change)}" else ""

    /** Shows the page again after the sale was closed, unless someone else is being served already. */
    internal fun closed(sale: Sale) { if (customerId == sale.customerId) customerId = WALK_IN }

    /** Takes a closed sale back to the till. */
    internal fun sellAgain(sale: Sale) = act {
        sheet = null // a receipt for it must not go out any more
        save(till.shop.reopen(sale.id))
        customerId = sale.customerId
        tab = Tab.Sell
    }

    /** Leaves the sale open. A walk-in needs a name first, or nobody could find the sale again. */
    fun later(customer: String) = whole(customer) { sale ->
        fun done(name: String) { customerId = WALK_IN; say("Kept open for $name") }
        if (sale.customerId != WALK_IN) done(shop.customers.getValue(sale.customerId).name)
        else pickName("Who is it for?") { id -> act { save(till.shop.assign(sale.id, id)); done(till.shop.customers.getValue(id).name) } }
    }

    fun newCustomer() = pickName("New customer") { customerId = it }

    /** Asks for a customer: type a new name, or tap a suggestion. */
    internal fun pickName(title: String, then: (String) -> Unit) = show(title) { close ->
        NameChoice(this@App, { close(); then(it) }) { name, number, email ->
            val known = till.shop.findCustomer(name)
            val stamp = till.stamp()
            if (known == null) save(till.shop.addCustomer(name, stamp, number, email))
            else if (number.isNotBlank() || email.isNotBlank()) save(till.shop.saveContact(known.id, number.ifBlank { known.phone }, email.ifBlank { known.email }))
            refresh()
            close()
            then(known?.id ?: stamp.id)
        }
    }

    // Setting up

    /** What the next new item most likely belongs to. */
    internal var lastCategory = ""

    fun joinShop(invited: String = "") = show("Join a shop") { close ->
        JoinShop(this@App, invited) { code, name ->
            till.joinSharing(code, name.ifBlank { "Phone" })
            close()
            say("Joined ${till.team!!.shop}")
        }
    }

    /** A link that opened the app, from the page that someone's camera found in a QR code. It joins nothing by itself. */
    fun openLink(link: String) {
        val code = link.removePrefix("mii://join/").takeIf { it != link } ?: return
        setup.invitation = runCatching { inviteIn(code.trimEnd('/'), SERVER) }.getOrNull() ?: return
        if (open) answerInvitation()
    }

    private fun answerInvitation() {
        val code = setup.invitation ?: return
        when (door) {
            Door.WELCOME -> setup.step = Step.CODE
            Door.LOCKED -> Unit // after the PIN
            else -> {
                setup.invitation = null
                val now = team
                if (now != null) say("This phone is already in ${now.shop}") else if (door == Door.OPEN) joinShop(code)
            }
        }
    }

    internal fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"

    private val pictures = mutableMapOf<String, ImageBitmap?>()

    /** The photo of an item, or null if there is none or it can't be read. */
    fun picture(image: String): ImageBitmap? = if (image.isEmpty()) null else pictures.getOrPut(image) {
        runCatching { Base64.decode(image.substringAfter("base64,")).decodeToImageBitmap() }.getOrNull()
    }
}
