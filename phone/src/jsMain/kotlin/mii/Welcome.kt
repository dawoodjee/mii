package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.*
import org.w3c.files.get
import kotlin.js.Date
import kotlin.js.Promise

/** The pages before the till of a device that is new to Mii. */
private enum class Step { START, SCAN, CODE, SHOP, OWNER, BACK, RECOVER, FILE }

private var step = Step.START
private var shopName = ""
private var retail = true
private var money: String? = null
/** The file that waits for a yes. */
private var found: Backup? = null
private var cameBack = false
private var recovered = false
/** The code that is on the screen, for the device it was made for: each new one ends the one before. */
private var made: Pair<String, String>? = null
/** Whether this device was set up just now, and still has to be told that it is ready. */
internal var justSetUp = false

private val root get() = document.getElementById("app") as HTMLElement
private val thisDevice get() = if (Browser.mustShare) "computer" else "phone"
private fun count(n: Int, what: String) = if (n == 1) "1 $what" else "$n ${what}s"
private val hasData get() = shop.items.isNotEmpty() || shop.sales.isNotEmpty()

private fun go(to: Step) { step = to; render() }

private fun Element.svg(box: String, build: Element.() -> Unit) {
    val picture = document.createElementNS("http://www.w3.org/2000/svg", "svg")
    picture.setAttribute("viewBox", box)
    picture.build()
    appendChild(picture)
}

private fun Element.path(d: String) = document.createElementNS("http://www.w3.org/2000/svg", "path").let { it.setAttribute("d", d); appendChild(it); Unit }

private fun Element.card(title: String, about: String, drawing: String, action: () -> Unit) = button("", "card") { action() }.apply {
    el("span", "sign") { setAttribute("aria-hidden", "true"); svg("0 0 24 24") { path(drawing) } }
    el("span", "name") { el("b", text = title); el("small", text = about) }
    el("span", "go", "›") { setAttribute("aria-hidden", "true") }
}

/** One page, with its small heading above the large one. */
private fun setupPage(over: String, title: String, back: Step? = null, build: HTMLElement.() -> Unit) {
    val page = root.el("main", "setup")
    page.el("div", "bar") {
        if (back == null) { el("img") { setAttribute("src", "/pos/mii-moss-192.png"); setAttribute("alt", "") }; el("b", text = "Mii POS") }
        else { button("‹ Back", "link") { go(back) }; el("span", "note", "Mii POS") }
    }
    page.el("p", "over", over)
    page.el("h1", text = title)
    page.build()
}

private fun HTMLElement.form(text: String, action: suspend () -> Unit, build: HTMLElement.() -> Unit) = el("form", "stack") {
    onsubmit = { it.preventDefault() }
    build()
    lateinit var send: HTMLButtonElement
    // A second tap while the server is still at work would register a second shop.
    send = submit(text) { send.disabled = true; try { action() } finally { send.disabled = false } } as HTMLButtonElement
}

private fun Element.choose(label: String, options: List<Pair<String, String>>, now: String): HTMLSelectElement {
    lateinit var list: HTMLSelectElement
    el("label", "field") {
        el("span", text = label)
        list = el("select") as HTMLSelectElement
        for ((value, name) in options) list.el("option", text = name) { setAttribute("value", value) }
        list.value = now
    }
    return list
}

/** What keeps the till closed, if anything. Returns false when it may open. */
internal fun setupPages(): Boolean {
    if (hasMoved) { moved(); return true }
    when (till.door) {
        Door.LOCKED, Door.OPEN -> if (till.door == Door.LOCKED || !justSetUp) return false else ready()
        Door.WELCOME -> if (place == Place.IPHONE) addToHomeScreen() else if (belongsElsewhere) getAndroidApp() else welcome()
        Door.PERSON -> person()
        Door.CODE -> recoveryPage()
        Door.SYNC -> syncing()
    }
    return true
}

