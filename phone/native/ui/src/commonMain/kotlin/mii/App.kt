package mii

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

private const val AWAY = 5 * 60_000L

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
    /** Why sharing does not work at the moment. */
    var problem by mutableStateOf<String?>(null)
        private set

    var open by mutableStateOf(false)
        private set
    /** Why the app can't open at all. */
    var broken by mutableStateOf<String?>(null)
        private set
    var today by mutableStateOf(startOfDay(phone.now()))
        private set
    var tab by mutableStateOf(Tab.Sell)
        private set
    /** The day the report shows, as its first moment. Null is today, also after midnight passes. */
    var reportDay by mutableStateOf<Long?>(null)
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
                till.sharer.onStatus = ::refresh
                refresh()
                open = true
                if (till.team != null) till.sharer.soon(0)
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
        problem = till.sharer.problem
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

    internal suspend fun save(next: Shop) = till.save(next)

    override fun changed() = refresh()
    override fun cutOff(name: String) { refresh(); say("No longer sharing $name. Sales stay here.") }
    override fun usersForgotten() { lockScreens(); refresh() }
    override fun paidTwice(text: String) = say(text, "OK")

    // What is on top of the page

    fun say(text: String, action: String? = null, run: () -> Unit = {}) {
        val new = Toast(text, action, run)
        toast = new
        toastTimer?.cancel()
        toastTimer = scope.launch { delay(if (action != null) 8_000 else 3_500); if (toast === new) toast = null }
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
        if (open && till.team != null) till.sharer.soon(0)
    }

    fun wentAway() {
        phone.visible = false
        leftAt = phone.now()
    }

    private fun lockScreens() {
        sheet = null
        toast = null
    }

    fun lock() {
        lockScreens()
        till.signOut()
        refresh()
    }

    /** [wrong] is called when that was not the PIN. */
    fun signIn(who: User, pin: String, wrong: () -> Unit) = act {
        if (!till.signIn(who, pin)) { say("Wrong PIN"); wrong() }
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

    fun pay(customer: String) = whole(customer, ::askPayment)

    private fun askPayment(sale: Sale): Unit = askMethod(sale, { closeUnpaid(sale) }) { m, change -> finish(sale, m.id, change) }

    /** Asks how it was paid. There is no default, so a sale is never recorded under the wrong method by accident. */
    internal fun askMethod(sale: Sale, unpaid: (() -> Unit)?, title: String = "How was ${formatMoney(sale.total)} paid?", then: (PayMethod, Money) -> Unit): Unit = show(title) { close ->
        MethodChoice(this@App, sale, unpaid?.let { { close(); it() } }, { newMethod { askMethod(sale, unpaid, title, then) } }) { m, change -> close(); then(m, change) }
    }

    private fun newMethod(then: () -> Unit) = show("New payment method") { close ->
        NewMethod(this@App) { type, network, title, number ->
            save(till.shop.saveMethod(PayMethod(phone.newId(), type, network, title, number)))
            close()
            then()
        }
    }

    /** Someone has to owe it, so a walk-in needs a name first. */
    private fun closeUnpaid(sale: Sale) {
        if (sale.customerId != WALK_IN) { finish(sale, UNPAID); return }
        pickName("Who owes this?") { id -> act { save(till.shop.assign(sale.id, id)); till.shop.openSale(id)?.let { finish(it, UNPAID) } } }
    }

    private fun finish(shown: Sale, methodId: String, change: Money = 0) = act {
        val paid = till.pay(shown, methodId)
        // Another phone may have added to the sale, or closed it, while the payment was being chosen.
        if (paid == null) {
            say("Another phone changed this sale. Check it.")
            return@act
        }
        customerId = WALK_IN
        val shop = till.shop
        val what = if (methodId == UNPAID) "Unpaid: ${formatMoney(paid.total)}, ${shop.customers.getValue(paid.customerId).name}"
        else "Paid ${formatMoney(paid.total)}, ${shop.methods.getValue(methodId).label}" + changeText(change)
        say(what, "Undo") { sellAgain(paid) }
    }

    internal fun changeText(change: Money) = if (change > 0) ". Change ${formatMoney(change)}" else ""

    /** Takes a closed sale back to the till. */
    internal fun sellAgain(sale: Sale) = act { save(till.shop.reopen(sale.id)); customerId = sale.customerId; tab = Tab.Sell }

    /** Leaves the sale open. A walk-in needs a name first, or nobody could find the sale again. */
    fun later(customer: String) = whole(customer) { sale ->
        fun done(name: String) { customerId = WALK_IN; say("Kept open for $name") }
        if (sale.customerId != WALK_IN) done(shop.customers.getValue(sale.customerId).name)
        else pickName("Who is it for?") { id -> act { save(till.shop.assign(sale.id, id)); done(till.shop.customers.getValue(id).name) } }
    }

    fun newCustomer() = pickName("New customer") { customerId = it }

    /** Asks for a customer: type a new name, or tap a suggestion. */
    private fun pickName(title: String, then: (String) -> Unit) = show(title) { close ->
        NameChoice(this@App, { close(); then(it) }) { name ->
            val known = till.shop.findCustomer(name)
            val stamp = till.stamp()
            if (known == null) save(till.shop.addCustomer(name, stamp))
            refresh()
            close()
            then(known?.id ?: stamp.id)
        }
    }

    // Setting up

    /** What the next new item most likely belongs to. */
    internal var lastCategory = ""

    fun joinShop() = show("Join a shop") { close ->
        JoinShop(this@App) { code, name ->
            till.joinSharing(code, name.ifBlank { "Phone" })
            close()
            say("Joined ${till.team!!.shop}")
        }
    }

    private val pictures = mutableMapOf<String, ImageBitmap?>()

    /** The photo of an item, or null if there is none or it can't be read. */
    fun picture(image: String): ImageBitmap? = if (image.isEmpty()) null else pictures.getOrPut(image) {
        runCatching { Base64.decode(image.substringAfter("base64,")).decodeToImageBitmap() }.getOrNull()
    }
}
