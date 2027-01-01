@file:OptIn(ExperimentalComposeUiApi::class)

package mii

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.floor
import kotlin.io.encoding.Base64
import org.jetbrains.compose.resources.decodeToImageBitmap

/** The pages before the till of a phone that is new to Mii, the same as in the web app's Welcome.kt. */
internal enum class Step { START, SCAN, CODE, SHOP, OWNER, BACK, RECOVER, FILE }

/** What was entered so far. It stays when the phone is turned, and when Android closes the window. */
internal class SetupState {
    var step by mutableStateOf(Step.START)
    var shopName = ""
    var retail by mutableStateOf(true)
    var currency by mutableStateOf<String?>(null)
    /** The file that waits for a yes. */
    var found by mutableStateOf<Backup?>(null)
    var cameBack by mutableStateOf(false)
    var recovered by mutableStateOf(false)
    /** The recovery code, with the phone it was made for: each new one ends the one before. */
    var made by mutableStateOf<Pair<String, String>?>(null)
    /** Whether a shop was joined or registered just now, and the phone still has to say that it is ready. */
    var justDone by mutableStateOf(false)
    /** The code of a link that opened the app. */
    var invitation by mutableStateOf<String?>(null)
}

private val App.hasData get() = shop.items.isNotEmpty() || shop.sales.isNotEmpty()
private val App.here get() = "${count(shop.items.size, "item")} and ${count(shop.sales.size, "sale")}"

/** The code of the shop's invitation in what the camera saw, or null after saying what is wrong with it. */
internal fun App.invitationIn(seen: String): String? = try {
    inviteIn(seen, SERVER).also { if (it == null && toast == null) say("That is not an invitation to a shop") }
} catch (e: IllegalArgumentException) {
    say(e.message!!)
    null
}

@Composable
internal fun SetupPages(app: App) {
    val setup = app.setup
    when (app.door) {
        Door.WELCOME -> key(setup.step) { Welcome(app, setup) }
        Door.PERSON -> Person(app, setup)
        Door.CODE -> KeepCode(app, setup)
        Door.SYNC -> Syncing(app)
        Door.OPEN, Door.LOCKED -> Ready(app, setup)
    }
}

/** One page, with its small heading above the large one, and [foot] at the bottom where there is room. */
@Composable
private fun SetupPage(app: App, over: String, title: String, back: Step? = null, foot: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(back != null && app.sheet == null) { app.setup.step = back!! }
    Column(Modifier.fillMaxSize().imePadding().windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom)), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.weight(1f).widthIn(max = 440.dp)) {
            val height = maxHeight
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = height).padding(horizontal = 22.dp, vertical = 12.dp), Arrangement.SpaceBetween) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                        if (back == null) {
                            Image(remember { Base64.decode(LOGO).decodeToImageBitmap() }, null, Modifier.width(44.dp))
                            Say("Mii POS", bold = true)
                        } else {
                            Link("‹ Back", Modifier.offset(x = (-8).dp)) { app.clearToast(); app.setup.step = back }
                            Note("Mii POS", Modifier.weight(1f).wrapContentWidth(Alignment.End))
                        }
                    }
                    Say(over, Modifier.padding(top = 8.dp), 12.sp, Moss.strong, bold = true)
                    Heading(title, size = 28.sp)
                    content()
                }
                Column(Modifier.fillMaxWidth().padding(top = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally, foot)
            }
        }
        Message(app, app.toast.takeIf { app.sheet == null })
    }
}

@Composable
private fun Card(title: String, about: String, sign: String, first: Boolean = false, action: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (first) Color(0xFFE7F3DC) else Color.White).border(1.dp, if (first) Color(0xFFC8DFBB) else Moss.line, shape)
            .clickable(role = Role.Button, onClick = action).padding(horizontal = 13.dp, vertical = 16.dp),
        Arrangement.spacedBy(12.dp), Alignment.CenterVertically,
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFFF4F9EF)), Alignment.Center) {
            val path = remember(sign) { PathParser().parsePathString(sign).toPath() }
            Canvas(Modifier.size(22.dp)) { scale(size.width / 24, Offset.Zero) { drawPath(path, Moss.strong, style = Stroke(1.7f, cap = StrokeCap.Round, join = StrokeJoin.Round)) } }
        }
        Column(Modifier.weight(1f)) { Say(title, bold = true); Note(about) }
        Say("›", Modifier.clearAndSetSemantics {}, 22.sp)
    }
}

@Composable
private fun Notice(vararg lines: String) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Moss.faint).padding(14.dp)) { for (line in lines) Say(line) }

@Composable
private fun Quiet(text: String) = Say(text, color = Moss.quiet)

/** An invitation as a picture, always black on white, which cameras read best. */
@Composable
internal fun QrPicture(text: String, label: String, modifier: Modifier) {
    val code = remember(text) { qrOf(text) }
    val runs = remember(code) { code.runs() }
    Canvas(modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).semantics { contentDescription = label; role = Role.Image }) {
        val one = floor(size.minDimension / (code.size + 8)) // whole dots, so that no thin lines show between them
        val edge = floor((size.minDimension - one * code.size) / 2)
        for ((x, y, n) in runs) drawRect(Color.Black, Offset(edge + x * one, edge + y * one), Size(n * one, one))
    }
}

