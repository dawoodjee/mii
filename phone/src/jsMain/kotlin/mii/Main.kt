package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.*
import org.w3c.files.get
import kotlin.js.Date
import kotlin.js.Promise
import kotlin.math.abs
import kotlin.math.hypot

data class User(val id: String, val name: String, val salt: String, val pinHash: String)

enum class Tab(val label: String) { Sell("Sell"), Items("Items"), Stock("Stock"), Report("Report"), More("More") }

private val db = Db()
private val root get() = document.getElementById("app") as HTMLElement
private var shop = Shop()
private var users = listOf<User>()
private var user: User? = null
private var tab = Tab.Sell
private var customerId = WALK_IN
/** The category on the Sell page. Null is the Popular page. */
private var group: String? = null
private var asList = window.localStorage["list"] == "1"
private var lastCategory = ""
private var toastTimer = 0

private var updateReady = false
private var worker: dynamic = null

/** Looks for a new version. The browser only does this when the page is opened, and a phone can keep a page open for days. */
private suspend fun findUpdate() {
    if (worker != null) (worker.update() as Promise<Any?>).await()
}

/** Opens a new version at once on the PIN screen, where nothing is in progress. Otherwise it waits for a tap or for Lock. */
private fun newVersion() {
    updateReady = true
    if (user == null && users.isNotEmpty()) return reload()
    if (tab == Tab.More) { if (document.querySelector(".sheet") == null) render() else stale = true }
    toast("New version ready", "Update now") { reload() }
}

/** Waits for anything still being saved. */
private fun reload() = act { window.location.reload() }

/** Keeps the app and its panels in the part of the screen that the keyboard leaves free. iPhones do not do this themselves. */
private fun followKeyboard() {
    val view = window.asDynamic().visualViewport ?: return
    // An iPhone puts a bar with arrows on top of the keyboard and does not always tell. The panels leave room for it (mii.css).
    if (device() == "iPhone") document.documentElement!!.classList.add("iphone")
    fun fit() {
        if (view.scale as Double > 1.01) return // zoomed in by the user
        val typing = window.innerHeight - (view.height as Double) > 150
        // The Home Screen app on an iPhone can stay scrolled after the phone is turned and turned back. The page is
        // then drawn lower than where its taps count, so put it back at the top.
        if (!typing && window.scrollY != 0.0) window.scrollTo(0.0, 0.0)
        val style = (document.documentElement as HTMLElement).style
        style.setProperty("--view-top", "${view.offsetTop}px")
        style.setProperty("--view-height", "${view.height}px")
        val below = document.documentElement!!.clientHeight - (view.offsetTop as Double) - (view.height as Double)
        style.setProperty("--view-bottom", "${maxOf(0.0, below)}px")
        // On a small iPhone a floating Save would hide the next field, and the Next arrow then stops there.
        document.documentElement!!.classList.toggle("tight", typing && (view.height as Double) < 400)
        if (document.documentElement!!.classList.toggle("typing", typing) && document.activeElement is HTMLInputElement) {
            document.activeElement.asDynamic().scrollIntoView(js("({ block: 'start' })"))
        }
    }
    // Keeps the field being filled in near the top of its panel, just below the one before it (scroll-margin in mii.css),
    // so that the next one is not behind Save. The keyboard's Next arrow only goes to a field that is in
    // sight at the moment this one is entered, so this can't wait. Without it the arrow did nothing, and the next number
    // was typed behind the last one.
    document.addEventListener("focusin", { e ->
        val field = e.target
        if (field is HTMLInputElement && field.closest(".panel") != null) field.asDynamic().scrollIntoView(js("({ block: 'start' })"))
        window.setTimeout({ fit() }, 400) // the bar above the keyboard can come after the last message about its size
    }, true)
    view.addEventListener("resize") { fit() }
    view.addEventListener("scroll") { fit() }
    window.addEventListener("scroll", { fit() })
    window.addEventListener("orientationchange", { window.setTimeout({ fit() }, 600) }) // once it has finished turning
    fit()
}

