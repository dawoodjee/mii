package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.*
import org.w3c.files.get
import kotlin.js.Date
import kotlin.js.Promise

data class User(val id: String, val name: String, val salt: String, val pinHash: String)

enum class Tab(val label: String) { Sell("Sell"), Items("Items"), Stock("Stock"), Report("Report"), More("More") }

private val db = Db()
private val root get() = document.getElementById("app") as HTMLElement
private var shop = Shop()
private var users = listOf<User>()
private var user: User? = null
private var tab = Tab.Sell
private var customerId = WALK_IN
private var group: String? = null
private var toastTimer = 0

private var updateReady = false

/** Opens a new version at once on the PIN screen, where nothing is in progress. Otherwise it waits for a tap or for Lock. */
private fun newVersion() {
    updateReady = true
    if (user == null && users.isNotEmpty()) return reload()
    if (tab == Tab.More && document.querySelector(".sheet") == null) render()
    toast("New version ready", "Open it") { reload() }
}

/** Waits for anything still being saved. */
private fun reload() = act { window.location.reload() }

/** Keeps the app and its panels in the part of the screen that the keyboard leaves free. iPhones do not do this themselves. */
private fun followKeyboard() {
    val view = window.asDynamic().visualViewport ?: return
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
        if (document.documentElement!!.classList.toggle("typing", typing) && document.activeElement is HTMLInputElement) {
            document.activeElement.asDynamic().scrollIntoView(js("({ block: 'nearest' })"))
        }
    }
    view.addEventListener("resize") { fit() }
    view.addEventListener("scroll") { fit() }
    window.addEventListener("scroll", { fit() })
    fit()
}

fun main() = launch(::fatal) {
    followKeyboard()
    val offline = window.navigator.asDynamic().serviceWorker
    if (offline != null) {
        offline.register("/sw.js", js("({ scope: '/pos' })"))
        if (offline.controller != null) offline.oncontrollerchange = { newVersion() }
    }
    val version = db.run(listOf(Sql("schema", "PRAGMA user_version")))[0][0][0] as Int
    migrate(version).let { if (it.isNotEmpty()) db.run(it) }
    load()
    if (WALK_IN !in shop.customers) save(shop.copy(customers = mapOf(WALK_IN to Customer(WALK_IN, "Walk-in"))))
    window.navigator.asDynamic().storage?.persist?.call(window.navigator.asDynamic().storage)
    if (updateReady && users.isNotEmpty()) return@launch window.location.reload() // it arrived while opening
    render()
}

private suspend fun load() {
    val rows = db.run((SHOP_TABLES + "user").map { Sql(it, "SELECT * FROM $it") })
    shop = shopFrom(rows)
    users = rows.last().map { User(it[0] as String, it[1] as String, it[2] as String, it[3] as String) }
}

private fun stamp() = Stamp(newId(), Date.now().toLong(), user?.name ?: "")

private suspend fun save(next: Shop) {
    val sql = changes(shop, next)
    if (sql.isNotEmpty()) db.run(sql)
    shop = next
}

private var queue: Promise<Any?> = Promise.resolve(null)

/** Runs actions one after another, so quick taps never overwrite each other, and shows the result only once saved. */
private fun act(block: suspend () -> Unit) {
    queue = queue.then {
        Promise<Any?> { done, _ ->
            launch({ e -> toast(e.message ?: "That did not work"); done(null) }) { block(); done(null) }
        }
    }.then { it }
}