/** Someone scanned an invitation with the phone's own camera, which opened this page. */
internal fun answerInvitation() {
    val code = invitation ?: return
    if (belongsElsewhere && till.door == Door.WELCOME) return // it is part of what that page says
    if (till.door == Door.WELCOME) { step = Step.CODE; return }
    forgetInvitation()
    if (team != null) toast("This $thisDevice is already in ${team!!.shop}") else if (till.door == Door.OPEN) joinSharing(code)
}

private fun welcome(): Unit = when (step) {
    Step.START -> setupPage("WELCOME TO MII", "Which shop is this for?") {
        el("p", text = if (hasData) "What is on this $thisDevice stays: ${count(shop.items.size, "item")} and ${count(shop.sales.size, "sale")}. Connect it to a shop to go on selling."
        else "Set up this device once. Next time, you’ll go straight to your till.")
        card("Join a shop", "Scan a QR or enter a code", Sign.SCAN) { go(Step.SCAN) }
        card("Register a new shop", if (hasData) "Keep what is here, and sync it" else "Create a shop for your business", Sign.SHOP) { go(Step.SHOP) }
        if (hasData) el("div", "foot") { button("Save a backup first", "link") { act { backup() } } }
        else el("div", "foot") { button("Restore a shop or backup", "link") { go(Step.BACK) } }
    }
    Step.SCAN -> setupPage("EXISTING SHOP", "Scan to join", Step.START) {
        el("p") { append("On the shop’s other device, choose "); el("b", text = "More → Add a phone"); append(". Point your camera at the QR code.") }
        camera { text ->
            val code = try { inviteIn(text, window.location.origin) } catch (e: IllegalArgumentException) { toast(e.message!!); null }
            if (code != null) join(code) else if (toastIsGone()) toast("That is not an invitation to a shop")
            code == null
        }
        button("Enter 8-digit code instead", "link") { go(Step.CODE) }
        button("Register a new shop", "pill") { go(Step.SHOP) }
    }
    Step.CODE -> setupPage("EXISTING SHOP", "Enter invite code", Step.SCAN) {
        el("p", text = "Use the code below the QR on the other device.")
        lateinit var code: HTMLInputElement
        form("Continue", {
            require(code.value.count { it.isDigit() } == 8) { "Enter the 8 digits" }
            enter(code.value)
        }) {
            code = field("Invite code", invitation?.chunked(4)?.joinToString(" ") ?: "", "numeric", "1234 5678")
            code.className = "digits"
            el("p", "note", "One use · Expires in 10 minutes")
            added()
        }
        if (invitation == null) code.focus()
    }
    Step.SHOP -> setupPage("NEW SHOP", if (cameBack) "Name your shop" else "Register your shop", Step.START) {
        lateinit var name: HTMLInputElement
        lateinit var kind: HTMLSelectElement
        var unit: HTMLSelectElement? = null
        form(if (users.isEmpty()) "Continue" else "Register shop", {
            shopName = name.value.trim()
            require(shopName.isNotEmpty()) { "Enter the shop's name" }
            retail = kind.value == "retail"
            money = unit?.value ?: currency
            if (users.isEmpty()) go(Step.OWNER) else { register("", ""); render() }
        }) {
            name = field("Shop name", shopName, hint = "e.g. Mango Market")
            kind = choose("Business type", listOf("retail" to "Retail", "restaurant" to "Restaurant"), if (retail) "retail" else "restaurant")
            // Amounts are bare numbers, so what was sold already stays in its currency.
            if (shop.sales.isEmpty()) unit = choose("Currency", CURRENCIES.map { it.code to "${it.name} (${it.code})" }, money ?: currency)
            el("p", "note", if (hasData) "The ${count(shop.items.size, "item")} and ${count(shop.sales.size, "sale")} that are here sync to Mii." else "Items and sales sync to Mii. You can sell offline after setup.")
        }
    }
    Step.OWNER -> setupPage("OWNER SETUP", "Set up your till", Step.SHOP) { who("Register shop") { name, pin -> register(name, pin) } }
    Step.BACK -> setupPage("RETURNING TO MII", "Bring your shop back", Step.START) {
        el("p", text = "Choose how you saved your shop.")
        card("Recovery code", "For a shop synced with Mii", Sign.KEY) { go(Step.RECOVER) }
        card("Restore a backup", "Choose a Mii JSON file", Sign.FILE) { pickBackup { found = it; go(Step.FILE) } }
    }
    Step.RECOVER -> setupPage("RETURNING TO MII", "Recover your shop", Step.BACK) {
        lateinit var code: HTMLInputElement
        form("Continue", {
            require(code.value.count { it.isLetterOrDigit() } == 16) { "Enter the 16 letters and digits" }
            enter(code.value)
            recovered = true
            render()
        }) {
            code = field("Private recovery code", hint = "Enter your saved code")
            code.setAttribute("autocapitalize", "characters")
            el("p", "note", "It brings back everything that was synced.")
        }
        code.focus()
    }
    Step.FILE -> setupPage("RETURNING TO MII", "Restore a backup", Step.BACK) {
        val backup = found ?: return@setupPage
        el("p", text = "Check the shop totals before restoring.")
        el("div", "notice") { for (line in backup.about { localDateTime(it).first }) el("div", text = line) }
        form("Restore", {
            check(!hasData) { "There are sales here already" } // nothing is ever replaced on this page
            till.restore(backup)
            found = null
            cameBack = true
            step = Step.SHOP
            render()
        }) { if (Browser.mustShare) el("p", "note", "Next, name the shop, so that it syncs to Mii.") }
    }
}