fun main() = launch(::fatal) {
    followKeyboard()
    watchFingers()
    watchClock()
    watchScanner(::scannedOutside)
    val offline = window.navigator.asDynamic().serviceWorker
    if (offline != null) {
        (offline.register("/sw.js", js("({ scope: '/pos' })")) as Promise<Any?>).then { worker = it }
        document.addEventListener("visibilitychange", { if (document.asDynamic().visibilityState == "visible") launch({}) { findUpdate() } })
        window.setInterval({ launch({}) { findUpdate() } }, 60 * 60_000)
        if (offline.controller != null) offline.oncontrollerchange = { newVersion() }
    }
    val version = db.run(listOf(Sql("schema", "PRAGMA user_version")))[0][0][0] as Int
    migrate(version).let { if (it.isNotEmpty()) db.run(it) }
    load()
    if (WALK_IN !in shop.customers) {
        setRules(Rules(usualCurrency(js("Intl.DateTimeFormat().resolvedOptions().timeZone") as String)))
        save(shop.copy(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"))))
    }
    window.navigator.asDynamic().storage?.persist?.call(window.navigator.asDynamic().storage)
    if (updateReady && users.isNotEmpty()) return@launch window.location.reload() // it arrived while opening
    render()
    if (team != null) sharer.soon(0)
}

private suspend fun load() {
    val rows = db.run((SHOP_TABLES + "user").map { Sql(it, "SELECT * FROM $it") })
    shop = shopFrom(rows)
    users = rows.last().map { User(it[0] as String, it[1] as String, it[2] as String, it[3] as String) }
    val (settings, pending, revs) = db.run(listOf("setting", "sync_pending", "sync_rev").map { Sql(it, "SELECT * FROM $it") })
    val setting = settings.associate { it[0] as String to it[1] as String }
    team = setting["token"]?.let { Team(setting["shop"] ?: "", setting["phone"] ?: "", it) }
    forgot = setting["forgot"]
    rules = Rules(setting["currency"] ?: HOME_CURRENCY, setting["erpnext"].orEmpty().contains("items"), setting["erpnext"].orEmpty().contains("stock"))
    currency = rules.currency
    sync = syncFrom(pending, revs, setting["cursor"]) { docFrom(JSON.parse(it)) }
}

private fun stamp() = Stamp(newId(), Date.now().toLong(), user?.name ?: "")

private suspend fun save(next: Shop) {
    store(next, if (team == null) sync else sync.noting(shop, next))
    if (team != null) sharer.soon()
}

/** Stores the shop and what is left to share in one go, so that the two always match. */
private suspend fun store(next: Shop, state: SyncState, more: List<Sql> = emptyList()) {
    val sql = changes(shop, next) + syncChanges(sync, state) { toJson(it) } + more
    if (sql.isNotEmpty()) db.run(sql)
    shop = next
    sync = state
}

private var team: Team? = null
private var rules = Rules()

/** How often each part of the app was used since the last exchange. Only counted once the shop has agreed to it. */
private val counts = mutableMapOf<String, Int>()
/** What is on its way to the server. */
private var counting = emptyMap<String, Int>()

private fun note(what: String) {
    if (team != null && rules.plan.counts) counts[what] = (counts[what] ?: 0) + 1
}

private fun device() = listOf("iPhone", "iPad", "Android").firstOrNull { it in window.navigator.userAgent }

private fun use(): Map<String, Any?>? {
    if (!rules.plan.counts) { counts.clear(); counting = emptyMap(); return null }
    counting = counts.filterValues { it > 0 }
    if (counting.isEmpty()) return null
    return mapOf("device" to (device() ?: "Other"), "version" to APP_VERSION, "counts" to counting)
}

private suspend fun setRules(new: Rules) {
    if (new == rules) return
    val rows = listOf("currency" to new.currency, "erpnext" to listOfNotNull("items".takeIf { new.items }, "stock".takeIf { new.stock }).joinToString(","))
    db.run(rows.map { (name, value) -> Sql("setting", "INSERT OR REPLACE INTO setting VALUES (?,?)", listOf(name, value)) })
    rules = new
    currency = new.currency
}

private var sync = SyncState()
/** The last request from the server to remove this phone's users that was carried out. */
private var forgot: String? = null
private val sharer = Sharer { share() }

/** Sends and receives once. True when there is more to do straight away. */
private suspend fun share(): Boolean {
    val team = team ?: return false
    var out = emptyList<Outgoing>()
    // Each half waits its turn between the taps. The request itself does not, so a slow connection never holds up selling.
    acted {
        val (ready, changes) = prepare(shop, sync, 25, ::newId)
        store(shop, ready)
        out = changes
    }
    val answer = try {
        exchange(team, sync.cursor, out, use())
    } catch (e: Refused) {
        if (e.reason == "removed") acted { leaveTeam(); render(); toast("No longer sharing ${team.shop}. Sales stay here.") }
        throw e
    }
    acted {
        if (mii.team != team) return@acted
        for ((what, n) in counting) counts[what] = (counts[what] ?: 0) - n
        counting = emptyMap()
        val old = shop
        val (next, state) = settle(shop, sync, answer.accepted, answer.records, answer.cursor, ::newId)
        store(next, state)
        val before = rules
        answer.rules?.let { setRules(it) }
        if (rules != before || changedRecords(old, next).isNotEmpty()) refresh()
        old.paidDifferentlyIn(next).firstOrNull()?.let { s ->
            val name = next.customers[s.customerId]?.name
            toast("Another phone recorded ${formatMoney(s.total)} for $name as ${next.methodLabel(s)}. Paid twice?", "OK")
        }
        if (answer.forgetUsers != null && answer.forgetUsers != forgot) forgetUsers(answer.forgetUsers)
    }
    return answer.more || (out.isNotEmpty() && waiting(shop, sync).isNotEmpty())
}

/** Someone removed the users in Mii Settings on the server. Items and sales stay, and the next person adds themselves. */
private suspend fun forgetUsers(request: String) {
    db.run(listOf(Sql("user", "DELETE FROM user"), Sql("setting", "INSERT OR REPLACE INTO setting VALUES (?,?)", listOf("forgot", request))))
    forgot = request
    users = emptyList()
    user = null
    clearToast()
    render()
}

/** The shop's currency stays: its amounts do not change by sharing them. */
private val clearSharing = listOf("sync_pending", "sync_rev").map { Sql(it, "DELETE FROM $it") } + Sql("setting", "DELETE FROM setting WHERE name <> 'currency'")

private suspend fun enterTeam(new: Team) {
    val rows = listOf("shop" to new.shop, "phone" to new.phone, "token" to new.token)
        .map { (name, value) -> Sql("setting", "INSERT OR REPLACE INTO setting VALUES (?,?)", listOf(name, value)) }
    db.run(clearSharing)
    forgot = null
    sync = SyncState()
    store(shop, SyncState().noting(Shop(), shop), rows)
    team = new
    sharer.soon(0)
}

private suspend fun leaveTeam() {
    sharer.stop()
    db.run(clearSharing)
    rules = Rules(rules.currency)
    forgot = null
    sync = SyncState()
    team = null
}

private var queue: Promise<Any?> = Promise.resolve(null)

/** Like [act], for work that goes on afterwards: waits until [block] had its turn, and passes on its failure. */
private suspend fun acted(block: suspend () -> Unit) {
    val turn = queue.then { Promise<Any?> { done, fail -> launch(fail) { block(); done(null) } } }.then { it }
    queue = turn.catch { null }
    turn.await()
}

/** Runs actions one after another, so quick taps never overwrite each other, and shows the result only once saved. */
private fun act(block: suspend () -> Unit) {
    queue = queue.then {
        Promise<Any?> { done, _ ->
            launch({ e -> note("error"); toast(e.message ?: "That did not work"); done(null) }) { block(); done(null) }
        }
    }.then { it }
}

private fun fatal(e: Throwable) {
    root.textContent = ""
    root.el("main", "center") {
        el("h1", text = "Mii POS can't open")
        el("p", text = if ("Access Handle" in (e.message ?: "") || "createSyncAccessHandle" in (e.message ?: "")) {
            "It is open in another tab. Close that one first."
        } else {
            e.message ?: "Unknown problem"
        })
        button("Try again", "pill strong") { window.location.reload() }
    }
}

private fun clearToast() = document.querySelector(".toast")?.remove()

private fun toast(text: String, action: String? = null, run: () -> Unit = {}) {
    document.querySelector(".toast")?.remove()
    window.clearTimeout(toastTimer)
    val e = document.body!!.el("div", "toast") {
        setAttribute("role", "status")
        el("span", text = text)
        if (action != null) button(action, "link") { document.querySelector(".toast")?.remove(); run() }
    }
    toastTimer = window.setTimeout({ e.remove() }, if (action != null) 8000 else 3500)
}

private var stale = false
/** What waits to be shown was done on this phone, so it need not wait for a scroll to end. */
private var own = false
private val fingers = mutableSetOf<Int>()
private var pressing = false
private var lifted = 0
private var scrolledAt = 0.0

/** Shows what changed, here or on another phone, but never under a finger, during a scroll or behind a panel that is being filled in. */
private fun refresh() {
    stale = true
    if (user == null || pressing || document.querySelector(".sheet") != null) return
    val wait = if (own) 0.0 else 500 - (Date.now() - scrolledAt)
    if (wait > 0) window.setTimeout({ if (stale) refresh() }, wait.toInt()) else render()
}

private fun watchFingers() {
    // A phone drops a tap whose button is replaced under the finger, so the page waits until the click after it is in.
    fun lift() {
        window.clearTimeout(lifted)
        if (fingers.isEmpty()) lifted = window.setTimeout({ pressing = false; if (stale) refresh() }, 60)
    }
    document.addEventListener("pointerdown", { e ->
        window.clearTimeout(lifted)
        if (e.asDynamic().isPrimary) fingers.clear()
        fingers += e.asDynamic().pointerId as Int
        pressing = true
    }, true)
    for (end in listOf("pointerup", "pointercancel")) document.addEventListener(end, { e ->
        fingers -= e.asDynamic().pointerId as Int
        lift()
    }, true)
    // Listened to on the whole page, because the last finger of a gesture may leave the glass anywhere.
    document.addEventListener("touchstart", { e ->
        quietUntil = if (e.asDynamic().touches.length as Int > 1) Double.MAX_VALUE else if (quietUntil == Double.MAX_VALUE) 0.0 else quietUntil
    }, true)
    for (end in listOf("touchend", "touchcancel")) document.addEventListener(end, { e ->
        if (quietUntil == Double.MAX_VALUE && e.asDynamic().touches.length == 0) quietUntil = Date.now() + 500
    }, true)
    document.addEventListener("scroll", { scrolledAt = Date.now() }, true)
}

private const val AWAY = 5 * 60_000

/** Locks after the app was out of sight for five minutes, and moves on from "Today" at midnight. */
private fun watchClock() {
    var hiddenAt = 0.0
    var day = startOfToday()
    fun check() {
        if (startOfToday() != day) { day = startOfToday(); refresh() }
    }
    document.addEventListener("visibilitychange", {
        if (document.asDynamic().visibilityState != "visible") hiddenAt = Date.now()
        else {
            if (user != null && hiddenAt > 0 && Date.now() - hiddenAt > AWAY) lockNow()
            check()
        }
    })
    window.setInterval({ check() }, 30_000)
}

private fun lockNow() {
    clearToast()
    user = null
    if (updateReady) reload() else render()
}

private fun render() {
    stale = false
    own = false
    if (customerId !in shop.customers) customerId = WALK_IN
    val scroll = mutableMapOf<String, Pair<Double, Double>>()
    val old = document.querySelectorAll("[data-scroll]")
    for (i in 0 until old.length) (old.item(i) as HTMLElement).let { scroll[it.dataset["scroll"]!!] = it.scrollLeft to it.scrollTop }
    document.querySelector(".sheet")?.remove()
    root.textContent = ""
    if (user == null) return if (users.isEmpty()) firstUser() else lock()
    when (tab) {
        Tab.Sell -> sell()
        Tab.Items -> items()
        Tab.Stock -> stock()
        Tab.Report -> report()
        Tab.More -> more()
    }
    root.el("nav", "tabs") {
        for (t in Tab.entries) button(t.label, if (t == tab) "on" else "") { tab = t; reportDay = null; note(t.name); render() }.also {
            if (t == tab) it.setAttribute("aria-current", "page")
        }
    }
    for ((key, at) in scroll) (document.querySelector("[data-scroll='$key']") as? HTMLElement)?.let {
        it.scrollLeft = at.first
        it.scrollTop = at.second
    }
    if (rules.plan.ask) window.setTimeout({ askForPlan() }, 300) // whatever opens right after this comes first
}

private fun header(title: String, build: HTMLElement.() -> Unit = {}) = root.el("header") { el("h1", text = title); build() }

private fun page(name: String, build: HTMLElement.() -> Unit) = root.el("main", "page") { dataset["scroll"] = name; build() }

/** A panel over the page. [build] gets a function that closes it. */
private fun sheet(title: String, build: HTMLElement.(close: () -> Unit) -> Unit) {
    document.querySelector(".sheet")?.remove()
    document.body!!.el("div", "sheet") {
        val shade = this
        fun close() {
            shade.remove()
            if (stale) refresh()
        }
        onclick = { if (it.target == shade) close() }
        el("form", "panel") {
            setAttribute("role", "dialog")
            setAttribute("aria-label", title)
            onsubmit = { it.preventDefault() }
            el("div", "row") {
                el("h2", text = title)
                button("Close", "link") { close() }
            }
            build(::close)
        }
    }
}

private fun Element.submit(text: String, action: suspend () -> Unit) =
    el("button", "pill strong wide", text) { setAttribute("type", "submit"); onclick = { act(action) } }

private suspend fun addUser(name: String, pin: String): User {
    val clean = name.trim()
    require(clean.isNotEmpty()) { "Enter a name" }
    require(users.none { it.name.equals(clean, ignoreCase = true) }) { "$clean is already a user" }
    require(Regex("\\d{4}").matches(pin)) { "The PIN must be 4 digits" }
    val id = newId()
    val new = User(id, clean, id, hashPin(pin, id))
    db.run(listOf(Sql("user", "INSERT INTO user VALUES (?,?,?,?)", listOf(new.id, new.name, new.salt, new.pinHash))))
    users = users + new
    return new
}

private suspend fun setPin(old: User, pin: String) {
    require(Regex("\\d{4}").matches(pin)) { "The PIN must be 4 digits" }
    val salt = newId()
    val new = old.copy(salt = salt, pinHash = hashPin(pin, salt))
    db.run(listOf(Sql("user", "UPDATE user SET salt = ?, pin_hash = ? WHERE id = ?", listOf(new.salt, new.pinHash, new.id))))
    users = users.map { if (it.id == new.id) new else it }
}

private fun editUser(who: User): Unit = sheet(who.name) { close ->
    val pin = newPin("New 4-digit PIN")
    submit("Save") { setPin(who, pin.value); close(); render(); toast("New PIN saved for ${who.name}") }
    if (who.id != user?.id) button("Remove ${who.name}", "link wide") {
        sheet("Remove ${who.name}?") { done ->
            el("p", text = "Their sales stay.")
            submit("Remove") {
                db.run(listOf(Sql("user", "DELETE FROM user WHERE id = ?", listOf(who.id))))
                users = users - who
                done()
                render()
            }
        }
    }
}

/** True in a browser on an iPhone or iPad, and false in the app on its Home Screen. The two do not share their data. */
private val inIphoneBrowser: Boolean get() = window.navigator.asDynamic().standalone == false

private fun firstUser() {
    root.el("main", "center") {
        el("h1", text = "Mii POS")
        if (inIphoneBrowser) el("p", "tip", "First tap Share, then Add to Home Screen. Open Mii from the icon: what you add here does not move there.")
        el("p", text = if (shop.items.isEmpty()) "Add yourself to start selling." else "Your items and sales are here. Add yourself.")
        el("form", "stack") {
            onsubmit = { it.preventDefault() }
            val name = field("Name")
            val pin = newPin("4-digit PIN")
            submit("Start") { user = addUser(name.value, pin.value); render() }
        }
        restoreButton("link")
    }
}

private var lockName: String? = null

private fun lock() {
    val who = users.firstOrNull { it.id == lockName } ?: users.singleOrNull()
    var pin = ""
    root.el("main", "center") {
        el("h1", text = "Mii POS")
        el("div", "pills wrap") {
            for (u in users) button(u.name, if (u == who) "pill on" else "pill") { lockName = u.id; render() }
        }
        if (who == null) return@el
        keypad("PIN") { entered, pad ->
            if (entered.length == 4) act {
                val right = hashPin(entered, who.salt) == who.pinHash
                if (right) user = who else { toast("Wrong PIN"); pad.clear() }
                render()
                if (right) offerSafety()
            }
        }
    }
}

/** What has been typed on a [keypad]. */
private class Pad(private val dots: HTMLElement) {
    var value = ""
        set(new) {
            field = new
            for (i in 0 until 4) (dots.children.item(i) as HTMLElement).className = if (i < new.length) "on" else ""
        }

    fun clear() { value = "" }
}

/** Round keys for a PIN. An input field would make phones offer to save the PIN as a password, and a till is shared. */
private fun Element.keypad(label: String, changed: (String, Pad) -> Unit = { _, _ -> }): Pad {
    lateinit var pad: Pad
    el("div", "pad") {
        setAttribute("role", "group")
        setAttribute("aria-label", label)
        pad = Pad(el("div", "dots") { repeat(4) { el("i") } })
        el("div", "keys") {
            for (key in listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "", "0", "⌫")) {
                if (key.isEmpty()) el("span") else button(key, "key", if (key == "⌫") "Delete" else null) {
                    if (key == "⌫") pad.value = pad.value.dropLast(1) else if (pad.value.length < 4) pad.value += key else return@button
                    changed(pad.value, pad)
                }
            }
        }
    }
    return pad
}

/** The keypad on a form, with its label. Read the PIN from the result. It needs the room that the phone's keyboard takes. */
private fun Element.newPin(label: String): Pad {
    fun closeKeyboard() = (document.activeElement as? HTMLInputElement)?.blur()
    el("p", "note", label)
    val pad = keypad(label) { _, _ -> closeKeyboard() }
    (this as HTMLElement).onkeydown = {
        if (it.key == "Enter" && it.target is HTMLInputElement && pad.value.length < 4) {
            it.preventDefault()
            closeKeyboard()
        }
    }
    return pad
}

private fun sell() {
    val sale = shop.openSale(customerId)
    root.el("div", "sell") {
        el("div", "pills") {
            dataset["scroll"] = "customers"
            setAttribute("aria-label", "Customers")
            button("+", "pill", "New customer") { pickName("New customer") { customerId = it; render() } }
            for (c in shop.customerPills()) button(c.name, if (c.id == customerId) "pill on" else "pill") {
                customerId = c.id
                clearToast()
                render()
            }.also { b ->
                b.setAttribute("aria-pressed", "${c.id == customerId}")
                shop.openSale(c.id)?.let { b.el("small", text = formatMoney(it.total)) }
            }
        }
        val groups = shop.groups
        if (group !in groups) group = null
        // The first tab shows what sells best in every category. With one category it would only repeat it.
        val shown = group ?: groups.singleOrNull()
        val tabs = (if (groups.size > 1) listOf(null) else emptyList()) + groups
        fun open(g: String?) { group = g; render() }
        el("div", "groups") {
            el("div") {
                dataset["scroll"] = "groups"
                for (g in tabs) button(g ?: "Popular", if (g == shown) "on" else "") { open(g) }
                    .also { if (g == shown) it.setAttribute("aria-current", "true") }
            }
            if (shop.activeItems.any { it.barcode.isNotEmpty() }) button("Scan", "link", "Scan barcodes") { scanSale() }
            if (shown != null) button(if (asList) "Grid" else "List", "link", if (asList) "Show as a grid" else "Show as a list") {
                asList = !asList
                window.localStorage["list"] = if (asList) "1" else ""
                render()
            }
        }
        val balances = shop.stock().associate { it.item.code to it.balance }
        val counted = shop.counted
        fun Element.tile(item: Item) {
            val qty = sale?.lines?.filter { it.code == item.code }?.sumOf { it.qty } ?: 0
            button("", if (qty > 0) "tile on" else "tile") { if (Date.now() > quietUntil) tap(item.code, 1) }.apply {
                if (item.image.isNotEmpty()) el("img") { setAttribute("src", item.image); setAttribute("alt", "") }
                el("b", text = item.name)
                el("span", text = formatMoney(item.price))
                if (!rules.stock || item.code in counted) el("small", text = left(balances.getValue(item.code)))
                if (qty > 0) el("em", text = "$qty")
            }
        }
        el("div", if (shown == null) "grid few" else if (asList) "grid rows" else "grid") {
            dataset["scroll"] = "grid-$shown"
            if (groups.isEmpty()) el("div", "empty") {
                el("p", text = "Add your menu to start selling.")
                button("Add item", "pill strong") { tab = Tab.Items; render(); editItem(null) }
                if (team == null) {
                    el("p")
                    el("p", text = "Already have a shop?")
                    button("Join with a code") { joinSharing() }
                }
            }
            if (shown != null) shop.activeItems.filter { it.group == shown }.forEach { tile(it) }
            else for ((g, best) in shop.popular(startOfToday())) {
                el("div", "row") {
                    dataset["group"] = g
                    el("h2", text = g)
                    val all = shop.activeItems.count { it.group == g }
                    if (all > best.size) button("See all $all", "link", "See all $g") { open(g) }
                }
                best.forEach { tile(it) }
            }
            gestures(
                swipe = { step -> tabs.getOrNull(tabs.indexOf(shown) + step).let { next -> if (tabs.indexOf(shown) + step in tabs.indices) open(next) } },
                spread = { y -> if (shown == null) groupAt(y)?.let(::open) },
                pinch = { if (shown != null && tabs.size > 1) open(null) },
            )
        }
        if (sale != null) el("section", "cart") {
            setAttribute("aria-label", "Cart")
            el("ul") {
                dataset["scroll"] = "cart"
                for (line in sale.lines) el("li") {
                    el("span", "name", line.name)
                    el("span", "step") {
                        button("−", "", "One less ${line.name}") { tap(line.code, -1, line.rate) }
                        el("b", text = "${line.qty}")
                        button("+", "", "One more ${line.name}") { tap(line.code, 1, line.rate) }
                    }
                    el("span", "amount", formatMoney(line.amount))
                }
            }
            for ((tax, sum) in sale.taxes) if (!tax.included) el("div", "row note") {
                el("span", text = tax.label)
                el("span", "amount", formatMoney(sum))
            }
            el("div", "row total") {
                el("span", text = "Total")
                el("strong", text = formatMoney(sale.total)) { id = "total" }
            }
            el("div", "row") {
                // After the taps before it are saved, so that the panel has the whole sale and nothing closes it again.
                fun whole(then: (Sale) -> Unit) = act { shop.openSale(sale.customerId)?.let(then) }
                button("Later", "pill wide") { whole(::later) }
                button("Pay", "pill strong wide") { whole(::pay) }
            }
        }
    }
}

/** The category of the Popular page that is at the height [y] of the screen. */
private fun groupAt(y: Double): String? {
    val heads = document.querySelectorAll("[data-group]")
    return (0 until heads.length).map { heads.item(it) as HTMLElement }
        .run { lastOrNull { it.getBoundingClientRect().top <= y } ?: firstOrNull() }?.dataset?.get("group")
}

/** Until when a tap on an item is taken for the end of a gesture. */
private var quietUntil = 0.0

/** Swipe sideways for the next or previous category, spread two fingers to open one, pinch them to go back. */
private fun HTMLElement.gestures(swipe: (Int) -> Unit, spread: (Double) -> Unit, pinch: () -> Unit) {
    var from: dynamic = null
    var gap = 0.0
    var then: (() -> Unit)? = null
    fun apart(t: dynamic) = hypot((t[0].clientX - t[1].clientX) as Double, (t[0].clientY - t[1].clientY) as Double)
    on("touchstart") { e ->
        val t = e.asDynamic().touches
        from = if (t.length == 1) t[0] else null
        gap = if (t.length == 2) apart(t) else 0.0
        then = null
    }
    on("touchmove") { e ->
        val t = e.asDynamic().touches
        if (t.length == 2 && gap > 0) {
            val ratio = apart(t) / gap
            val y = ((t[0].clientY + t[1].clientY) as Double) / 2
            if (ratio > 1.3) { gap = 0.0; then = { spread(y) } } else if (ratio < 0.75) { gap = 0.0; then = pinch }
        }
    }
    on("touchcancel") { then = null; from = null }
    on("touchend") { e ->
        // The page changes only once the fingers are off it. Safari would otherwise count a tap on whatever is new under them.
        if (e.asDynamic().touches.length == 0) then?.let { then = null; return@on it() }
        val start = from ?: return@on
        from = null
        val end = e.asDynamic().changedTouches[0]
        val dx = (end.clientX - start.clientX) as Double
        val dy = (end.clientY - start.clientY) as Double
        // The very edge of an iPhone's screen belongs to Safari, which goes back a page from there.
        if (abs(dx) > 60 && abs(dx) > 2 * abs(dy) && start.clientX as Double in 24.0..window.innerWidth - 24.0) { quietUntil = Date.now() + 300; swipe(if (dx < 0) 1 else -1) }
    }
}

private fun HTMLElement.on(event: String, action: (org.w3c.dom.events.Event) -> Unit) =
    asDynamic().addEventListener(event, action, js("({ passive: true })")).unsafeCast<Unit>()

private fun tap(code: String, delta: Int, rate: Money? = null) {
    val to = customerId
    clearToast() // the last sale's Undo must not lie over this sale's buttons
    act { save(shop.change(to, code, delta, stamp(), rate)); own = true; refresh() }
}

/** Scans one item after another into the sale, and says what was added. */
private fun scanSale() = sheet("Scan") { close ->
    val said = el("p", "change") { setAttribute("role", "status") }
    val sum = el("p", "note")
    fun show() { sum.textContent = shop.openSale(customerId)?.let { "Total ${formatMoney(it.total)}" } ?: "Hold a barcode in front of the camera." }
    show()
    camera { code ->
        act {
            val item = shop.scanned(code)
            if (item == null) said.textContent = "No item has the barcode $code"
            else {
                save(shop.change(customerId, item.code, 1, stamp()))
                own = true
                stale = true
                val n = shop.openSale(customerId)!!.lines.filter { it.code == item.code }.sumOf { it.qty }
                said.textContent = if (n > 1) "$n × ${item.name}" else item.name
            }
            show()
        }
        true
    }
    submit("Done") { close() }
}

/** From a scanner that types like a keyboard. On Items and Stock it opens the item, everywhere else it sells it. */
private fun scannedOutside(code: String) {
    if (user == null || document.querySelector(".sheet") != null) return
    val item = shop.scanned(code)
    if (item == null) return toast("No item has the barcode $code", if (rules.items) null else "Add item") { tab = Tab.Items; render(); editItem(null, code) }
    when (tab) {
        Tab.Sell -> tap(item.code, 1)
        Tab.Items -> editItem(item)
        Tab.Stock -> if (!rules.stock) countItem(item)
        else -> { tab = Tab.Sell; render(); tap(item.code, 1) }
    }
}

private fun Element.methodRow(m: PayMethod, action: () -> Unit) = button("", "item", action = action).apply {
    el("span", "name") {
        el("b", text = if (m.type == PayType.CASH) m.type.label else m.network)
        if (m.type != PayType.CASH) el("small", text = listOf(m.title, m.number).filter { it.isNotEmpty() }.joinToString(" · "))
    }
}

/** Asks how it was paid. There is no default, so a sale is never recorded under the wrong method by accident. */
private fun askMethod(
    sale: Sale,
    unpaid: (() -> Unit)?,
    title: String = "How was ${formatMoney(sale.total)} paid?",
    then: (PayMethod, change: Money) -> Unit,
): Unit = sheet(title) { close ->
    val cash = shop.activeMethods.any { it.type == PayType.CASH }
    val received = if (cash) field("Cash received (optional)", mode = "decimal", hint = "To work out the change") else null
    if (received != null) {
        val change = el("p", "change") { setAttribute("role", "status"); hidden = true }
        received.oninput = {
            val back = parseMoney(received.value)?.minus(sale.total)
            change.hidden = back == null
            if (back != null) change.textContent = if (back < 0) "${formatMoney(-back)} short" else "Change ${formatMoney(back)}"
            null
        }
    }
    /** The change to give back, or null when the cash is not enough. */
    fun changeFor(m: PayMethod): Money? {
        if (m.type != PayType.CASH || received == null || received.value.isBlank()) return 0
        val given = parseMoney(received.value)
        if (given == null) toast("Enter the cash received") else if (given < sale.total) toast("${formatMoney(sale.total - given)} short")
        return given?.minus(sale.total)?.takeIf { it >= 0 }
    }
    el("div", "list") {
        for (m in shop.activeMethods) methodRow(m) { changeFor(m)?.let { close(); then(m, it) } }
        if (unpaid != null) button("", "item") { close(); unpaid() }.el("span", "name") {
            el("b", text = "Unpaid")
            el("small", text = "Still owed")
        }
    }
    button("Add payment method", "link wide") { editMethod(null) { askMethod(sale, unpaid, title, then) } }
}

private fun pay(sale: Sale) = askMethod(sale, { closeUnpaid(sale) }) { m, change -> finish(sale, m.id, change) }

/** Someone has to owe it, so a walk-in needs a name first. */
private fun closeUnpaid(sale: Sale) {
    if (sale.customerId != WALK_IN) return finish(sale, UNPAID)
    pickName("Who owes this?") { id -> act { save(shop.assign(sale.id, id)); shop.openSale(id)?.let { finish(it, UNPAID) } } }
}

private fun changeText(change: Money) = if (change > 0) ". Change ${formatMoney(change)}" else ""

private fun settle(sale: Sale) = askMethod(sale, null) { m, change ->
    act {
        save(shop.settle(sale.id, m.id, Date.now().toLong(), user?.name ?: ""))
        render()
        toast("Paid ${formatMoney(sale.total)}, ${m.label}" + changeText(change), "Undo") { act { save(shop.unsettle(sale.id)); render() } }
    }
}

private fun editMethod(method: PayMethod?, then: () -> Unit): Unit = sheet(if (method == null) "New payment method" else "Payment method") { close ->
    var type = method?.type ?: PayType.CASH
    val types = el("div", "pills wrap")
    val details = el("div", "stack")
    val network = details.field("Network", method?.network ?: "")
    val networks = details.el("div", "pills wrap") {
        for (n in listOf("Airtel", "MTN", "Zamtel")) button(n) { network.value = n }
    }
    val title = details.field("Account title", method?.title ?: "")
    val number = details.field("Account ID", method?.number ?: "", "tel")
    fun show() {
        types.textContent = ""
        for (t in PayType.entries) types.button(t.label, if (t == type) "pill on" else "pill") { type = t; show() }
            .setAttribute("aria-pressed", "${t == type}")
        details.hidden = type == PayType.CASH
        networks.hidden = type != PayType.MOBILE
        network.parentElement!!.firstElementChild!!.textContent = if (type == PayType.MOBILE) "Network" else "Bank"
        number.parentElement!!.firstElementChild!!.textContent = if (type == PayType.MOBILE) "Phone number" else "Account number"
    }
    show()
    suspend fun store(hide: Boolean) {
        save(shop.saveMethod(PayMethod(method?.id ?: newId(), type, network.value, title.value, number.value, hide)))
        close()
        render()
        then()
    }
    submit("Save") { store(method?.disabled ?: false) }
    if (method != null) button(if (method.disabled) "Use again" else "Stop using", "link wide") { act { store(!method.disabled) } }
}

private fun editTax(tax: Tax?): Unit = sheet(tax?.label ?: "New tax") { close ->
    if (tax != null && rules.items && tax.id.startsWith("E-")) {
        el("p", text = "This comes from ERPNext. Change it there.")
        submit("OK") { close() }
        return@sheet
    }
    if (team != null) el("p", "note", "Open Mii on all your phones first, so that they all have this version.")
    val name = field("Name", tax?.name ?: "VAT")
    val rate = field("Rate (%)", tax?.let { formatRate(it.rate).dropLast(1) } ?: "", "decimal", "16")
    var included = tax?.included ?: shop.activeTaxes.firstOrNull()?.included ?: true
    val choices = el("div", "pills wrap") { setAttribute("role", "group"); setAttribute("aria-label", "Your prices") }
    val what = el("p", "note")
    fun show() {
        choices.textContent = ""
        for ((label, value) in listOf("In your prices" to true, "Added on top" to false)) choices.button(label, if (value == included) "pill on" else "pill") { included = value; show() }
            .setAttribute("aria-pressed", "${value == included}")
        val on = LineTax("", parseRate(rate.value) ?: 1600, included).on(10000)
        what.textContent = if (included) "An item of ${formatMoney(10000)} still costs that, with ${formatMoney(on)} tax in it."
        else "An item of ${formatMoney(10000)} then costs ${formatMoney(10000 + on)}."
    }
    rate.oninput = { show() }
    show()
    suspend fun store(usual: Boolean, hide: Boolean) {
        val percent = requireNotNull(parseRate(rate.value)) { "Enter the rate, like 16" }
        save(shop.saveTax(Tax(tax?.id ?: newId(), name.value, percent, included, usual, hide)))
        close()
        render()
    }
    submit("Save") { store(tax?.usual ?: false, tax?.disabled ?: false) }
    if (tax != null && !tax.disabled && !tax.usual) button("Make it the usual tax", "pill wide") { act { store(true, false) } }
    if (tax != null) button(if (tax.disabled) "Use again" else "Stop using", "link wide") { act { store(tax.usual, !tax.disabled) } }
    if (tax == null) rate.focus()
}

private fun finish(shown: Sale, methodId: String, change: Money = 0) = act {
    val current = shop.sales[shown.id]
    // Another phone may have added to the sale, or closed it, while the payment was being chosen.
    if (current == null || !current.isOpen || current.lines != shown.lines) {
        render()
        return@act toast("Another phone changed this sale. Check it.")
    }
    save(shop.pay(current.id, methodId, Date.now().toLong(), user?.name ?: ""))
    customerId = WALK_IN
    render()
    val what = if (methodId == UNPAID) "Unpaid: ${formatMoney(current.total)}, ${shop.customers.getValue(current.customerId).name}"
    else "Paid ${formatMoney(current.total)}, ${shop.methods.getValue(methodId).label}" + changeText(change)
    toast(what, "Undo") {
        act { save(shop.reopen(current.id)); customerId = current.customerId; tab = Tab.Sell; render() }
    }
}

/** Leaves the sale open. A walk-in needs a name first, or nobody could find the sale again. */
private fun later(sale: Sale) {
    fun done(name: String) { customerId = WALK_IN; render(); toast("Kept open for $name") }
    if (sale.customerId != WALK_IN) return done(shop.customers.getValue(sale.customerId).name)
    pickName("Who is it for?") { id -> act { save(shop.assign(sale.id, id)); done(shop.customers.getValue(id).name) } }
}

/** Asks for a customer: type a new name, or tap a suggestion. */
private fun pickName(title: String, then: (String) -> Unit) = sheet(title) { close ->
    val name = field("Name")
    val found = el("div", "pills wrap")
    fun suggest() {
        found.textContent = ""
        shop.customerPills().filter { it.id != WALK_IN && it.name.contains(name.value.trim(), ignoreCase = true) }.take(8)
            .forEach { c -> found.button(c.name) { close(); then(c.id) } }
    }
    name.oninput = { suggest() }
    suggest()
    submit("Continue") {
        val known = shop.findCustomer(name.value)
        val s = stamp()
        if (known == null) save(shop.addCustomer(name.value, s))
        close()
        then(known?.id ?: s.id)
    }
    name.focus()
}

private fun Element.itemRows(rows: List<Item>, right: (Item) -> String, open: (Item) -> Unit) {
    for ((name, list) in rows.sortedWith(compareBy({ it.group.lowercase() }, { it.name.lowercase() })).groupBy { it.group }) {
        el("h2", text = name)
        el("div", "list") {
            for (item in list) button("", "item") { open(item) }.apply {
                if (item.image.isNotEmpty()) el("img") { setAttribute("src", item.image); setAttribute("alt", "") }
                el("span", "name") { el("b", text = item.name); el("small", text = item.uom) }
                el("span", "amount", right(item))
            }
        }
    }
}

private fun items() {
    header("Items") { button("+", "pill", "Add item") { editItem(null) } }
    page("items") {
        if (shop.items.isEmpty()) el("p", "empty", "No items yet. Tap + to add one.")
        itemRows(shop.activeItems, { formatMoney(it.price) }, ::editItem)
        val hidden = shop.items.values.filter { it.disabled }
        if (hidden.isNotEmpty()) {
            el("h2", text = "Hidden")
            el("div", "list") { for (i in hidden) button(i.name, "item") { editItem(i) } }
        }
    }
}

private fun priceText(m: Money) = formatMoney(m).removePrefix(moneySign)

private fun price(input: HTMLInputElement, what: String): Money =
    requireNotNull(parseMoney(input.value)) { "Enter the $what, like 25.50" }

/** An order price is worth knowing, but nobody should have to look one up to count the stock. */
private fun orderPrice(input: HTMLInputElement): Money = if (input.value.isBlank()) 0 else price(input, "order price")

private fun count(text: String): Int =
    requireNotNull(text.trim().toIntOrNull()?.takeIf { it >= 0 }) { "Enter a whole number" }

private fun editItem(item: Item?, scanned: String = ""): Unit = sheet(item?.name ?: "New item") { close ->
    var image = item?.image ?: ""
    val theirs = rules.items && item != null
    val theirTax = theirs && shop.activeTaxes.any { it.id.startsWith("E-") }
    if (theirs) el("p", "note", "Name, price, category, unit${if (theirTax) ", tax" else ""} and barcode come from ERPNext. Change them there.")
    val name = field("Item name", item?.name ?: "", hint = "Coke 500ml, Chicken & Chips")
    val price = field("Selling price", item?.let { priceText(it.price) } ?: "", "decimal")
    // Next to each other, because an iPhone's Next arrow skipped Unit when the categories were between them.
    val both = el("div", "two")
    val category = both.field("Category", item?.group ?: lastCategory, hint = "Drinks, Food")
    val uom = both.field("Unit", item?.uom ?: "Nos")
    if (!theirs) el("div", "pills") {
        for (g in (shop.groups + listOf("Drinks", "Food")).distinct()) button(g) { category.value = g }
    }
    if (item == null) category.onfocus = { category.select() } // typing replaces the category of the item before
    for (it in listOf(name, price, category, uom)) it.disabled = theirs
    val counts = item == null && !rules.stock
    val opening = if (counts) field("Opening stock (optional)", mode = "numeric", hint = "How many you have now") else null
    val order = if (counts) field("Order price (optional)", mode = "decimal", hint = "What one costs you") else null
    val barcode = field("Barcode (optional)", item?.barcode ?: scanned)
    barcode.disabled = theirs
    // A scanner ends with Enter, which would save the item before it is finished.
    barcode.onkeydown = { if (it.key == "Enter") { it.preventDefault(); barcode.blur() } }
    if (!theirs) button("Scan the barcode") { scanOne { barcode.value = cleanBarcodes(barcode.value + " " + it) } }
    var tax = item?.tax ?: ""
    val taxes = shop.activeTaxes
    if (taxes.isNotEmpty()) {
        el("p", "note", "Tax")
        val pills = el("div", "pills wrap") { setAttribute("role", "group"); setAttribute("aria-label", "Tax") }
        val usual = shop.usualTax
        fun show() {
            pills.textContent = ""
            // An item whose own tax is no longer in use is sold without one.
            val now = if (tax.isEmpty() || tax == usual?.id) usual?.id ?: NO_TAX else tax.takeIf { id -> taxes.any { it.id == id } } ?: NO_TAX
            for ((id, label) in taxes.map { it.id to it.label } + (NO_TAX to "No tax")) pills.button(label, if (id == now) "pill on" else "pill") {
                tax = if (id == usual?.id) "" else id
                show()
            }.also { b -> b.setAttribute("aria-pressed", "${id == now}"); if (theirTax) b.setAttribute("disabled", "") }
        }
        show()
    }
    val code = field("Item code (same as the name)", item?.code ?: "")
    code.disabled = true
    if (item == null) name.oninput = { code.value = name.value.trim() }
    el("div", "field photo") {
        el("span", text = "Photo")
        val preview = el("img", "preview") { hidden = image.isEmpty(); if (image.isNotEmpty()) setAttribute("src", image) }
        val file = document.createElement("input") as HTMLInputElement
        file.type = "file"
        file.accept = "image/*"
        val choose = button(if (image.isEmpty()) "Add photo" else "Change photo") { file.click() }
        file.onchange = {
            file.files?.get(0)?.let { f -> act { image = thumbnail(f); preview.setAttribute("src", image); preview.hidden = false; choose.textContent = "Change photo" } }
        }
    }
    suspend fun store(hide: Boolean = false) {
        val next = shop.saveItem(Item(item?.code ?: "", name.value, category.value, uom.value, price(price, "selling price"), image, hide, tax, barcode.value))
        val qty = opening?.value?.trim().orEmpty()
        save(if (qty.isEmpty()) next else next.setOpening(name.value.trim(), count(qty), orderPrice(order!!), price(price, "selling price"), stamp()))
        lastCategory = category.value.trim()
    }
    submit("Save") { store(); close(); render() }
    if (item == null) button("Save and add another", "pill wide") { act { store(); render(); editItem(null) } }
    else button(if (item.disabled) "Show in menu" else "Hide from menu", "link wide") { act { store(!item.disabled); close(); render() } }
    if (item == null) name.focus()
}

private fun left(balance: Int) = if (balance < 0) "$balance in stock" else "$balance left"

private fun stock() {
    if (rules.stock) return erpStock()
    header("Opening stock")
    page("stock") {
        if (shop.activeItems.isEmpty()) el("p", "empty", "Add items first, then count them here.")
        val lines = shop.stock().associateBy { it.item.code }
        itemRows(shop.activeItems, { left(lines.getValue(it.code).balance) }, ::countItem)
    }
}

private fun countItem(item: Item) = sheet(item.name) { close ->
    val last = shop.lastOpening(item.code)
    el("p", "note", "Count what you have now.")
    val qty = field("Quantity (${item.uom})", mode = "numeric")
    val order = field("Order price (optional)", last?.takeIf { it.orderPrice > 0 }?.let { priceText(it.orderPrice) } ?: "", "decimal")
    val selling = field("Selling price", priceText(item.price), "decimal")
    submit("Save") {
        save(shop.setOpening(item.code, count(qty.value), orderPrice(order), price(selling, "selling price"), stamp()))
        close()
        render()
    }
    qty.focus()
}

/** ERPNext keeps the stock, so there is nothing to count here. */
private fun erpStock() {
    header("Stock")
    page("stock") {
        el("p", "note", "From ERPNext, less what was just sold. Count it there.")
        val counted = shop.counted
        val lines = shop.stock().associateBy { it.item.code }
        for ((g, items) in shop.activeItems.filter { it.code in counted }.groupBy { it.group }) {
            el("h2", text = g)
            el("div", "list") {
                for (i in items) el("div", "item") {
                    el("span", "name", i.name)
                    el("span", "amount", left(lines.getValue(i.code).balance))
                }
            }
        }
    }
}

private fun items(n: Int) = if (n == 1) "1 item" else "$n items"

private fun sales(n: Int) = if (n == 1) "1 sale" else "$n sales"

/** The day the report shows, as its first moment. Null is today, also after midnight passes. */
private var reportDay: Long? = null

private fun dayName(at: Long) = Date(at.toDouble()).toLocaleDateString("en-GB", dateLocaleOptions { weekday = "short"; day = "numeric"; month = "long"; year = "numeric" })

private fun report() {
    val today = startOfToday()
    val day = reportDay ?: today
    val isToday = day == today
    header("Report") {
        button("PDF", "pill", "PDF sales report") { pdfReport() }
    }
    page("report") {
        el("div", "row days") {
            button("‹", "pill", "Day before") { reportDay = startOfDay(day, -1); render() }
            el("span", text = if (isToday) "Today, ${dayName(day)}" else dayName(day))
            button("›", "pill", "Day after") { reportDay = startOfDay(day, 1).takeIf { it < today }; render() }.apply {
                if (isToday) setAttribute("disabled", "")
            }
        }
        if (isToday && shop.needsBackup(lastBackup, today, sync::hasSale)) el("div", "row remind") {
            el("span", text = if (team == null) "Earlier sales have no backup." else "Some sales are only on this phone.")
            button("Save backup", "pill") { act { backup() } }
        }
        val mine = shop.openShift(user?.name ?: "")
        if (isToday && mine != null) el("div", "row remind") {
            el("span", text = "Your shift since ${shiftTime(mine.openedAt)}")
            button("Close shift", "pill") { closeShift(mine) }
        }
        val sold = shop.sold(day, startOfDay(day, 1))
        val open = shop.openSales
        val earlier = if (isToday) shop.unpaidSales - sold.unpaid.toSet() else emptyList()
        // Amounts too long for three columns: Total goes below Paid and Unpaid, and names above their amounts.
        val wide = listOf(sold.paidTotal, sold.unpaidTotal, sold.total, earlier.sumOf { it.total }).any { formatMoney(it).length > 9 }
        el("div", if (wide) "cards wide" else "cards") {
            for ((title, list) in listOf("Paid" to sold.paid, "Unpaid" to sold.unpaid, "Total" to sold.all)) el("div") {
                el("small", text = title)
                el("strong", text = formatMoney(list.sumOf { it.total }))
                el("small", text = sales(list.size))
            }
        }
        if (isToday && open.isNotEmpty()) el("p", "note", "Still open: ${sales(open.size)}, ${formatMoney(open.sumOf { it.total })}, not counted.")
        val people = sold.byPerson()
        if (people.isNotEmpty()) {
            el("h2", text = "Sales people")
            el("table") {
                el("tr") { for (h in listOf("", "Paid", "Unpaid", "Total")) el("th", text = h) }
                fun line(name: String, part: Sold) = if (!wide) amounts(name, part.paidTotal, part.unpaidTotal, part.total) else {
                    el("tr", "who") { el("th", text = name).setAttribute("colspan", "4") }
                    amounts("", part.paidTotal, part.unpaidTotal, part.total)
                }
                for ((who, part) in people) line(who, part)
                if (people.size > 1) line("Total", sold).className = "sum"
            }
        }
        if (sold.paid.isNotEmpty()) {
            val methods = shop.paidByMethod(sold.paid)
            el("h2", text = "Paid by")
            el("table") {
                for ((label, sum) in methods) amounts(label, sum)
                if (methods.size > 1) amounts("Total", sold.paidTotal).className = "sum"
            }
        }
        val taxes = taxesIn(sold.all)
        if (taxes.isNotEmpty()) {
            el("h2", text = "Tax in these sales")
            el("table") { for ((tax, sum) in taxes) amounts(tax.label, sum) }
        }
        shiftList(day, isToday, mine)
        if (people.isNotEmpty()) {
            el("h2", text = "Sales")
            el("table", "sales") {
                el("tr") { for (h in listOf("", "Paid", "Unpaid")) el("th", text = h) }
                for ((who, part) in people) {
                    if (people.size > 1) el("tr", "who") { el("th", text = who).setAttribute("colspan", "3") }
                    for (s in part.all.sortedByDescending { it.paidAt ?: it.closedAt }) soldRow(s)
                    amounts(if (people.size > 1) "Sub-total" else "Total", part.paidTotal, part.unpaidTotal).className = "sum"
                }
            }
            el("p", "note", "Tap a sale to correct it, send a receipt or mark it paid.")
        }
        if (earlier.isNotEmpty()) {
            el("h2", text = "Owed from earlier days")
            el("table", "sales") {
                for (s in earlier) soldRow(s, localDateTime(s.closedAt!!).first)
                amounts("Total", 0, earlier.sumOf { it.total }).className = "sum"
            }
        }
        if (isToday) {
            el("h2", text = "Stock")
            el("table") {
                val counted = shop.counted
                el("tr") { for (h in if (rules.stock) listOf("Item", "Left") else listOf("Item", "Opening", "Sold", "Balance")) el("th", text = h) }
                for (line in shop.stock()) if (!rules.stock || line.item.code in counted) el("tr") {
                    el("td", text = line.item.name)
                    for (n in if (rules.stock) listOf(line.balance) else listOf(line.opening, line.sold, line.balance)) el("td", text = "$n")
                }
            }
            el("p", "note", if (rules.stock) "From ERPNext, less what was just sold." else "Sold since the last count, open sales included.")
        }
    }
}

private fun shiftTime(at: Long) = localDateTime(at).let { (date, time) -> if (at >= startOfToday()) time.take(5) else "$date ${time.take(5)}" }

/** The shifts closed on this day, and today also the ones that are open. Without any, only an offer to start one. */
private fun Element.shiftList(day: Long, isToday: Boolean, mine: Shift?) {
    val closed = shop.shiftsClosed(day, startOfDay(day, 1))
    val open = if (isToday) shop.shifts.values.filter { it.isOpen }.sortedBy { it.openedAt } else emptyList()
    if (closed.isEmpty() && !isToday) return
    el("h2", text = "Shifts")
    if (closed.isNotEmpty() || open.isNotEmpty()) el("div", "list") {
        for (s in closed + open) button("", "item") { if (s.isOpen && s.id == mine?.id) closeShift(s) else shiftDetails(s) }.apply {
            el("span", "name") {
                el("b", text = s.owner.ifEmpty { "No name" })
                el("small", text = if (s.isOpen) "Since ${shiftTime(s.openedAt)}" else "${shiftTime(s.openedAt)} to ${localDateTime(s.closedAt!!).second.take(5)}")
            }
            el("span", "amount", if (s.isOpen) "Open" else differenceText(s.difference))
        }
    }
    if (isToday && mine == null) {
        el("p", "note", "Count the cash when you start and when you stop, to see if it is right.")
        button("Start shift") { startShift() }
    }
}

private fun startShift() = sheet("Start shift") { close ->
    val cash = field("Cash you start with", mode = "decimal", hint = "0 if there is none")
    submit("Start shift") {
        save(shop.startShift(price(cash, "cash you start with"), stamp()))
        close()
        render()
        toast("Shift started")
    }
    cash.focus()
}

private fun closeShift(shift: Shift) = sheet("Close shift") { close ->
    val first = el("p", "note", "Count all the cash, also what you started with.")
    // Shown only once something is entered, so that people count first. They are above the field, because below it they
    // would push the note behind the button, where the keyboard's Next arrow can't reach it.
    val result = el("p", "change") { setAttribute("role", "status"); hidden = true }
    val should = el("p", "note") { hidden = true }
    val cash = field("Cash you counted", mode = "decimal")
    cash.oninput = {
        val counted = parseMoney(cash.value)
        for (e in listOf(result, should)) e.hidden = counted == null
        first.hidden = counted != null
        if (counted != null) {
            val expected = shop.expectedCash(shift)
            result.textContent = differenceText(counted - expected)
            should.textContent = "Started with ${formatMoney(shift.float)}, cash sales ${formatMoney(expected - shift.float)}, so ${formatMoney(expected)}."
        }
        // The lines above can have grown.
        cash.asDynamic().scrollIntoView(js("({ block: 'start' })"))
        null
    }
    val note = field("Note (optional)", hint = "K50 for charcoal")
    submit("Close shift") {
        save(shop.closeShift(shift.id, price(cash, "cash you counted"), note.value, Date.now().toLong()))
        close()
        render()
        toast("Shift closed. ${differenceText(shop.shifts.getValue(shift.id).difference)}", "Undo") { act { save(shop.reopenShift(shift.id)); render() } }
    }
    cash.focus()
}

private fun shiftDetails(s: Shift) = sheet(s.owner.ifEmpty { "Shift" }) { close ->
    el("p", "note", "Since ${shiftTime(s.openedAt)}" + if (s.isOpen) "" else ", closed ${shiftTime(s.closedAt!!)}")
    val sold = shop.salesOf(s)
    el("table") {
        amounts("Started with", s.float)
        for ((label, sum) in shop.paidByMethod(sold)) amounts(label, sum)
        if (!s.isOpen) {
            amounts("Cash there should be", s.expected).className = "sum"
            amounts("Cash counted", s.counted).className = "sum"
        }
    }
    if (!s.isOpen) el("p", "change", differenceText(s.difference))
    if (s.note.isNotEmpty()) el("p", text = s.note)
    if (!s.isOpen && s.owner == user?.name && shop.openShift(s.owner) == null) button("Open the shift again", "link wide") {
        act { save(shop.reopenShift(s.id)); close(); render() }
    }
}

private fun Element.amounts(name: String, vararg sums: Money) = el("tr") {
    el("td", text = name)
    for (sum in sums) el("td", text = if (sum == 0L) "–" else formatMoney(sum))
}

/** A sale with its amount under Paid or under Unpaid. */
private fun Element.soldRow(s: Sale, time: String = localDateTime(s.paidAt ?: s.closedAt!!).second.take(5)) = el("tr") {
    el("td") {
        button("", "sale") { if (s.isUnpaid) settle(s) else saleDetails(s) }.apply {
            el("b", text = shop.customers[s.customerId]?.name ?: "")
            el("small", text = listOf(time, if (s.isUnpaid) "" else shop.methodLabel(s), s.lines.joinToString { "${it.qty} ${it.name}" }).filter { it.isNotEmpty() }.joinToString(" · "))
        }
    }
    el("td", text = if (s.isUnpaid) "" else formatMoney(s.total))
    el("td", text = if (s.isUnpaid) formatMoney(s.total) else "")
}

private fun saleDetails(sale: Sale): Unit = sheet(shop.customers[sale.customerId]?.name ?: "Sale") { close ->
    val (date, time) = localDateTime(sale.paidAt!!)
    el("p", "note", listOf("$date ${time.take(5)}", shop.methodLabel(sale), sale.owner).filter { it.isNotEmpty() }.joinToString(" · "))
    el("div", "list") {
        for (l in sale.lines) el("div", "item") {
            el("span", "name", "${l.qty} × ${l.name}")
            el("span", "amount", formatMoney(l.amount))
        }
    }
    for ((tax, sum) in sale.taxes) if (!tax.included) el("div", "row") { el("span", text = tax.label); el("span", "amount", formatMoney(sum)) }
    el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(sale.total)) }
    for ((tax, sum) in sale.taxes) if (tax.included) el("p", "note", "${tax.label} in the total: ${formatMoney(sum)}")
    button("Send receipt", "pill strong wide") {
        act { note("receipt"); saveFile("receipt-$date-${time.take(5).replace(":", "h")}.pdf", "application/pdf", receipt(shop, sale, ::localDateTime)) }
    }
    button("Change payment method", "pill wide") {
        askMethod(sale, null, "What should it be?") { m, _ -> act { save(shop.changeMethod(sale.id, m.id)); render(); toast("Changed to ${m.label}") } }
    }
    button("Open the sale again", "link wide") {
        act { save(shop.reopen(sale.id)); close(); customerId = sale.customerId; tab = Tab.Sell; render() }
    }
}

