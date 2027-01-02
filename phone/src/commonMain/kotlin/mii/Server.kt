package mii

import kotlin.io.encoding.Base64

/** The shop this phone shares, and the token that proves it belongs to it. */
data class Team(val shop: String, val phone: String, val token: String)

data class TeamPhone(val id: String, val name: String, val me: Boolean, val seen: Int?)

/** The server answered, but would not do it. [reason] is for the app, the message for the person. */
class Refused(val reason: String, message: String) : Exception(message)

class Offer(val title: String, val price: String, val free: Boolean, val privacy: String, val support: String)

/** [left] is how many more shops can have a paid plan, or null if there is no limit. */
class Offers(val plans: List<Offer>, val howToPay: String, val contact: String, val left: Int?)

class ErpRefusal(val kind: String, val id: String, val error: String)

/**
 * The shop's own ERPNext, as the server sees it. [here] is true when the server itself has one. [priceList] and [warehouse]
 * are only there when they are used. [choices] is only filled when the person has to choose one of them.
 */
class ErpNext(
    val connected: Boolean, val here: Boolean, val url: String, val company: String, val problem: String?,
    val sent: Int?, val waiting: Int, val failed: List<ErpRefusal>, val priceList: String?, val warehouse: String?, val choices: List<String>,
)

/**
 * The shop's Fi, where its books are kept. [expenses] and [purchases] say what goes there. [waiting] and [failed] are records
 * that are not there yet, and [reports] says whether that Fi can take the sums of a day, week or month.
 */
class Fi(
    val connected: Boolean, val site: String, val name: String, val expenses: Boolean, val purchases: Boolean, val reports: Boolean, val problem: String?,
    val sent: Int?, val waiting: Int, val failed: List<ErpRefusal>,
)

/** [forgetUsers] names the last time someone removed the users of this phone on the server, if ever. */
class Answer(val accepted: Map<Key, String>, val records: List<Remote>, val cursor: String, val more: Boolean, val forgetUsers: String?, val rules: Rules?)

/** How long the server keeps a report that was sent as a link. */
const val REPORT_DAYS = 30

/** A report on the server. Only [secret] opens it, and the server never gets that. [stop] is for the phone that made it. */
class ReportLink(val id: String, val secret: String, val stop: String) {
    /** Browsers do not send what is behind the #. */
    val path: String get() = "/r/$id#$secret"
}

/** Everything a phone can ask mii/api.py. */
class Server(private val device: Device) {
    private suspend fun ask(method: String, token: String? = null, body: Doc = emptyMap()): Doc {
        val reply = device.post(method, token, device.toJson(body)) ?: throw Refused("offline", "No connection.")
        if (reply.status == 429) throw Refused("busy", "Too many tries. Wait an hour.")
        if (reply.status !in 200..299) throw Refused("server", "Server problem. Try again later.")
        val answer = device.fromJson(reply.text).doc("message") ?: throw Refused("server", "Server problem. Try again later.")
        answer.text("error")?.let { throw Refused(it, answer.text("message") ?: "That did not work") }
        return answer
    }

    suspend fun startTeam(shop: String, phone: String, currency: String): Team =
        teamFrom(ask("start", body = mapOf("shop" to shop, "phone" to phone, "currency" to currency)))

    /** [currency] is only given by a phone that brings its own sales: they can't change to another one. */
    suspend fun joinTeam(code: String, phone: String, currency: String?): Team =
        teamFrom(ask("join", body = mapOf("code" to code, "phone" to phone, "currency" to currency)))

    /** Gives this device another name in the shop's list. */
    suspend fun namePhone(team: Team, name: String) { ask("name_phone", team.token, mapOf("name" to name)) }

    suspend fun shopCurrency(team: Team, code: String): Rules = rulesFrom(ask("set_currency", team.token, mapOf("currency" to code)))

    suspend fun offers(team: Team): Offers {
        val answer = ask("plans_offered", team.token)
        val plans = answer.docs("plans").map {
            Offer(it.text("title") ?: "", it.text("price") ?: "", it["free"] == true, it.text("privacy") ?: "", it.text("support") ?: "")
        }
        return Offers(plans, answer.text("how_to_pay") ?: "", answer.text("contact") ?: "", answer.number("places_left"))
    }

    suspend fun choosePlan(team: Team, title: String, who: String): Rules = rulesFrom(ask("choose_plan", team.token, mapOf("plan" to title, "who" to who)))

    suspend fun inviteCode(team: Team): String = ask("invite", team.token).getValue("code") as String

