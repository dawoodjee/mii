@file:OptIn(ExperimentalLayoutApi::class)

package mii

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A part of the page with settings. */
@Composable
internal fun Section(title: String, content: @Composable ColumnScope.() -> Unit) = Column(Modifier.fillMaxWidth().padding(bottom = 28.dp), Arrangement.spacedBy(10.dp)) {
    Heading(title)
    content()
}

@Composable
internal fun MorePage(app: App) = Column(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Heading("More", Modifier.weight(1f), 22.sp)
        UpdatePill(app)
        if (app.update != null) Spacer(Modifier.width(8.dp))
        Pill("Lock") { app.lock() }
    }
    val shop = app.shop
    val rules = app.rules
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp)) {
        Section("Customers") { Pills { Pill("See customers") { app.customers() } } }
        PettyCash(app)
        ReceiptSettings(app)
        Section("Payment methods") {
            Column {
                // Two phones that each had Cash before they shared keep both, because old sales point to them. One is enough to see.
                for (m in shop.methods.values.sortedWith(compareBy({ it.disabled }, { it.type }, { it.label }, { it.id })).distinctBy { it.label })
                    MethodRow(m, if (m.disabled) "Not in use" else "") { app.editMethod(m) {} }
            }
            Pill("Add payment method") { app.editMethod(null) {} }
        }
        Section("Taxes") {
            if (shop.taxes.isEmpty()) Note("Only if you charge one, like VAT.")
            else Column {
                for (t in shop.activeTaxes + shop.taxes.values.filter { it.disabled })
                    Choice(t.label, if (t.included) "In your prices" else "Added to your prices", if (t.disabled) "Not in use" else if (t.usual) "Usual" else "") { app.editTax(t) }
            }
            Pill("Add tax") { app.editTax(null) }
        }
        // Amounts are bare numbers, so the currency can only be chosen before the first sale.
        if (shop.sales.isEmpty() && !rules.items && !rules.stock) Section("Currency") {
            Choice(CURRENCIES.firstOrNull { it.code == rules.currency }?.name ?: rules.currency, "Stays the same after your first sale.", moneySign.trim()) { app.chooseCurrency() }
        }
        Section("Users") {
            Column { for (u in app.users) Choice(u.name, right = if (u.admin) "Admin" else "") { app.editUser(u) } }
            Note("Have two admins: only an admin can reset a forgotten PIN.")
            if (app.isAdmin) Pill("Add user") { app.newUser() }
        }
        Sharing(app)
        Section("Backup") {
            val last = app.lastBackup
            Note(if (app.team == null) "Only on this phone. Save a backup every day." else "Shared sales are saved on the server.")
            if (app.team == null || last > 0) Note(if (last == 0L) "No backup saved yet." else app.phone.dateTime(last).let { (date, time) -> "Last backup: $date ${time.take(5)}" })
            val choose = filePicker(app::restore)
            Pills {
                Pill("Save backup") { app.backup() }
                if (app.team == null) Pill("Restore backup", action = choose)
            }
        }
        Note("Mii POS $APP_VERSION")
    }
}

@Composable
internal fun MethodRow(m: PayMethod, right: String = "", action: () -> Unit) =
    Choice(if (m.type == PayType.CASH) m.type.label else m.network, if (m.type == PayType.CASH) "" else listOf(m.title, m.number).filter { it.isNotEmpty() }.joinToString(" · "), right, action = action)

internal fun App.editMethod(method: PayMethod?, then: () -> Unit): Unit = show(if (method == null) "New payment method" else "Payment method") { close ->
    var type by remember { mutableStateOf(method?.type ?: PayType.CASH) }
    val network = rememberTextFieldState(method?.network ?: "")
    val title = rememberTextFieldState(method?.title ?: "")
    val number = rememberTextFieldState(method?.number ?: "")
    Pills { for (t in PayType.entries) Pill(t.label, on = t == type) { type = t } }
    if (type != PayType.CASH) {
        val mobile = type == PayType.MOBILE
        Field(if (mobile) "Network" else "Bank", network)
        if (mobile) Pills { for (n in listOf("Airtel", "MTN", "Zamtel")) Pill(n) { network.setTextAndPlaceCursorAtEnd(n) } }
        Field("Account title", title)
        Field(if (mobile) "Phone number" else "Account number", number, keyboard = KeyboardType.Phone, last = true)
    }
    suspend fun store(hide: Boolean) {
        save(till.shop.saveMethod(PayMethod(method?.id ?: phone.newId(), type, network.value, title.value, number.value, hide)))
        close()
        then()
    }
    Submit("Save", this@editMethod) { store(method?.disabled ?: false) }
    if (method != null) Link(if (method.disabled) "Use again" else "Stop using", Modifier.fillMaxWidth()) { act { store(!method.disabled) } }
}