private fun more() {
    header("More") { button("Lock", "pill") { lockNow() } }
    page("more") {
        if (updateReady) el("div", "row remind") {
            el("span", text = "New version ready")
            button("Update now", "pill") { reload() }
        }
        el("h2", text = "Payment methods")
        el("div", "list") {
            // Two phones that each had Cash before they shared keep both, because old sales point to them. One is enough to see.
            for (m in shop.methods.values.sortedWith(compareBy({ it.disabled }, { it.type }, { it.label }, { it.id })).distinctBy { it.label }) methodRow(m) { editMethod(m) {} }.apply {
                if (m.disabled) el("span", "note", "Not in use")
            }
        }
        button("Add payment method") { editMethod(null) {} }
        el("h2", text = "Taxes")
        if (shop.taxes.isEmpty()) el("p", "note", "Only if you charge one, like VAT.")
        else el("div", "list") {
            for (t in shop.activeTaxes + shop.taxes.values.filter { it.disabled }) button("", "item") { editTax(t) }.apply {
                el("span", "name") { el("b", text = t.label); el("small", text = if (t.included) "In your prices" else "Added to your prices") }
                el("span", "note", if (t.disabled) "Not in use" else if (t.usual) "Usual" else "")
            }
        }
        button("Add tax") { editTax(null) }
        // Amounts are bare numbers, so the currency can only be chosen before the first sale.
        if (shop.sales.isEmpty() && !rules.items && !rules.stock) {
            el("h2", text = "Currency")
            val now = CURRENCIES.firstOrNull { it.code == currency }
            el("div", "list") {
                button("", "item") { chooseCurrency() }.apply { el("span", "name", now?.name ?: currency); el("span", "amount", moneySign.trim()) }
            }
            el("p", "note", "Stays the same after your first sale.")
        }
        el("h2", text = "Users")
        el("div", "list") { for (u in users) button("", "item") { editUser(u) }.apply { el("b", text = u.name) } }
        el("p", "note", "Add a second user: only they can reset a forgotten PIN.")
        button("Add user") {
            sheet("New user") { close ->
                val name = field("Name")
                val pin = newPin("4-digit PIN")
                submit("Save") { addUser(name.value, pin.value); close(); render() }
                name.focus()
            }
        }
        sharing()
        el("h2", text = "Backup")
        el("p", "note", if (team == null) "Only on this phone. Save a backup every day." else "Shared sales are saved on the server.")
        if (team == null || lastBackup > 0) el("p", "note", if (lastBackup == 0L) "No backup saved yet." else localDateTime(lastBackup).let { (date, time) -> "Last backup: $date ${time.take(5)}" })
        el("div", "pills wrap") {
            button("Save backup") { act { backup() } }
            if (team == null) restoreButton("pill")
        }
        if (inIphoneBrowser) el("p", "note", "The Home Screen app starts empty. To move there, save a backup here and restore it there.")
        el("p", "note version", "Mii POS $APP_VERSION")
        if (!updateReady && worker != null) button("Check for updates", "link updates") {
            launch({ toast("No connection.") }) {
                findUpdate()
                if (worker.installing == null && worker.waiting == null && !updateReady) toast("Up to date") else toast("Updating")
            }
        }
    }
}