    /** A new code that brings the shop back when all its phones are lost. It replaces the one before. */
    suspend fun recoveryCode(team: Team): String = ask("recovery", team.token).getValue("code") as String

    /** How many seconds ago the shop's recovery code was made, or null if there is none. */
    suspend fun recoveryAge(team: Team): Int? = ask("phones", team.token).number("recovery")

    suspend fun removePhone(team: Team, id: String) { ask("remove_phone", team.token, mapOf("phone" to id)) }

    suspend fun teamPhones(team: Team): List<TeamPhone> =
        ask("phones", team.token).docs("phones").map { TeamPhone(it.getValue("id") as String, it.text("name") ?: "", it["me"] == true, it.number("seen")) }

    /** Keeps a locked report for [REPORT_DAYS] days, for whoever has its link. */
    suspend fun keepReport(sealed: String, secret: String): ReportLink =
        ask("keep_report", body = mapOf("sealed" to sealed)).let { ReportLink(it.getValue("id") as String, secret, it.getValue("stop") as String) }

    /** Puts a newer version behind a link that is there already, for another [REPORT_DAYS] days. */
    suspend fun changeReport(id: String, stop: String, sealed: String) { ask("change_report", body = mapOf("id" to id, "stop" to stop, "sealed" to sealed)) }

    /** Has the server e-mail bills, each to the address that the shop has for that customer and to nobody else. */
    suspend fun emailBills(team: Team, letters: List<Letter>): List<Posted> {
        val bills = letters.map { mapOf("key" to it.key, "customer" to it.customerId, "sales" to it.sales, "message" to it.message, "pdf" to Base64.encode(it.pdf)) }
        val said = ask("email_bills", team.token, mapOf("bills" to bills)).docs("results").associateBy { it.text("key") }
        return letters.map { l ->
            val a = said[l.key]
            Posted(l.key, a?.get("sent") == true, a?.text("message") ?: "The server did not say what became of it.", a?.get("wait") == true)
        }
    }

    /** Makes the link to a report or bill stop working. */
    suspend fun stopReport(id: String, stop: String) { ask("stop_report", body = mapOf("id" to id, "stop" to stop)) }

    /** The locked report that a link leads to. */
    suspend fun report(id: String): String = ask("read_report", body = mapOf("id" to id)).getValue("sealed") as String

    private suspend fun erpnext(team: Team, method: String, body: Doc = emptyMap()): ErpNext {
        val a = ask(method, team.token, body)
        return ErpNext(
            a["connected"] == true, a["here"] == true, a.text("url") ?: "", a.text("company") ?: "", a.text("problem"), a.number("sent"), a.number("waiting") ?: 0,
            a.docs("failed").map { ErpRefusal(it.text("kind") ?: "", it.text("id") ?: "", it.text("error") ?: "") },
            a.text("price_list"), a.text("warehouse"),
            listOf("companies", "price_lists", "warehouses").firstNotNullOfOrNull { a[it] as List<*>? }.orEmpty().map { it as String },
        )
    }

    suspend fun erpStatus(team: Team) = erpnext(team, "erpnext_status")

    suspend fun erpConnect(team: Team, url: String, key: String, secret: String, company: String?): ErpNext =
        erpnext(team, "connect_erpnext", mapOf("url" to url, "key" to key, "secret" to secret, "company" to company, "zone" to device.zone))

    /** Lets ERPNext decide the items and prices, from the price list [name], or no longer. */
    suspend fun erpItems(team: Team, on: Boolean, name: String?) = erpnext(team, "use_erpnext", mapOf("items" to on, "price_list" to name))

    /** Takes what is sold out of ERPNext's stock, in the warehouse [name], or no longer. */
    suspend fun erpStock(team: Team, on: Boolean, name: String?) = erpnext(team, "use_erpnext", mapOf("stock" to on, "warehouse" to name))

    suspend fun erpRetry(team: Team) = erpnext(team, "retry_erpnext")

    suspend fun erpDisconnect(team: Team) = erpnext(team, "disconnect_erpnext")

    private suspend fun fi(team: Team, method: String, body: Doc = emptyMap()): Fi {
        val a = ask(method, team.token, body)
        return Fi(
            a["connected"] == true, a.text("site") ?: "", a.text("name") ?: "", a["expenses"] == true, a["purchases"] == true, a["reports"] == true, a.text("problem"),
            a.number("sent"), a.number("waiting") ?: 0, a.docs("failed").map { ErpRefusal(it.text("kind") ?: "", it.text("id") ?: "", it.text("error") ?: "") },
        )
    }