@Composable
private fun Welcome(app: App, setup: SetupState): Unit = when (setup.step) {
    Step.START -> SetupPage(app, "WELCOME TO MII", "Which shop is this for?", foot = {
        if (app.hasData) Link("Save a backup first") { app.backup() } else Link("Restore a shop or backup") { setup.step = Step.BACK }
    }) {
        Quiet(if (app.hasData) "What is on this phone stays: ${app.here}. Connect it to a shop to go on selling." else "Set up this device once. Next time, you’ll go straight to your till.")
        Card("Join a shop", "Scan a QR or enter a code", Sign.SCAN, first = true) { setup.step = Step.SCAN }
        Card("Register a new shop", if (app.hasData) "Keep what is here, and sync it" else "Create a shop for your business", Sign.SHOP) { setup.step = Step.SHOP }
    }
    Step.SCAN -> SetupPage(app, "EXISTING SHOP", "Scan to join", Step.START) {
        Quiet("On the shop’s other device, choose More → Add a phone. Point your camera at the QR code.")
        // One code joins once, however often the camera sees it.
        var joining by remember { mutableStateOf(false) }
        if (joining) Box(Modifier.fillMaxWidth().height(220.dp).clip(RoundedCornerShape(14.dp)).background(Moss.pill), Alignment.Center) { Say("Joining…") }
        else Viewfinder { seen ->
            val code = if (joining) null else app.invitationIn(seen)
            if (code != null) { joining = true; app.act { try { app.enter(code) } finally { joining = false } } }
        }
        Link("Enter 8-digit code instead", Modifier.fillMaxWidth()) { setup.step = Step.CODE }
        Pill("Register a new shop", Modifier.fillMaxWidth()) { setup.step = Step.SHOP }
    }
    Step.CODE -> SetupPage(app, "EXISTING SHOP", "Enter invite code", Step.SCAN) {
        val code = rememberTextFieldState(setup.invitation ?: "")
        Quiet("Use the code below the QR on the other device.")
        Field("Invite code", code, hint = "1234 5678", keyboard = KeyboardType.Number, last = true, focus = setup.invitation == null)
        Note("One use · Expires in 10 minutes")
        if (app.hasData) Note("The ${app.here} that are here are added to the shop. Count your stock again after joining.")
        Submit("Continue", app) {
            require(code.value.count { it.isDigit() } == 8) { "Enter the 8 digits" }
            app.enter(code.value)
        }
    }
    Step.SHOP -> SetupPage(app, "NEW SHOP", if (setup.cameBack) "Name your shop" else "Register your shop", Step.START) {
        val name = rememberTextFieldState(setup.shopName)
        val currency = setup.currency ?: app.rules.currency
        Field("Shop name", name, hint = "e.g. Mango Market", last = true)
        Note("Business type")
        Pills {
            Pill("Retail", on = setup.retail) { setup.retail = true }
            Pill("Restaurant", on = !setup.retail) { setup.retail = false }
        }
        // Amounts are bare numbers, so what was sold already stays in its currency.
        if (app.shop.sales.isEmpty()) {
            Note("Currency")
            Pill(CURRENCIES.firstOrNull { it.code == currency }?.let { "${it.name} (${it.code})" } ?: currency, label = "Currency: $currency") {
                setup.shopName = name.value
                app.show("Currency") { close -> Column { for (c in CURRENCIES) Choice(c.name, right = c.code) { setup.currency = c.code; close() } } }
            }
        }
        Note(if (app.hasData) "The ${app.here} that are here sync to Mii." else "Items and sales sync to Mii. You can sell offline after setup.")
        Submit(if (app.users.isEmpty()) "Continue" else "Register shop", app) {
            setup.shopName = name.value.trim()
            require(setup.shopName.isNotEmpty()) { "Enter the shop's name" }
            if (app.users.isEmpty()) setup.step = Step.OWNER else app.register("", "")
        }
    }
    Step.OWNER -> SetupPage(app, "OWNER SETUP", "Set up your till", Step.SHOP) { Who(app, "Register shop") { name, pin -> app.register(name, pin) } }
    Step.BACK -> SetupPage(app, "RETURNING TO MII", "Bring your shop back", Step.START) {
        val choose = filePicker { file -> app.act { setup.found = app.till.readBackup(file.decodeToString()); setup.step = Step.FILE } }
        Quiet("Choose how you saved your shop.")
        Card("Recovery code", "For a shop synced with Mii", Sign.KEY, first = true) { setup.step = Step.RECOVER }
        Card("Restore a backup", "Choose a Mii JSON file", Sign.FILE, action = choose)
    }
    Step.RECOVER -> SetupPage(app, "RETURNING TO MII", "Recover your shop", Step.BACK) {
        val code = rememberTextFieldState()
        Field("Private recovery code", code, hint = "Enter your saved code", last = true, focus = true)
        Note("It brings back everything that was synced.")
        Submit("Continue", app) {
            require(code.value.count { it.isLetterOrDigit() } == 16) { "Enter the 16 letters and digits" }
            app.enter(code.value)
            setup.recovered = true
        }
    }
    Step.FILE -> SetupPage(app, "RETURNING TO MII", "Restore a backup", Step.BACK) {
        val backup = setup.found
        if (backup != null) {
            Quiet("Check the shop totals before restoring.")
            Notice(*backup.about { app.phone.dateTime(it).first }.toTypedArray())
            Submit("Restore", app) {
                check(!app.hasData) { "There are sales here already" } // nothing is ever replaced on this page
                app.till.restore(backup)
                setup.found = null
                setup.cameBack = true
                setup.step = Step.START
            }
        }
    }
}