/** Asks once a day at most, and never while someone is in the middle of something. */
private fun askForPlan() {
    val today = localDateTime(Date.now().toLong()).first
    if (!rules.plan.ask || user == null || team == null || window.navigator.onLine != true || document.querySelector(".sheet") != null) return
    if (window.localStorage["mii-plan"] == today || shop.openSales.any { it.customerId == customerId }) return
    window.localStorage["mii-plan"] = today
    choosePlan()
}

/** Says plainly what a free shop gives, and what a paying one keeps to itself. */
private fun choosePlan(): Unit = sheet("Privacy and support") { close ->
    val team = team ?: return@sheet
    el("p", text = "On the free plan we analyse what your shop shares. Paid plans limit that or stop it.")
    val place = el("div", "plans") { el("p", "note", "Loading.") }
    launch({ place.textContent = ""; place.el("p", "note", it.message ?: "That did not work") }) {
        val offers = offers(team)
        place.textContent = ""
        for (o in offers.plans) place.el("section") {
            setAttribute("aria-label", o.title)
            el("div", "row") { el("h3", text = o.title); if (o.price.isNotEmpty()) el("b", text = o.price) }
            el("p", text = o.privacy)
            el("p", "note", o.support)
            if (o.title == rules.plan.name && !rules.plan.ask) el("p", "note", "Your plan")
            else button(if (o.free) "Agree and use for free" else "Choose ${o.title}", "pill wide") {
                act {
                    setRules(choosePlan(team, o.title, user?.name ?: ""))
                    close()
                    render()
                    if (o.free) toast("You can change this in More") else howToPay(o, offers)
                }
            }
        }
        if (offers.left == 0) place.el("p", "note", "All founder places are taken, so the private plans are not on offer now." + if (offers.contact.isEmpty()) "" else " Write to ${offers.contact} to be told when they are back.")
        else if (offers.left != null) place.el("p", "note", "Founder places left: ${offers.left}. A place is yours once your payment is in.")
        else if (offers.plans.all { it.free }) place.el("p", "note", "The private plans have no price yet." + if (offers.contact.isEmpty()) "" else " Write to ${offers.contact}.")
        place.el("p", "note", "We use it to improve Mii and to learn how shops sell. Tell your customers and staff if their names are included. The free plan always includes this. To end it, choose another plan or stop sharing.")
        place.el("a", "link", "Privacy page") { setAttribute("href", "/privacy"); setAttribute("target", "_blank") }
    }
    button("Not now", "link wide") { close() }
}