    suspend fun fiStatus(team: Team) = fi(team, "fi_status")

    suspend fun fiConnect(team: Team, link: String, expenses: Boolean, purchases: Boolean, past: Boolean) =
        fi(team, "connect_fi", mapOf("link" to link, "expenses" to expenses, "purchases" to purchases, "past" to past, "zone" to device.zone))

    suspend fun fiUse(team: Team, expenses: Boolean, purchases: Boolean) = fi(team, "use_fi", mapOf("expenses" to expenses, "purchases" to purchases))

    suspend fun fiRetry(team: Team) = fi(team, "retry_fi")

    suspend fun fiDisconnect(team: Team) = fi(team, "disconnect_fi")

    suspend fun fiReport(team: Team, period: String, from: String, to: String, sums: Doc) { ask("send_fi_report", team.token, mapOf("period" to period, "from" to from, "to" to to, "sums" to sums)) }

    suspend fun exchange(team: Team, cursor: String, out: List<Outgoing>, use: Doc?): Answer {
        val changes = out.map { mapOf("kind" to it.key.kind, "id" to it.key.id, "rev" to (it.rev ?: "0"), "change" to it.change, "doc" to it.doc) }
        val answer = ask("sync", team.token, mapOf("cursor" to cursor, "changes" to changes, "use" to use))
        fun key(r: Doc) = Key(r.getValue("kind") as String, r.getValue("id") as String)
        return Answer(
            answer.docs("accepted").associate { key(it) to "${it["rev"]}" },
            answer.docs("records").map { Remote(key(it), "${it["rev"]}", it.doc("doc")!!, it.text("yours")) },
            "${answer.getValue("cursor")}", answer["more"] == true, answer.text("forget_users"), answer.doc("settings")?.let(::rulesFrom),
        )
    }
}

private fun Doc.text(field: String) = this[field] as String?
private fun Doc.number(field: String) = (this[field] as Number?)?.toInt()

@Suppress("UNCHECKED_CAST")
private fun Doc.doc(field: String) = this[field] as Doc?

@Suppress("UNCHECKED_CAST")
private fun Doc.docs(field: String) = (this[field] as List<Doc>?).orEmpty()

private fun teamFrom(answer: Doc) = Team(answer.getValue("shop") as String, answer.getValue("phone") as String, answer.getValue("token") as String)

private fun rulesFrom(settings: Doc) = Rules(
    settings.getValue("currency") as String, settings["items"] == true, settings["stock"] == true,
    Plan(settings.text("plan"), settings["ask"] == true, settings["waiting"] == true, settings.text("paid_until"), (settings["analysed"] ?: "Nothing") != "Nothing"),
    settings["email"] == true,
)

/** Shares changes in the background: soon after each sale, every few seconds while the app is on screen, and once back online. */
class Sharer(private val device: Device, private val round: suspend () -> Boolean) {
    var problem: String? = null
        private set
    /** When the server last had everything, or 0. */
    var lastDone = 0L
        private set
    var onStatus: () -> Unit = {}
    private var running = false
    private var again = false
    private var cancel: () -> Unit = {}

    fun soon(wait: Int = 400) {
        if (running) { again = true; return }
        cancel()
        cancel = device.later(wait, ::run)
    }

    fun stop() = cancel()

    private fun run() {
        running = true
        again = false
        device.start({ e -> finish(e.message ?: "That did not work", if (e is Refused && e.reason == "offline") 10_000 else 30_000) }) {
            while (round()) Unit
            lastDone = device.now()
            finish(null, 5_000)
        }
    }

    private fun finish(error: String?, wait: Int) {
        running = false
        problem = error
        // Something new to send, or the internet came back while this round was failing: don't wait long to try again.
        if (device.visible) soon(if (!again) wait else if (error == null) 0 else 1_000)
        onStatus()
    }
}

/** Does what is left to do on the server for live bills and receipts, and tries again when there was no connection. */
class Errands(private val device: Device, private val round: suspend () -> Int?) {
    private var running = false
    private var again = false
    private var cancel: () -> Unit = {}

    fun soon(wait: Int) {
        if (running) { again = true; return }
        cancel()
        cancel = device.later(wait, ::run)
    }

    private fun run() {
        running = true
        again = false
        device.start({ e -> finish(if (e is Refused && e.reason == "offline") 10_000 else 60_000) }) { finish(round()) }
    }

    /** [wait] is how long until there is more to do, or null when all is done. */
    private fun finish(wait: Int?) {
        running = false
        if (again) soon(1_000) else if (wait != null && device.visible) soon(wait)
    }
}