internal fun App.editTax(tax: Tax?): Unit = show(tax?.label ?: "New tax") { close ->
    if (tax != null && rules.items && tax.id.startsWith("E-")) {
        Say("This comes from ERPNext. Change it there.")
        Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
        return@show
    }
    if (team != null) Note("Open Mii on all your phones first, so that they all have this version.")
    val name = rememberTextFieldState(tax?.name ?: "VAT")
    val rate = rememberTextFieldState(tax?.let { formatRate(it.rate).dropLast(1) } ?: "")
    var included by remember { mutableStateOf(tax?.included ?: shop.activeTaxes.firstOrNull()?.included ?: true) }
    Field("Name", name)
    Field("Rate (%)", rate, hint = "16", keyboard = KeyboardType.Decimal, last = true, focus = tax == null)
    Pills { for ((label, value) in listOf("In your prices" to true, "Added on top" to false)) Pill(label, on = value == included) { included = value } }
    val on = LineTax("", parseRate(rate.value) ?: 1600, included).on(10000)
    Note(
        if (included) "An item of ${formatMoney(10000)} still costs that, with ${formatMoney(on)} tax in it."
        else "An item of ${formatMoney(10000)} then costs ${formatMoney(10000 + on)}.",
    )
    suspend fun store(usual: Boolean, hide: Boolean) {
        val percent = requireNotNull(parseRate(rate.value)) { "Enter the rate, like 16" }
        save(till.shop.saveTax(Tax(tax?.id ?: phone.newId(), name.value, percent, included, usual, hide)))
        close()
    }
    Submit("Save", this@editTax) { store(tax?.usual ?: false, tax?.disabled ?: false) }
    if (tax != null && !tax.disabled && !tax.usual) Pill("Make it the usual tax", Modifier.fillMaxWidth()) { act { store(true, false) } }
    if (tax != null) Link(if (tax.disabled) "Use again" else "Stop using", Modifier.fillMaxWidth()) { act { store(tax.usual, !tax.disabled) } }
}

private fun App.chooseCurrency(): Unit = show("Currency") { close ->
    Column { for (c in CURRENCIES) Choice(c.name, right = c.sign.trim()) { act { till.chooseCurrency(c.code); close() } } }
}

private const val ADMIN = "Can edit unpaid bills, buy stock, cancel expenses, and manage users."

private fun App.newUser(): Unit = show("New user") { close ->
    val name = rememberTextFieldState()
    var pin by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf(false) }
    Field("Name", name, last = true, focus = true)
    Check("Admin", ADMIN, admin) { admin = it }
    Note("4-digit PIN")
    Keypad("4-digit PIN", pin, small = true) { pin = it }
    Submit("Save", this@newUser) { till.addUser(name.value, pin, admin); close() }
}

private fun App.editUser(who: User): Unit = show(who.name) { close ->
    val me = who.id == user?.id
    if (!me && !isAdmin) {
        Say("Only an admin can change another user.")
        Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
        return@show
    }
    if (isAdmin) Check("Admin", ADMIN, users.firstOrNull { it.id == who.id }?.admin == true) { yes ->
        act { till.setAdmin(who, yes); say(if (yes) "${who.name} is an admin" else "${who.name} is no longer an admin") }
    }
    var pin by remember { mutableStateOf("") }
    Note("New 4-digit PIN")
    Keypad("New 4-digit PIN", pin, small = true) { pin = it }
    Submit("Save", this@editUser) { till.setPin(who, pin); close(); say("New PIN saved for ${who.name}") }
    if (!me) Link("Remove ${who.name}", Modifier.fillMaxWidth()) {
        show("Remove ${who.name}?") { done ->
            Say("Their sales stay.")
            Submit("Remove", this@editUser) { till.removeUser(who); done() }
        }
    }
}