private fun howToPay(o: Offer, offers: Offers) = sheet("${o.title}: ${o.price}") { close ->
    el("p", "lines", offers.howToPay.ifEmpty { "We will tell you how to pay." })
    if (offers.contact.isNotEmpty()) el("p", text = "Questions: ${offers.contact}")
    el("p", "note", "Nothing of your shop is analysed from now on, also while your payment is on its way.")
    submit("OK") { close() }
}

private fun chooseCurrency() = sheet("Currency") { close ->
    el("div", "list") {
        for (c in CURRENCIES) button("", "item") {
            act {
                setRules(team?.let { shopCurrency(it, c.code) } ?: Rules(c.code))
                close()
                render()
            }
        }.apply { el("span", "name", c.name); el("span", "amount", c.sign.trim()) }
    }
}

private fun Element.sharing() {
    el("h2", text = "Phones")
    val team = team
    if (team == null) {
        el("p", "note", "Keep a copy on the server and sell from more phones.")
        el("div", "pills wrap") {
            button("Share this shop") { startSharing() }
            button("Join with a code") { joinSharing() }
        }
        return
    }
    el("p") { el("b", text = team.shop) }
    val status = el("p", "note") { setAttribute("role", "status") }
    fun show() {
        val n = waiting(shop, sync).size
        val left = if (n == 1) "1 change is" else "$n changes are"
        status.textContent = when {
            sharer.problem != null -> sharer.problem + if (n > 0) " $left waiting." else ""
            n > 0 -> "Sending. $left waiting."
            sharer.lastDone == 0.0 -> "Connecting."
            else -> "Up to date. Last checked ${localDateTime(sharer.lastDone.toLong()).second.take(5)}."
        }
    }
    show()
    sharer.onStatus = { if (status.isConnected) show() }
    sharer.soon(0)
    val list = el("div", "list")
    launch({}) {
        for (p in teamPhones(team)) list.button("", "item") { if (p.me) stopSharing() else cutOff(team, p) }.apply {
            el("span", "name") {
                el("b", text = p.name.ifBlank { "No name" })
                el("small", text = if (p.me) "This phone" else seenText(p.seen))
            }
        }
    }
    el("div", "pills wrap") {
        button("Add a phone") { invite() }
        button("Stop sharing") { stopSharing() }
    }
    val safety = el("div", "row remind") { hidden = true }
    launch({}) {
        val age = recoveryAge(team)
        safety.hidden = false
        safety.el("span", text = if (age == null) "If you lose this phone, a recovery code brings your shop back." else "Recovery code made ${agoText(age)}.")
        safety.button(if (age == null) "Get the code" else "Make a new one", "pill") { if (age == null) recovery() else renewRecovery() }
    }
    if (rules.plan.name != null || rules.plan.ask) {
        val plan = rules.plan
        el("h2", text = "Privacy and support")
        el("div", "list") {
            button("", "item") { choosePlan() }.apply {
                el("span", "name") {
                    el("b", text = plan.name ?: "Choose a plan")
                    el("small", text = when {
                        plan.name == null -> "Nothing is analysed until you choose."
                        plan.ask -> "Paid until ${plan.until}. Nothing is analysed now."
                        plan.waiting -> "Waiting for your payment. Nothing is analysed."
                        plan.until != null -> "Paid until ${plan.until}"
                        else -> "Tap to see what we do with your data."
                    })
                }
            }
        }
    }
    el("h2", text = "ERPNext")
    val place = el("section", "erp") { setAttribute("aria-label", "ERPNext"); el("p", "note", "Connecting.") }
    fun show(erp: ErpNext) { place.textContent = ""; place.erpNext(team, erp, ::show) }
    launch({ e -> place.textContent = ""; place.el("p", "note", e.message ?: "That did not work") }) { show(erpStatus(team)) }
}

