package mii

import kotlinx.browser.window
import kotlin.js.Date
import kotlin.js.Promise

/** The shop this phone shares, and the token that proves it belongs to it. */
data class Team(val shop: String, val phone: String, val token: String)

data class TeamPhone(val id: String, val name: String, val me: Boolean, val seen: Int?)

/** The server answered, but would not do it. [reason] is for the app, the message for the person. */
class Refused(val reason: String, message: String) : Exception(message)

private suspend fun ask(method: String, token: String? = null, body: Map<String, Any?> = emptyMap()): dynamic {
    val how: dynamic = js("({ method: 'POST', credentials: 'omit', headers: { 'Content-Type': 'application/json' } })")
    if (token != null) how.headers["X-Mii-Phone"] = token
    how.body = toJson(body)
    how.signal = js("AbortSignal.timeout(60000)")
    val response = try {
        (window.asDynamic().fetch("/api/method/mii.api.$method", how) as Promise<dynamic>).await()
    } catch (e: Throwable) {
        throw Refused("offline", "No connection.")
    }
    if (response.status == 429) throw Refused("busy", "Too many tries. Wait an hour.")
    if (!(response.ok as Boolean)) throw Refused("server", "Server problem. Try again later.")
    val answer = (response.json() as Promise<dynamic>).await().message
    if (answer.error != null) throw Refused(answer.error as String, answer.message as String)
    return answer
}

private fun teamFrom(answer: dynamic) = Team(answer.shop as String, answer.phone as String, answer.token as String)

suspend fun startTeam(shop: String, phone: String): Team =
    teamFrom(ask("start", body = mapOf("shop" to shop, "phone" to phone, "currency" to currency)))

/** [currency] is only given by a phone that brings its own sales: they can't change to another one. */
suspend fun joinTeam(code: String, phone: String, currency: String?): Team =
    teamFrom(ask("join", body = mapOf("code" to code, "phone" to phone, "currency" to currency)))

suspend fun shopCurrency(team: Team, code: String): Rules = rulesFrom(ask("set_currency", team.token, mapOf("currency" to code)))!!

/** Null from a server that is older than this app. */
private fun rulesFrom(settings: dynamic): Rules? =
    if (settings == null) null else Rules(
        settings.currency as String, settings.items == true, settings.stock == true,
        Plan(settings.plan as String?, settings.ask == true, settings.waiting == true, settings.paid_until as String?, (settings.analysed ?: "Nothing") != "Nothing"),
    )

class Offer(val title: String, val price: String, val free: Boolean, val privacy: String, val support: String)

/** [left] is how many more shops can have a paid plan, or null if there is no limit. */
class Offers(val plans: List<Offer>, val howToPay: String, val contact: String, val left: Int?)

suspend fun offers(team: Team): Offers {
    val answer = ask("plans_offered", team.token)
    val plans = (answer.plans as Array<dynamic>).map {
        Offer(it.title as String, it.price as String, it.free as Boolean, it.privacy as String, it.support as String)
    }
    return Offers(plans, answer.how_to_pay as String, answer.contact as String, answer.places_left as Int?)
}

suspend fun choosePlan(team: Team, title: String, who: String): Rules {
    val answer = ask("choose_plan", team.token, mapOf("plan" to title, "who" to who))
    return rulesFrom(answer)!!
}

suspend fun inviteCode(team: Team): String = ask("invite", team.token).code as String

/** A new code that brings the shop back when all its phones are lost. It replaces the one before. */
suspend fun recoveryCode(team: Team): String = ask("recovery", team.token).code as String

/** How many seconds ago the shop's recovery code was made, or null if there is none. */
suspend fun recoveryAge(team: Team): Int? = ask("phones", team.token).recovery as Int?

suspend fun removePhone(team: Team, id: String) { ask("remove_phone", team.token, mapOf("phone" to id)) }

suspend fun teamPhones(team: Team): List<TeamPhone> =
    (ask("phones", team.token).phones as Array<dynamic>).map { TeamPhone(it.id as String, it.name as String, it.me as Boolean, it.seen as Int?) }

class ErpRefusal(val kind: String, val id: String, val error: String)

/**
 * The shop's own ERPNext, as the server sees it. [here] is true when the server itself has one. [priceList] and [warehouse]
 * are only there when they are used. [choices] is only filled when the person has to choose one of them.
 */