/** What an existing device brings along. */
private fun Element.added() {
    if (hasData) el("p", "note", "The ${count(shop.items.size, "item")} and ${count(shop.sales.size, "sale")} that are here are added to the shop. Count your stock again after joining.")
}

private suspend fun enter(code: String) {
    till.joinSharing(code, Browser.name ?: "Computer")
    joined()
}

private fun joined() {
    forgetInvitation()
    justSetUp = true
    step = Step.START
    render()
}

/** Joins with what the camera saw. When that does not work, it is ready for another try. */
private fun join(code: String) = launch({ e -> render(); toast(e.message ?: "That did not work") }) { Browser.inTurn { enter(code) } }

private suspend fun register(name: String, pin: String) {
    till.register(shopName, retail, money ?: currency, name, pin)
    cameBack = false
    joined()
}

private fun Element.who(text: String, action: suspend (String, String) -> Unit) {
    lateinit var name: HTMLInputElement
    var pin: () -> String = { "" }
    (this as HTMLElement).form(text, { action(name.value, pin()) }) {
        name = field("Your name", hint = "e.g. Alex")
        pin = pinKeys("Choose a 4-digit PIN")
        el("p", "note", "Use this PIN to unlock your till on this device.")
    }
}

/** The shop is known, and nobody sells in it on this device yet. */
private fun person() {
    val shared = team
    suspend fun enter(name: String, pin: String) { till.addFirstUser(name, pin); render() }
    if (shared != null && justSetUp) return setupPage(if (recovered) "SHOP FOUND" else if (till.setup.needsCode) "OWNER SETUP" else "INVITE ACCEPTED", shared.shop) {
        who(if (recovered || till.setup.needsCode) "Open my till" else "Join shop") { name, pin -> enter(name, pin) }
    }
    // A backup was restored, the users were removed on the server, or Mii was closed in the middle of this.
    setupPage(if (cameBack) "YOUR SHOP IS BACK" else "WELCOME TO MII", shared?.shop ?: "Set up your till") {
        el("p", text = if (hasData) "Your items and sales are here. Add yourself." else "Add yourself to start selling.")
        who("Start") { name, pin -> enter(name, pin) }
    }
}