private fun Element.erpNext(team: Team, erp: ErpNext, show: (ErpNext) -> Unit) {
    if (!erp.connected) {
        el("p", "note", "Send your sales to your own ERPNext.")
        if (erp.here) el("p", "note", "For the ERPNext on ${window.location.host}, open Mii Settings there. It needs no API key.")
        button("Connect ERPNext") { connectErpNext(team, show) }
        return
    }
    el("p") { el("b", text = erp.company) }
    el("p", "note", erp.url.substringAfter("//"))
    val sending = erp.waiting - erp.failed.size
    el("p", "note", when {
        erp.problem != null -> "${erp.problem} It will retry."
        sending > 0 -> "Sending. $sending waiting."
        erp.failed.isNotEmpty() -> "ERPNext refused ${erp.failed.size}. Fix it there, then try again."
        else -> "Up to date."
    }).setAttribute("role", "status")
    if (erp.failed.isNotEmpty()) el("div", "list") {
        for ((error, records) in erp.failed.groupBy { it.error }) el("div", "item") {
            el("span", "name") {
                el("b", text = records.joinToString(", ") { recordName(it) })
                el("small", text = error)
            }
        }
    }
    el("div", "list") {
        button("", "item") {
            useErpNext(
                "Items and prices", erp.priceList, "Use ERPNext's items", "Use Mii's own",
                "Items, prices, customers and payment methods come from ERPNext. You change them there.", "Which price list?", { on, name -> erpItems(team, on, name) }, show,
            )
        }.apply { el("span", "name") { el("b", text = "Items and prices"); el("small", text = erp.priceList ?: "Mii's own") } }
        button("", "item") {
            useErpNext(
                "Stock", erp.warehouse, "Use ERPNext's stock", "Use Mii's own",
                "Phones show ERPNext's stock, and each new sale is taken out of it. You count it there.", "Which warehouse?", { on, name -> erpStock(team, on, name) }, show,
            )
        }.apply { el("span", "name") { el("b", text = "Stock"); el("small", text = erp.warehouse ?: "Mii's own") } }
    }
    el("div", "pills wrap") {
        button(if (erp.failed.isNotEmpty() || erp.problem != null) "Try again" else "Check now") {
            act { erpRetry(team).let(show) }
            window.setTimeout({ if (isConnected) launch({}) { show(erpStatus(team)) } }, 4000)
        }
        button("Disconnect") {
            sheet("Disconnect ERPNext?") { close ->
                el("p", text = "New sales are no longer sent.")
                submit("Disconnect") { show(erpDisconnect(team)); close() }
            }
        }
    }
}

