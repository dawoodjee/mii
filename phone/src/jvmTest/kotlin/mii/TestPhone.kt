package mii

import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import kotlin.coroutines.*
import kotlinx.serialization.json.*

/** Runs a suspending block that never really waits, as nothing on a [TestPhone] does. */
fun <T> now(block: suspend () -> T): T {
    var result: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { result = it })
    return checkNotNull(result) { "Still waiting" }.getOrThrow()
}

/** A phone with a real SQLite file. What it does later is kept until [run]. */
class TestPhone(private val file: File, private val world: TestServer, override val name: String = "Android") : Device, Screen {
    private var db: Connection = connect()
    private val timers = mutableListOf<Pair<Int, () -> Unit>>()
    var online = true
    override var mustShare = false
    /** Fails the next time the storage is written to, as when the phone is full. */
    var full = false
    /** Happens while the answer of the server is on its way. */
    var during: () -> Unit = {}
    val said = mutableListOf<String>()
    var till = Till(this, this)
        private set

    private fun connect() = DriverManager.getConnection("jdbc:sqlite:$file").apply { autoCommit = false }

    /** The app is closed at once, and opened again. */
    fun restart() {
        db.close()
        db = connect()
        timers.clear()
        till = Till(this, this)
        now { till.open() }
    }

    /** Lets everything happen that would happen by itself, but not the waiting for the next look at the server. */
    fun run() {
        while (true) {
            val next = timers.firstOrNull { it.first < 5_000 } ?: return
            timers -= next
            next.second()
        }
    }

    /** Lets time go by, and everything happen that was to happen in it. */
    fun wait(ms: Int) {
        clock += ms
        val due = timers.filter { it.first <= ms }
        timers -= due.toSet()
        for (t in due) t.second()
        run()
    }

    /** Not a real lock, so that the tests can look at what was sent. */
    override suspend fun seal(text: String, secret: String) = "$secret|$text"

    override val zone = "Africa/Lusaka"
    override val visible = true
    override fun now() = clock++
    override fun newId() = "$name-${ids++}"
    override fun dateTime(at: Long) = "2026-12-26" to "12:00:00"

    override suspend fun hashPin(pin: String, salt: String): String =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(pin.toCharArray(), salt.toByteArray(), 200_000, 256)).encoded
            .joinToString("") { "%02x".format(it) }

    override suspend fun sql(statements: List<Sql>): List<List<List<Any?>>> = try {
        if (full && statements.any { !it.text.startsWith("SELECT") }) error("The phone is full")
        statements.map { s ->
            db.prepareStatement(s.text).use { p ->
                s.args.forEachIndexed { i, v -> p.setObject(i + 1, v) }
                if (!p.execute()) emptyList() else p.resultSet.use { r ->
                    buildList { while (r.next()) add((1..r.metaData.columnCount).map { r.getObject(it) }) }
                }
            }
        }.also { db.commit() }
    } catch (e: Throwable) {
        db.rollback()
        throw e
    }

    override suspend fun post(method: String, token: String?, body: String): Reply? {
        if (!online) return null
        val answer = world.answer(method, token, fromJson(body))
        during.also { during = {} }()
        return Reply(200, toJson(mapOf("message" to answer)))
    }

    override fun toJson(value: Any?) = element(value).toString()
    @Suppress("UNCHECKED_CAST")
    override fun fromJson(text: String) = plain(Json.parseToJsonElement(text)) as Doc
    override suspend fun inTurn(block: suspend () -> Unit) = block()
    override fun later(wait: Int, action: () -> Unit): () -> Unit = (wait to action).let { timers += it; { timers -= it } }
    override fun start(onError: (Throwable) -> Unit, block: suspend () -> Unit) = try { now(block) } catch (e: Throwable) { onError(e) }

    override fun changed() { said += "changed" }
    override fun cutOff(name: String) { said += "cut off from $name" }
    override fun usersForgotten() { said += "users forgotten" }
    override fun paidTwice(text: String) { said += text }
    override fun failed(text: String) { said += text }

    private companion object {
        var clock = 1_000L
        var ids = 1
    }
}

private fun element(v: Any?): JsonElement = when (v) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k as String to element(x) })
    is List<*> -> JsonArray(v.map(::element))
    is Boolean -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    else -> JsonPrimitive(v as String)
}

private fun plain(e: JsonElement): Any? = when (e) {
    is JsonNull -> null
    is JsonObject -> e.mapValues { plain(it.value) }
    is JsonArray -> e.map(::plain)
    is JsonPrimitive -> if (e.isString) e.content else e.booleanOrNull ?: e.longOrNull ?: e.double
}

/** The part of mii/api.py that these tests need, for one shop. */
class TestServer {
    private class Row(val kind: String, val id: String, val rev: Long, val doc: Any?, val by: Map<String, Any?>)

    private val rows = linkedMapOf<Pair<Any?, Any?>, Row>()
    private val phones = mutableListOf<String>()
    /** What the phones are called, once they say so themselves. */
    val names = mutableMapOf<String, String>()
    private var seq = 0L
    var forgetUsers: String? = null
    var plan: Doc = emptyMap()
    var currency = "ZMW"
    var lastUse: Any? = null
    /** How many seconds ago the recovery code was made. */
    var recovery: Int? = null
    /** What it says about the shop's ERPNext. */
    var erpnext: Doc = mapOf("connected" to false, "here" to true)