private fun recoveryPage() = setupPage("SHOP REGISTERED", "Save your recovery code") {
    val team = team ?: return@setupPage
    el("p", text = "You’ll need it if you lose your phone. Keep it private.")
    val place = el("p", "notice code long", "…")
    val again = button("Try again", "pill") { render() }.also { it.hidden = true }
    val send = button("Send it to myself", "pill") {
        made?.let { (_, code) -> act { sendText("mii-recovery-code.txt", "Recovery code of ${team.shop} for Mii POS (${window.location.host}/pos): $code") } }
    }
    val kept = el("div", "foot").button("I’ve saved my code", "pill strong wide") { act { till.codeKept(); made = null; render() } } as HTMLButtonElement
    fun show(code: String) { place.textContent = code; kept.disabled = false; send.hidden = false }
    kept.disabled = true
    send.hidden = true
    made?.takeIf { it.first == team.token }?.let { return@setupPage show(it.second) }
    launch({ e -> place.textContent = e.message ?: "That did not work"; again.hidden = false }) {
        val code = server.recoveryCode(team).chunked(4).joinToString(" ")
        made = team.token to code
        // The page may have been drawn again while the server was at work.
        if (place.isConnected) show(code) else render()
    }
}

private fun syncing() = setupPage("ALMOST READY", "Getting your shop") {
    val say = el("p") { setAttribute("role", "status") }
    val again = button("Try again", "pill strong") { sharer.soon(0) }
    onStatus = {
        say.textContent = sharer.problem?.let { "$it Your shop has to sync once before you can sell here. After that it also works offline." } ?: "Syncing ${team?.shop ?: ""}. This happens once."
        again.hidden = sharer.problem == null
    }
    onStatus()
}

private fun ready() = setupPage("READY TO SELL", "Your till is ready") {
    val n = unsyncedSales(shop, sync)
    el("p", "notice", if (n == 0) "✓ All sales synced" else "${count(n, "sale")} still to sync")
    el("p", text = "Open Sell to take your first order. Invite another device from More.")
    if (Browser.mustShare) {
        el("p", "note", "It works in this browser as it is, also without internet.")
        if (isProtected == false) el("p", "note", STORAGE_NOTE)
        if (installer != null) button("Install on this computer (optional)", "pill") { install(); render() }
    }
    el("div", "foot").button("Start selling", "pill strong wide") { justSetUp = false; render() }
}

internal const val STORAGE_NOTE = "This browser may clear old data when the computer runs out of room. Sales that are synced are safe."

/** Kept, because Safari forgets a field that is not on the page before the file is chosen. */
private var picker: HTMLInputElement? = null

internal fun pickBackup(then: (Backup) -> Unit) {
    val file = document.createElement("input") as HTMLInputElement
    picker = file
    file.type = "file"
    file.accept = ".json,application/json"
    file.onchange = { file.files?.get(0)?.let { f -> act { then(till.readBackup((f.asDynamic().text() as Promise<String>).await())) } } }
    file.click()
}

// Where Mii does not sell

private fun Element.steps(vararg lines: List<Pair<String, Boolean>>) = el("ol", "steps") {
    for (line in lines) el("li") { el("span") { for ((text, strong) in line) if (strong) el("b", text = text) else append(text) } }
}

private fun Element.homeScreenSteps() {
    steps(
        listOf("Tap " to false, "Share" to true, " in Safari." to false),
        listOf("Choose " to false, "Add to Home Screen" to true, "." to false),
        listOf("Tap " to false, "Add" to true, ", then open the Mii icon." to false),
    )
}

private fun addToHomeScreen() = setupPage("MII ON ${if (isIpad) "IPAD" else "IPHONE"}", "Put Mii on your Home Screen") {
    el("p", text = "Set it up once in Safari. Then open Mii from its icon to start selling.")
    homeScreenSteps()
    if (invitation != null) el("p", "notice", "Invited to a shop? Open Mii from its icon, choose Join a shop, and scan the QR code again.")
    val help = el("div", "notice") {
        hidden = true
        el("div", text = "Open this page in Safari. Look under More or View More in the Share menu.")
        button("Copy the link", "link") { copy("${window.location.host}/pos", "Link copied") }
    }
    button("Can’t find the option?", "link") { help.hidden = !help.hidden }
}