/** Turns a part of the link on, with the price list or warehouse to use, or off if it is on. [now] is the one in use. */
private fun useErpNext(
    title: String, now: String?, start: String, stop: String, what: String, which: String,
    use: suspend (Boolean, String?) -> ErpNext, show: (ErpNext) -> Unit,
) = sheet(title) { close ->
    suspend fun done(erp: ErpNext) {
        close()
        show(erp)
        sharer.soon(0)
    }
    if (now != null) {
        el("p", text = "Now from $now.")
        submit(stop) { done(use(false, null)) }
        return@sheet
    }
    el("p", "note", what)
    val choice = Choice(this)
    submit(start) {
        val erp = use(true, choice.picked)
        if (erp.choices.isEmpty()) done(erp) else choice.ask(which, erp.choices)
    }
}

/** A question that only comes up when ERPNext has several of something. */
private class Choice(sheet: Element) {
    private val place = sheet.el("div", "pills wrap")
    var picked: String? = null
        private set

    fun ask(question: String, names: List<String>) {
        place.textContent = ""
        place.el("p", "note", question)
        val pills = mutableListOf<HTMLElement>()
        for (name in names) pills += place.button(name) {
            picked = name
            pills.forEach { it.classList.toggle("on", it.textContent == name) }
        }
    }
}