private suspend fun App.enter(code: String) {
    till.joinSharing(code, phoneName)
    joined()
}

private suspend fun App.register(name: String, pin: String) {
    till.register(setup.shopName, setup.retail, setup.currency ?: rules.currency, name, pin)
    setup.cameBack = false
    joined()
}

private fun App.joined() {
    setup.invitation = null
    setup.justDone = true
    setup.step = Step.START
}

@Composable
private fun Who(app: App, text: String, action: suspend (String, String) -> Unit) {
    val name = rememberTextFieldState()
    var pin by remember { mutableStateOf("") }
    Field("Your name", name, hint = "e.g. Alex", last = true)
    Note("Choose a 4-digit PIN")
    Keypad("Choose a 4-digit PIN", pin, small = true) { pin = it }
    Note("Use this PIN to unlock your till on this device.")
    Submit(text, app) { action(name.value, pin) }
}

/** The shop is known, and nobody sells in it on this phone yet. */
@Composable
private fun Person(app: App, setup: SetupState) {
    val shared = app.team
    val made = app.till.setup.needsCode
    if (shared != null && setup.justDone) return SetupPage(app, if (setup.recovered) "SHOP FOUND" else if (made) "OWNER SETUP" else "INVITE ACCEPTED", shared.shop) {
        Who(app, if (setup.recovered || made) "Open my till" else "Join shop") { name, pin -> app.till.addFirstUser(name, pin) }
    }
    // A backup was restored, the users were removed on the server, or Mii was closed in the middle of this.
    SetupPage(app, if (setup.cameBack) "YOUR SHOP IS BACK" else "WELCOME TO MII", shared?.shop ?: "Set up your till") {
        Quiet(if (app.hasData) "Your items and sales are here. Add yourself." else "Add yourself to start selling.")
        Who(app, "Start") { name, pin -> app.till.addFirstUser(name, pin) }
    }
}

@Composable
private fun KeepCode(app: App, setup: SetupState) {
    val team = app.team ?: return
    val code = setup.made?.takeIf { it.first == team.token }?.second
    var problem by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableStateOf(0) }
    LaunchedEffect(team, again) {
        if (setup.made?.first == team.token) return@LaunchedEffect
        problem = null
        tryTo({ problem = it }) { setup.made = team.token to app.till.server.recoveryCode(team).chunked(4).joinToString(" ") }
    }
    SetupPage(app, "SHOP REGISTERED", "Save your recovery code", foot = {
        Pill("I’ve saved my code", Modifier.fillMaxWidth(), strong = true, enabled = code != null) { app.act { app.till.codeKept(); setup.made = null } }
    }) {
        Quiet("You’ll need it if you lose your phone. Keep it private.")
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Moss.faint).padding(8.dp), Alignment.Center) { Code(code) }
        problem?.let { Say(it); Pill("Try again", Modifier.fillMaxWidth()) { again++ } }
        if (code != null) Pill("Send it to myself", Modifier.fillMaxWidth()) { app.phone.shareText("Recovery code of ${team.shop} for Mii POS ($host/pos): $code") }
    }
}

@Composable
private fun Syncing(app: App) = SetupPage(app, "ALMOST READY", "Getting your shop") {
    val problem = app.problem
    Say(
        if (problem == null) "Syncing ${app.team?.shop ?: ""}. This happens once." else "$problem Your shop has to sync once before you can sell here. After that it also works offline.",
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Moss.quiet,
    )
    if (problem != null) Pill("Try again", Modifier.fillMaxWidth(), strong = true) { app.till.sharer.soon(0) }
}

@Composable
private fun Ready(app: App, setup: SetupState) = SetupPage(app, "READY TO SELL", "Your till is ready", foot = {
    Pill("Start selling", Modifier.fillMaxWidth(), strong = true) { setup.justDone = false }
}) {
    Notice(if (app.unsynced == 0) "✓ All sales synced" else "${app.count(app.unsynced, "sale")} still to sync")
    Quiet("Open Sell to take your first order. Invite another device from More.")
}