private fun getAndroidApp() = setupPage("MII ON ANDROID", "Your till, on Android") {
    el("p", text = "Mii for Android is an app. Take payments, track stock and keep selling offline.")
    el("a", "pill strong", "Download Mii for Android") { setAttribute("href", ANDROID_APP) }
    el("a", "link", if (invitation == null) "Already installed? Open Mii ↗" else "Already installed? Open Mii and join ↗") { setAttribute("href", androidLink(invitation)) }
}

internal fun copy(text: String, said: String) =
    launch({ toast(text) }) { (window.navigator.asDynamic().clipboard.writeText(text) as Promise<Any?>).await(); toast(said) }

// From a browser to the app

/** Set once the app has everything, so that nobody goes on selling in the browser by mistake. Nothing is deleted here. */
private var hasMoved: Boolean
    get() = belongsElsewhere && window.localStorage.getItem("mii-moved") == "1"
    set(yes) = if (yes) window.localStorage.setItem("mii-moved", "1") else window.localStorage.removeItem("mii-moved")

private fun moved() = setupPage("MOVED", "Your shop is in the app") {
    val n = waiting(shop, sync).size
    if (place == Place.ANDROID) {
        el("p", text = "Sell in Mii for Android from now on.")
        el("a", "pill strong", "Open Mii") { setAttribute("href", androidLink()) }
        el("a", "link", "Download it again") { setAttribute("href", ANDROID_APP) }
    } else el("p", text = "Open Mii from its icon on your Home Screen from now on.")
    el("p", "note", if (n == 0) "What you sold here is still here too." else "${count(n, "change")} still to sync. Keep this page open.")
    el("div", "foot") {
        button("Save a backup", "link") { act { backup() } }
        button("Sell here again", "link") { hasMoved = false; render() }
    }
}

/** Once a day after signing in, before anything is in progress. */
internal fun offerMove() {
    val today = localDateTime(Date.now().toLong()).first
    if (window.navigator.onLine != true || window.localStorage.getItem("mii-move") == today) return
    window.localStorage.setItem("mii-move", today)
    move("Not today")
}

/** Copies the shop to the server, waits until all of it is there, and only then lets the app in and closes this till. */
internal fun move(later: String? = null): Unit = sheet(if (place == Place.ANDROID) "Mii is an app now" else "Move Mii to your Home Screen") { close ->
    el("p", text = if (place == Place.ANDROID) "Move your shop from this browser to Mii for Android. Your sales go along, and you can sell here until you have moved."
    else "Mii belongs on your Home Screen, where Safari does not clear it. Your sales go along, and you can sell here until you have moved.")
    val shared = team
    if (shared == null) {
        el("p", "note", "First your ${count(shop.items.size, "item")} and ${count(shop.sales.size, "sale")} are copied to ${window.location.host}.")
        val name = field("Shop name")
        submit("Copy my shop") { till.startSharing(name.value, Browser.name ?: "Phone"); close(); render(); move(later) }
        button("Save a backup file instead", "link wide") { act { backup() } }
        if (later != null) button(later, "link wide") { close() }
        return@sheet
    }
    val status = el("p", "notice") { setAttribute("role", "status") }
    val next = el("div", "stack")
    if (later != null) button(later, "link wide") { close() }
    launch({ e -> status.textContent = e.message ?: "That did not work" }) {
        suspend fun pause(ms: Int) = Promise<Unit> { done, _ -> window.setTimeout({ done(Unit) }, ms) }.await()
        fun left(): String? = when {
            heldSales(shop) > 0 -> "A walk-in sale is still open, and it is only here. Take the payment or give it a name first."
            waiting(shop, sync).isNotEmpty() -> "${count(waiting(shop, sync).size, "change")} still to sync. ${sharer.problem ?: ""}".trim()
            till.mails.isNotEmpty() -> "A receipt is still on its way."
            sharer.lastDone == 0L -> sharer.problem ?: "Checking."
            else -> null
        }
        sharer.soon(0)
        while (left() != null) { if (!status.isConnected) return@launch; status.textContent = left(); pause(500) }
        status.textContent = "✓ All sales synced"
        val before = server.teamPhones(shared).map { it.id }.toSet()
        val code = server.inviteCode(shared)
        if (!status.isConnected) return@launch
        if (place == Place.ANDROID) {
            next.el("a", "pill strong", "1. Download Mii for Android") { setAttribute("href", ANDROID_APP) }
            next.el("a", "pill", "2. Open it and join") { setAttribute("href", androidLink(code)) }
            next.el("p", "note", "Or open Mii yourself, choose Join a shop, and enter this code.")
        } else {
            next.homeScreenSteps()
            next.el("p", "note", "There, choose Join a shop and enter this code.")
        }
        next.el("p", "code", code.chunked(4).joinToString(" "))
        next.button("Copy the code", "pill") { copy(code, "Code copied") }
        next.el("p", "note", "Works once, for 10 minutes. This page closes its till when the app has joined.")
        while (status.isConnected) {
            pause(3000)
            val there = try { server.teamPhones(shared).any { it.id !in before } } catch (e: Refused) { false }
            // Something may have been sold here in the meantime.
            if (there && status.isConnected && left() == null) { hasMoved = true; close(); render(); return@launch }
            if (there) status.textContent = left() ?: ""
        }
    }
}