private fun fatal(e: Throwable) {
    root.textContent = ""
    root.el("main", "center") {
        el("h1", text = "Mii POS can't open")
        el("p", text = if ("Access Handle" in (e.message ?: "") || "createSyncAccessHandle" in (e.message ?: "")) {
            "It is already open in another tab or window. Close that one, then try again."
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

private fun render() {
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
        for (t in Tab.entries) button(t.label, if (t == tab) "on" else "") { tab = t; reportDay = null; render() }.also {
            if (t == tab) it.setAttribute("aria-current", "page")
        }
    }
    for ((key, at) in scroll) (document.querySelector("[data-scroll='$key']") as? HTMLElement)?.let {
        it.scrollLeft = at.first
        it.scrollTop = at.second
    }
}

private fun header(title: String, build: HTMLElement.() -> Unit = {}) = root.el("header") { el("h1", text = title); build() }

private fun page(name: String, build: HTMLElement.() -> Unit) = root.el("main", "page") { dataset["scroll"] = name; build() }

/** A panel over the page. [build] gets a function that closes it. */
private fun sheet(title: String, build: HTMLElement.(close: () -> Unit) -> Unit) {
    document.querySelector(".sheet")?.remove()
    document.body!!.el("div", "sheet") {
        val shade = this
        onclick = { if (it.target == shade) shade.remove() }
        el("form", "panel") {
            setAttribute("role", "dialog")
            setAttribute("aria-label", title)
            onsubmit = { it.preventDefault() }
            el("div", "row") {
                el("h2", text = title)
                button("Close", "link") { shade.remove() }
            }
            build { shade.remove() }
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
            el("p", text = "${who.name} can no longer open the app. Their sales stay.")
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
        if (inIphoneBrowser) el("p", "tip", "First tap Share, then Add to Home Screen, and open Mii POS from there. What you add here in the browser does not move with it.")
        el("p", text = if (shop.items.isEmpty()) "Add yourself to start selling." else "Your items and sales are here. Add yourself to continue.")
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
                if (hashPin(entered, who.salt) == who.pinHash) user = who else { toast("Wrong PIN"); pad.clear() }
                render()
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
        if (group !in groups) group = groups.firstOrNull()
        el("div", "groups") {
            dataset["scroll"] = "groups"
            for (g in groups) button(g, if (g == group) "on" else "") { group = g; render() }
        }
        el("div", "grid") {
            dataset["scroll"] = "grid-$group"
            if (groups.isEmpty()) el("div", "empty") {
                el("p", text = "Add your menu to start selling.")
                button("Add item", "pill strong") { tab = Tab.Items; render(); editItem(null) }
            }
            val balances = shop.stock().associate { it.item.code to it.balance }
            for (item in shop.activeItems.filter { it.group == group }) {
                val qty = sale?.lines?.filter { it.code == item.code }?.sumOf { it.qty } ?: 0
                button("", if (qty > 0) "tile on" else "tile") { tap(item.code, 1) }.apply {
                    if (item.image.isNotEmpty()) el("img") { setAttribute("src", item.image); setAttribute("alt", "") }
                    el("b", text = item.name)
                    el("span", text = formatMoney(item.price))
                    el("small", text = left(balances.getValue(item.code)))
                    if (qty > 0) el("em", text = "$qty")
                }
            }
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
            el("div", "row total") {
                el("span", text = "Total")
                el("strong", text = formatMoney(sale.total)) { id = "total" }
            }
            el("div", "row") {
                button("Later", "pill wide") { later(sale) }
                button("Pay", "pill strong wide") { pay(sale) }
            }
        }
    }
}

private fun tap(code: String, delta: Int, rate: Money? = null) {
    val to = customerId
    clearToast() // the last sale's Undo must not lie over this sale's buttons
    act { save(shop.change(to, code, delta, stamp(), rate)); render() }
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
            el("small", text = "Close the sale. The money is still owed.")
        }
    }
    button("Add payment method", "link wide") { editMethod(null) { askMethod(sale, unpaid, title, then) } }
}

private fun pay(sale: Sale) = askMethod(sale, { closeUnpaid(sale) }) { m, change -> finish(sale.customerId, m.id, change) }

/** Someone has to owe it, so a walk-in needs a name first. */
private fun closeUnpaid(sale: Sale) {
    if (sale.customerId != WALK_IN) return finish(sale.customerId, UNPAID)
    pickName("Who owes this?") { id -> act { save(shop.assign(sale.id, id)); finish(id, UNPAID) } }
}

private fun changeText(change: Money) = if (change > 0) ". Change ${formatMoney(change)}" else ""

private fun settle(sale: Sale) = askMethod(sale, null) { m, change ->
    act {
        save(shop.settle(sale.id, m.id, Date.now().toLong()))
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

private fun finish(from: String, methodId: String, change: Money = 0) = act {
    val current = shop.openSale(from) ?: return@act
    save(shop.pay(current.id, methodId, Date.now().toLong()))
    customerId = WALK_IN
    render()
    val what = if (methodId == UNPAID) "Unpaid: ${formatMoney(current.total)}, ${shop.customers.getValue(from).name}"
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
        if (shop.items.isEmpty()) el("p", "empty", "No items yet. Tap + to add your menu.")
        itemRows(shop.activeItems, { formatMoney(it.price) }, ::editItem)
        val hidden = shop.items.values.filter { it.disabled }
        if (hidden.isNotEmpty()) {
            el("h2", text = "Hidden")
            el("div", "list") { for (i in hidden) button(i.name, "item") { editItem(i) } }
        }
    }
}

private fun priceText(m: Money) = formatMoney(m).removePrefix("K")

private fun price(input: HTMLInputElement, what: String): Money =
    requireNotNull(parseMoney(input.value)) { "Enter the $what, like 25 or 25.50" }

private fun count(text: String): Int =
    requireNotNull(text.trim().toIntOrNull()?.takeIf { it >= 0 }) { "Enter the quantity as a whole number" }

private fun editItem(item: Item?): Unit = sheet(item?.name ?: "New item") { close ->
    var image = item?.image ?: ""
    val name = field("Item name", item?.name ?: "", hint = "Coke 500ml, Chicken & Chips")
    val price = field("Selling price", item?.let { priceText(it.price) } ?: "", "decimal")
    val category = field("Category", item?.group ?: group ?: "", hint = "Drinks, Food")
    el("div", "pills wrap") {
        for (g in (shop.groups + listOf("Drinks", "Food")).distinct()) button(g) { category.value = g }
    }
    val uom = field("Unit", item?.uom ?: "Nos")
    val opening = if (item == null) field("Opening stock (optional)", mode = "numeric", hint = "How many you have now") else null
    val order = if (item == null) field("Order price (needed with opening stock)", mode = "decimal", hint = "What one costs you") else null
    val code = field("Item code (same as the name)", item?.code ?: "")
    code.disabled = true
    if (item == null) name.oninput = { code.value = name.value.trim() }
    el("label", "field") {
        el("span", text = "Image")
        val preview = el("img", "preview") { hidden = image.isEmpty(); if (image.isNotEmpty()) setAttribute("src", image) }
        val file = el("input") as HTMLInputElement
        file.type = "file"
        file.accept = "image/*"
        file.onchange = {
            file.files?.get(0)?.let { f -> act { image = thumbnail(f); preview.setAttribute("src", image); preview.hidden = false } }
        }
    }
    suspend fun store(hide: Boolean = false) {
        val next = shop.saveItem(Item(item?.code ?: "", name.value, category.value, uom.value, price(price, "selling price"), image, hide))
        val qty = opening?.value?.trim().orEmpty()
        save(if (qty.isEmpty()) next else next.setOpening(name.value.trim(), count(qty), price(order!!, "order price"), price(price, "selling price"), stamp()))
        group = category.value.trim()
    }
    submit("Save") { store(); close(); render() }
    if (item == null) button("Save and add another", "pill wide") { act { store(); render(); editItem(null) } }
    else button(if (item.disabled) "Show in menu" else "Hide from menu", "link wide") { act { store(!item.disabled); close(); render() } }
    if (item == null) name.focus()
}

private fun left(balance: Int) = if (balance < 0) "$balance in stock" else "$balance left"

private fun stock() {
    header("Opening stock")
    page("stock") {
        if (shop.activeItems.isEmpty()) el("p", "empty", "Add items first, then count them here.")
        val lines = shop.stock().associateBy { it.item.code }
        itemRows(shop.activeItems, { left(lines.getValue(it.code).balance) }) { item ->
            sheet(item.name) { close ->
                val last = shop.lastOpening(item.code)
                el("p", "note", "Count what you have now. Selling starts from this number.")
                val qty = field("Quantity (${item.uom})", mode = "numeric")
                val order = field("Order price", last?.let { priceText(it.orderPrice) } ?: "", "decimal")
                val selling = field("Selling price", priceText(item.price), "decimal")
                submit("Save") {
                    save(shop.setOpening(item.code, count(qty.value), price(order, "order price"), price(selling, "selling price"), stamp()))
                    close()
                    render()
                }
                qty.focus()
            }
        }
    }
}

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
        if (isToday && shop.needsBackup(lastBackup, today)) el("div", "row remind") {
            el("span", text = "Earlier sales are not in a backup yet.")
            button("Save backup", "pill") { act { backup() } }
        }
        val paid = shop.paidSince(day, startOfDay(day, 1))
        val open = shop.openSales
        val unpaid = shop.unpaidSales
        el("div", "cards") {
            el("div") { el("small", text = if (isToday) "Paid today" else "Paid"); el("strong", text = formatMoney(paid.sumOf { it.total })); el("small", text = sales(paid.size)) }
            if (!isToday) return@el
            el("div") { el("small", text = "Unpaid"); el("strong", text = formatMoney(unpaid.sumOf { it.total })); el("small", text = sales(unpaid.size)) }
            el("div") { el("small", text = "Still open"); el("strong", text = formatMoney(open.sumOf { it.total })); el("small", text = sales(open.size)) }
        }
        if (paid.isNotEmpty()) {
            el("h2", text = "Paid by")
            el("div", "list") {
                for ((label, sum) in shop.paidByMethod(paid)) el("div", "item") {
                    el("span", "name", label)
                    el("span", "amount", formatMoney(sum))
                }
            }
        }
        if (isToday && unpaid.isNotEmpty()) {
            el("h2", text = "Unpaid")
            el("div", "list") {
                for (s in unpaid) saleRow(s, localDateTime(s.closedAt!!).first) { settle(s) }
            }
            el("p", "note", "Tap a sale when the money comes in.")
        }
        if (isToday) {
            el("h2", text = "Stock")
            el("table") {
                el("tr") { for (h in listOf("Item", "Opening", "Sold", "Balance")) el("th", text = h) }
                for (line in shop.stock()) el("tr") {
                    el("td", text = line.item.name)
                    el("td", text = "${line.opening}")
                    el("td", text = "${line.sold}")
                    el("td", text = "${line.balance}")
                }
            }
            el("p", "note", "Sold counts from the last opening stock and includes open sales. Items you have not counted start at 0.")
        }
        if (paid.isNotEmpty()) {
            el("h2", text = if (isToday) "Sales today" else "Sales")
            el("div", "list") {
                for (s in paid) saleRow(s, localDateTime(s.paidAt!!).second.take(5) + " · " + shop.methodLabel(s)) { saleDetails(s) }
            }
            el("p", "note", "Tap a sale to correct it or send a receipt.")
        }
    }
}

private fun Element.saleRow(s: Sale, note: String, action: () -> Unit) = button("", "item", action = action).apply {
    el("span", "name") {
        el("b", text = shop.customers[s.customerId]?.name ?: "")
        el("small", text = note + " · " + s.lines.joinToString { "${it.qty} ${it.name}" })
    }
    el("span", "amount", formatMoney(s.total))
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
    el("div", "row total") { el("span", text = "Total"); el("strong", text = formatMoney(sale.total)) }
    button("Send receipt", "pill strong wide") {
        act { saveFile("receipt-$date-${time.take(5).replace(":", "h")}.pdf", "application/pdf", receipt(shop, sale, ::localDateTime)) }
    }
    button("Change payment method", "pill wide") {
        askMethod(sale, null, "What should it be?") { m, _ -> act { save(shop.changeMethod(sale.id, m.id)); render(); toast("Changed to ${m.label}") } }
    }
    button("Open the sale again", "link wide") {
        act { save(shop.reopen(sale.id)); close(); customerId = sale.customerId; tab = Tab.Sell; render() }
    }
}

private fun more() {
    header("More") { button("Lock", "pill") { document.querySelector(".toast")?.remove(); user = null; if (updateReady) reload() else render() } }
    page("more") {
        if (updateReady) el("div", "row remind") {
            el("span", text = "A new version is ready.")
            button("Open it", "pill") { reload() }
        }
        el("h2", text = "Payment methods")
        el("div", "list") {
            for (m in shop.methods.values.sortedWith(compareBy({ it.disabled }, { it.type }, { it.label }))) methodRow(m) { editMethod(m) {} }.apply {
                if (m.disabled) el("span", "note", "Not in use")
            }
        }
        button("Add payment method") { editMethod(null) {} }
        el("h2", text = "Users")
        el("div", "list") { for (u in users) button("", "item") { editUser(u) }.apply { el("b", text = u.name) } }
        el("p", "note", "Forgot a PIN? Another user can set a new one here, so add a second user.")
        button("Add user") {
            sheet("New user") { close ->
                val name = field("Name")
                val pin = newPin("4-digit PIN")
                submit("Save") { addUser(name.value, pin.value); close(); render() }
                name.focus()
            }
        }
        el("h2", text = "Backup")
        el("p", "note", "Everything is kept on this phone only. Save a backup at the end of each day.")
        el("p", "note", if (lastBackup == 0L) "No backup saved yet." else localDateTime(lastBackup).let { (date, time) -> "Last backup: $date ${time.take(5)}" })
        el("div", "pills wrap") {
            button("Save backup") { act { backup() } }
            restoreButton("pill")
        }
        if (inIphoneBrowser) el("p", "note", "The Home Screen app starts empty, because an iPhone keeps it apart from Safari. To move there, save a backup here and restore it there.")
        el("p", "note version", "Mii POS $APP_VERSION")
    }
}

/** Works at any time and with no internet. On a phone it opens the share sheet, where WhatsApp is one of the choices. */
private fun pdfReport() = sheet("Sales report") { close ->
    el("p", "note", "Makes a PDF you can keep or send on WhatsApp.")
    val today = startOfToday()
    val shown = reportDay
    val choices = listOf("Today" to today, "Last 7 days" to startOfDay(today, -6), "All sales" to 0L)
    for ((label, from) in if (shown == null) choices else listOf(dayName(shown) to shown) + choices) button(label, "pill wide") {
        act {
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
    val text = toJson(mapOf("app" to "Mii POS", "version" to 1, "erpnext" to erpnextDocs(shop, ::localDateTime), "tables" to SHOP_TABLES.zip(rows).toMap()))
    if (saveFile("mii-pos-${localDateTime(at).first}.json", "application/json", text)) {
        lastBackup = at
        render()
    }
}

/** Reads the file fully before asking, so a bad file can never replace good data. */
private suspend fun restore(text: String) {
    val next = try {
        val data = JSON.parse<dynamic>(text)
        shopFrom(SHOP_TABLES.map { t -> (data.tables[t] ?: arrayOf<Any>()).unsafeCast<Array<Array<Any?>>>().map { it.toList() } })
    } catch (e: Throwable) {
        throw IllegalArgumentException("That file is not a Mii POS backup")
    }
    sheet("Replace everything?") { close ->
        el("p", text = "This phone's ${shop.items.size} items and ${shop.sales.size} sales will be replaced by ${next.items.size} items and ${next.sales.size} sales from the backup.")
        submit("Replace") { save(next); customerId = WALK_IN; close(); render(); toast("Backup restored") }
    }
}