class ErpNext(
    val connected: Boolean, val here: Boolean, val url: String, val company: String, val problem: String?,
    val sent: Int?, val waiting: Int, val failed: List<ErpRefusal>, val priceList: String?, val warehouse: String?, val choices: List<String>,
)

private suspend fun erpnext(team: Team, method: String, body: Map<String, Any?> = emptyMap()): ErpNext {
    val a = ask(method, team.token, body)
    return ErpNext(
        a.connected == true, a.here == true, (a.url ?: "") as String, (a.company ?: "") as String, a.problem as String?, a.sent as Int?, (a.waiting ?: 0) as Int,
        ((a.failed ?: emptyArray<dynamic>()) as Array<dynamic>).map { ErpRefusal(it.kind as String, it.id as String, it.error as String) },
        a.price_list as String?, a.warehouse as String?,
        ((a.companies ?: a.price_lists ?: a.warehouses ?: emptyArray<String>()) as Array<String>).toList(),
    )
}

suspend fun erpStatus(team: Team) = erpnext(team, "erpnext_status")

suspend fun erpConnect(team: Team, url: String, key: String, secret: String, company: String?): ErpNext = erpnext(
    team, "connect_erpnext",
    mapOf("url" to url, "key" to key, "secret" to secret, "company" to company, "zone" to js("Intl.DateTimeFormat().resolvedOptions().timeZone")),
)

/** Lets ERPNext decide the items and prices, from the price list [name], or no longer. */
suspend fun erpItems(team: Team, on: Boolean, name: String?) = erpnext(team, "use_erpnext", mapOf("items" to on, "price_list" to name))

/** Takes what is sold out of ERPNext's stock, in the warehouse [name], or no longer. */
suspend fun erpStock(team: Team, on: Boolean, name: String?) = erpnext(team, "use_erpnext", mapOf("stock" to on, "warehouse" to name))

suspend fun erpRetry(team: Team) = erpnext(team, "retry_erpnext")

suspend fun erpDisconnect(team: Team) = erpnext(team, "disconnect_erpnext")

/** [forgetUsers] names the last time someone removed the users of this phone on the server, if ever. */
class Answer(val accepted: Map<Key, String>, val records: List<Remote>, val cursor: String, val more: Boolean, val forgetUsers: String?, val rules: Rules?)

suspend fun exchange(team: Team, cursor: String, out: List<Outgoing>, use: Map<String, Any?>?): Answer {
    val changes = out.map { mapOf("kind" to it.key.kind, "id" to it.key.id, "rev" to (it.rev ?: "0"), "change" to it.change, "doc" to it.doc) }
    val answer = ask("sync", team.token, mapOf("cursor" to cursor, "changes" to changes, "use" to use))
    fun key(r: dynamic) = Key(r.kind as String, r.id as String)
    return Answer(
        (answer.accepted as Array<dynamic>).associate { key(it) to "${it.rev}" },
        (answer.records as Array<dynamic>).map { Remote(key(it), "${it.rev}", docFrom(it.doc), it.yours as String?) },
        "${answer.cursor}", answer.more as Boolean, answer.forget_users as String?, rulesFrom(answer.settings),
    )
}

/** Shares changes in the background: soon after each sale, every few seconds while the app is on screen, and once back online. */
class Sharer(private val round: suspend () -> Boolean) {
    var problem: String? = null
        private set
    var lastDone = 0.0
        private set
    var onStatus: () -> Unit = {}
    private var running = false
    private var again = false
    private var timer = 0

    init {
        window.addEventListener("online", { soon(0) })
        window.document.addEventListener("visibilitychange", { if (visible) soon(0) })
    }

    private val visible get() = window.document.asDynamic().visibilityState == "visible"

    fun soon(wait: Int = 400) {
        if (running) { again = true; return }
        window.clearTimeout(timer)
        timer = window.setTimeout({ run() }, wait)
    }

    fun stop() = window.clearTimeout(timer)

    private fun run() {
        running = true
        again = false
        launch({ e -> finish(e.message ?: "That did not work", if (e is Refused && e.reason == "offline") 10_000 else 30_000) }) {
            while (round()) Unit
            lastDone = Date.now()
            finish(null, 5_000)
        }
    }

    private fun finish(error: String?, wait: Int) {
        running = false
        problem = error
        // Something new to send, or the internet came back while this round was failing: don't wait long to try again.
        if (visible) soon(if (!again) wait else if (error == null) 0 else 1_000)
        onStatus()
    }
}