    /** What it says about the shop's Fi, and the sums that were sent there. */
    var fi: Doc = mapOf("connected" to false)
    var fiReport: Doc? = null
    val fiLinks = mutableListOf<Doc>()

    /** The locked reports that were sent as links. */
    val reports = mutableMapOf<String, String>()
    var changes = 0

    /** The e-mails that went out, each once for its key, and whether this shop may send them. */
    val emails = linkedMapOf<String, Doc>()
    var mayEmail = true
    var refuseEmail: Doc? = null

    private fun email(bill: Doc): Doc {
        val key = bill.getValue("key") as String
        refuseEmail?.let { return mapOf("key" to key, "sent" to false) + it }
        emails.getOrPut(key) { bill }
        return mapOf("key" to key, "sent" to true)
    }

    fun remove(token: String) { phones -= token }

    fun answer(method: String, token: String?, body: Doc): Doc {
        if (method == "start" || method == "join") {
            if (method == "join" && body["code"] != "12345678") return mapOf("error" to "code", "message" to "That code is wrong or too old. Ask for a new one.")
            if (method == "start") currency = body["currency"] as String? ?: currency
            val new = "token-${phones.size}"
            phones += new
            return mapOf("token" to new, "phone" to "phone-${phones.size}", "shop" to "Test shop")
        }
        if (method == "keep_report") return mapOf("id" to "report-${reports.size}", "stop" to "stop").also { reports[it.getValue("id")] = body["sealed"] as String }
        if (method == "change_report") {
            if (body["id"] !in reports || body["stop"] != "stop") return mapOf("error" to "gone", "message" to "This link is no longer here.")
            changes++
            return mapOf("version" to changes).also { reports[body["id"] as String] = body["sealed"] as String }
        }
        if (method == "stop_report") return emptyMap<String, Any?>().also { reports -= body["id"] as String }
        if (token !in phones) return mapOf("error" to "removed", "message" to "This phone is no longer part of the shop")
        if ("erpnext" in method) return erpnext
        if (method == "connect_fi") { fiLinks += body; fi = mapOf("connected" to true, "site" to "https://fi.example.com", "name" to "Test books", "expenses" to body["expenses"], "purchases" to body["purchases"], "reports" to true, "waiting" to 0) }
        if (method == "send_fi_report") fiReport = body
        if (method == "disconnect_fi") fi = mapOf("connected" to false)
        if (method.endsWith("_fi") || method in setOf("fi_status", "send_fi_report")) return fi
        when (method) {
            "phones" -> return mapOf("phones" to phones.map { mapOf("id" to it, "name" to "Phone ${it.last()}", "me" to (it == token), "seen" to 5) }, "recovery" to recovery)
            "email_bills" -> {
                if (!mayEmail) return mapOf("error" to "email", "message" to "This server does not send e-mail for your shop yet.")
                @Suppress("UNCHECKED_CAST")
                return mapOf("results" to (body["bills"] as List<Doc>).map(::email))
            }
            "invite" -> return mapOf("code" to "12345678")
            "name_phone" -> return emptyMap<String, Any?>().also { names[token!!] = body["name"] as String }
            "recovery" -> return mapOf("code" to "ABCDEFGH23456789").also { recovery = 0 }
            "remove_phone" -> return emptyMap<String, Any?>().also { phones -= body["phone"] as String }
            "plans_offered" -> return mapOf("plans" to listOf(mapOf("title" to "Free", "price" to "", "free" to true, "privacy" to "We analyse your sales.", "support" to "By e-mail")), "how_to_pay" to "", "contact" to "", "places_left" to 100)
            "choose_plan" -> return mapOf("currency" to "ZMW", "items" to false, "stock" to false, "plan" to body["plan"], "ask" to false).also { plan = mapOf("plan" to body["plan"], "ask" to false) }
        }
        check(method == "sync")
        lastUse = body["use"]
        val accepted = mutableListOf<Row>()
        val refused = mutableListOf<Row>()
        for (c in body["changes"] as List<*>) {
            c as Map<*, *>
            val old = rows[c["kind"] to c["id"]]
            if ((old?.rev ?: 0) != "${c["rev"]}".toLong()) { old?.let { refused += it }; continue }
            val new = Row(c["kind"] as String, c["id"] as String, ++seq, c["doc"], old?.by.orEmpty() + (token!! to c["change"]))
            rows[new.kind to new.id] = new
            accepted += new
        }
        val news = (refused + rows.values.filter { it.rev > "${body["cursor"]}".toLong() }).distinct() - accepted.toSet()
        return mapOf(
            "accepted" to accepted.map { mapOf("kind" to it.kind, "id" to it.id, "rev" to it.rev) },
            "records" to news.map { mapOf("kind" to it.kind, "id" to it.id, "rev" to it.rev, "doc" to it.doc, "yours" to it.by[token]) },
            "cursor" to seq, "more" to false, "forget_users" to forgetUsers, "settings" to mapOf("currency" to currency, "items" to false, "stock" to false, "email" to mayEmail) + plan,
        )
    }
}