// How safe the sales are

/** What the page that is open wants to hear when sharing gets on, or doesn't. */
internal var onStatus: () -> Unit = {}

/** A quiet line on a computer, which is always there, so that nothing moves when it changes. */
internal fun HTMLElement.safetyLine() {
    if (!Browser.mustShare) return
    el("div", "safety") {
        val line = this
        fun show() {
            line.textContent = ""
            val n = unsyncedSales(shop, sync)
            when {
                team == null -> { line.el("span", text = "Sales are only in this browser."); line.button("Connect your shop", "quiet") { startSharing() } }
                n > 0 && sharer.problem != null -> line.el("span", "warn", "${count(n, "sale")} not synced. ${sharer.problem}")
                n > 0 -> line.el("span", text = "Syncing ${count(n, "sale")}…")
                sharer.problem != null -> line.el("span", text = "All sales synced. ${sharer.problem}")
                sharer.lastDone == 0L -> line.el("span", text = "Connecting…")
                else -> line.el("span", text = "All sales synced")
            }
            if (isFull) line.button("Storage is almost full", "quiet warn") { aboutStorage() }
            else if (isProtected == false) line.button("Storage not protected", "quiet") { aboutStorage() }
        }
        show()
        showSafety = { if (line.isConnected) show() }
    }
}

internal var showSafety: () -> Unit = {}

private fun aboutStorage() = sheet("Storage on this computer") { close ->
    if (isFull) el("p", text = "There is hardly any room left for Mii in this browser. Make room on this computer, or new sales can't be stored.")
    el("p", text = STORAGE_NOTE)
    val n = unsyncedSales(shop, sync)
    el("p", "notice", if (team == null) "Your shop is not connected, so its sales are only here." else if (n == 0) "✓ All sales synced" else "${count(n, "sale")} not synced yet. Keep Mii open with the internet on.")
    submit("Ask the browser to protect it") {
        checkStorage()
        close()
        showSafety()
        toast(if (isProtected == true) "Storage is protected" else "Not yet. Browsers allow it once Mii is installed or used more.")
    }
    if (installer != null) button("Install on this computer", "pill wide") { install(); close() }
    button("Save a backup", "link wide") { act { backup() } }
}

/** An invitation as a picture. It is always black on white, which cameras read best. */
internal fun Element.qr(text: String, label: String) = el("div", "qr") {
    setAttribute("role", "img")
    setAttribute("aria-label", label)
    val code = qrOf(text)
    val size = code.size + 8
    svg("0 0 $size $size") { path(code.runs().joinToString("") { (x, y, n) -> "M${x + 4} ${y + 4}h${n}v1h-${n}z" }) }
}