private fun recordName(r: ErpRefusal): String = when (r.kind) {
    "item" -> shop.items[r.id]?.name
    "customer" -> shop.customers[r.id]?.name
    "method" -> shop.methods[r.id]?.label
    else -> shop.sales[r.id]?.let { s -> "Sale of ${formatMoney(s.total)} to ${shop.customers[s.customerId]?.name}" }
} ?: "A ${r.kind}"

private fun connectErpNext(team: Team, show: (ErpNext) -> Unit) = sheet("Connect ERPNext") { close ->
    el("p", "note", "In ERPNext: your user, Settings, API Access, Generate Keys. The user must be allowed to make items, customers, invoices and payments.")
    val url = field("ERPNext address", mode = "url", hint = "https://shop.example.com")
    val key = field("API key")
    val secret = field("API secret") // readable, because an iPhone offers to save anything shown as dots as a password
    val choice = Choice(this)
    submit("Connect") {
        val erp = erpConnect(team, url.value, key.value, secret.value, choice.picked)
        if (erp.choices.isNotEmpty()) return@submit choice.ask("Which company is this shop?", erp.choices)
        close()
        show(erp)
        sharer.soon(0)
        toast("Connected to ${erp.company}")
    }
    url.focus()
}

private fun seenText(seconds: Int?) = if (seconds == null) "Not seen yet" else "Seen ${agoText(seconds)}"

private fun agoText(seconds: Int) = when {
    seconds < 60 -> "just now"
    seconds < 3600 -> "${seconds / 60} min ago"
    seconds < 86_400 -> "${seconds / 3600} h ago"
    else -> "${seconds / 86_400} days ago"
}

/** The code is shown once: the server keeps no copy that could be read. */
private fun recovery(): Unit = sheet("Recovery code") { close ->
    val team = team ?: return@sheet
    val place = el("p", "code long", "…")
    el("p", "note", "Lost your phone? Enter this on a new one under Join with a code. Keep it private: it opens your shop.")
    var text = ""
    submit("Send it to myself") {
        if (text.isNotEmpty() && sendText("mii-recovery-code.txt", "Recovery code of ${team.shop} for Mii POS (${window.location.host}/pos): $text")) close()
    }
    launch({ place.textContent = ""; toast(it.message ?: "That did not work") }) {
        text = recoveryCode(team).chunked(4).joinToString(" ")
        place.textContent = text
        stale = true // the page behind still offers to make a code
    }
}

private fun renewRecovery() = sheet("Make a new code?") { _ ->
    el("p", text = "The old code stops working.")
    submit("Make a new code") { recovery() }
}

/** Once a day, before selling starts, as long as a lost phone or a deleted icon would take the sales with it. */
private fun offerSafety() {
    val today = localDateTime(Date.now().toLong()).first
    if (team != null || window.navigator.onLine != true || shop.sales.values.none { !it.isOpen } || window.localStorage["mii-safety"] == today) return
    window.localStorage["mii-safety"] = today
    startSharing("Keep your sales safe", "If this phone is lost or the icon deleted, your sales are gone.")
}

private fun startSharing(title: String = "Share this shop", why: String? = null) = sheet(title) { close ->
    if (why != null) el("p", text = why)
    el("p", "note", "Items and sales are copied to ${window.location.host}. Other phones can join.")
    val name = field("Shop name")
    val phone = field("Name of this phone", device() ?: "", hint = "For example, Till")
    submit("Start sharing") { enterTeam(startTeam(name.value, phone.value.ifBlank { "Phone" })); close(); render(); recovery() }
    if (why != null) button("Not today", "link wide") { close() } else name.focus()
}

private fun joinSharing() = sheet("Join a shop") { close ->
    el("p", "note", "From the other phone: More, Add a phone. Or your recovery code.")
    val code = field("Code", hint = "8 digits or your recovery code")
    val phone = field("Name of this phone", device() ?: "", hint = "For example, Waiter")
    if (shop.items.isNotEmpty() || shop.sales.isNotEmpty())
        el("p", "note", "This phone's ${items(shop.items.size)} and ${sales(shop.sales.size)} are added to the shop. Count your stock again after joining.")
    submit("Join") { enterTeam(joinTeam(code.value, phone.value.ifBlank { "Phone" }, currency.takeIf { shop.sales.isNotEmpty() })); close(); render(); toast("Joined ${team!!.shop}") }
    code.focus()
}

private fun invite() = sheet("Add a phone") { close ->
    val code = el("p", "code", "…")
    el("p", "note", "On the other phone: add yourself, then More, Join with a code. Works once, for 10 minutes.")
    launch({ code.textContent = ""; toast(it.message ?: "That did not work") }) {
        code.textContent = inviteCode(team ?: return@launch).chunked(4).joinToString(" ")
        val before = teamPhones(team ?: return@launch).map { it.id }.toSet()
        while (code.isConnected) {
            Promise<Unit> { done, _ -> window.setTimeout({ done(Unit) }, 3000) }.await()
            if (!code.isConnected) break
            // Losing the connection for a moment is no reason to stop looking.
            val new = try { teamPhones(team ?: break).firstOrNull { it.id !in before } } catch (e: Refused) { null } ?: continue
            close()
            render()
            toast("${new.name} joined")
        }
    }
}

private fun stopSharing() = sheet("Stop sharing?") { close ->
    val n = waiting(shop, sync).size
    el("p", text = "This phone keeps what it has, but gets nothing new.")
    if (n > 0) el("p", text = if (n == 1) "1 change was not sent yet." else "$n changes were not sent yet.")
    submit("Stop sharing") {
        val old = team
        leaveTeam()
        close()
        render()
        if (old != null) launch({}) { removePhone(old, old.phone) }
    }
}

private fun cutOff(team: Team, phone: TeamPhone) = sheet(phone.name) { close ->
    el("p", text = "It keeps its sales, but gets nothing new.")
    submit("Remove ${phone.name}") { removePhone(team, phone.id); close(); render() }
}

/** Works at any time and with no internet. On a phone it opens the share sheet, where WhatsApp is one of the choices. */
private fun pdfReport() = sheet("Sales report") { close ->
    el("p", "note", "A PDF to keep or send.")
    val today = startOfToday()
    val shown = reportDay
    val choices = listOf("Today" to today, "Last 7 days" to startOfDay(today, -6), "All sales" to 0L)
    for ((label, from) in if (shown == null) choices else listOf(dayName(shown) to shown) + choices) button(label, "pill wide") {
        act {
            note("pdf")
            val now = stamp()
            val date = localDateTime(now.at).first
            val period = when (from) {
                today -> date
                shown -> localDateTime(from).first
                0L -> "All sales up to $date"
                else -> "${localDateTime(from).first} to $date"
            }
            close()
            val name = if (from == shown) "sales-$period.pdf" else "sales-$date-${label.lowercase().replace(' ', '-')}.pdf"
            val until = if (from == shown) startOfDay(from, 1) else Long.MAX_VALUE
            saveFile(name, "application/pdf", salesReport(shop, period, from, now, until, ::localDateTime))
        }
    }
}

/** When a backup was last saved from this phone, or 0. */
private var lastBackup: Long
    get() = window.localStorage.getItem("mii-last-backup")?.toLongOrNull() ?: 0
    set(at) = window.localStorage.setItem("mii-last-backup", "$at")

private fun Element.restoreButton(cls: String) {
    val file = document.createElement("input") as HTMLInputElement
    file.type = "file"
    file.accept = ".json,application/json"
    file.onchange = { file.files?.get(0)?.let { f -> act { restore((f.asDynamic().text() as Promise<String>).await()) } } }
    button("Restore backup", cls) { file.click() }
}

private suspend fun backup() {
    val at = Date.now().toLong()
    val rows = db.run(SHOP_TABLES.map { Sql(it, "SELECT * FROM $it") })
    val text = toJson(mapOf("app" to "Mii POS", "version" to 1, "currency" to currency, "erpnext" to erpnextDocs(shop, ::localDateTime), "tables" to SHOP_TABLES.zip(rows).toMap()))
    if (saveFile("mii-pos-${localDateTime(at).first}.json", "application/json", text)) {
        lastBackup = at
        render()
    }
}

/** Reads the file fully before asking, so a bad file can never replace good data. */
private suspend fun restore(text: String) {
    val (next, money) = try {
        val data = JSON.parse<dynamic>(text)
        shopFrom(SHOP_TABLES.map { t -> (data.tables[t] ?: arrayOf<Any>()).unsafeCast<Array<Array<Any?>>>().map { it.toList() } }) to (data.currency as String? ?: HOME_CURRENCY)
    } catch (e: Throwable) {
        throw IllegalArgumentException("That file is not a Mii POS backup")
    }
    sheet("Replace everything?") { close ->
        el("p", text = "${items(shop.items.size)} and ${sales(shop.sales.size)} here become ${items(next.items.size)} and ${sales(next.sales.size)} from the backup.")
        submit("Replace") { save(next); setRules(Rules(money)); customerId = WALK_IN; close(); render(); toast("Backup restored") }
    }
}
