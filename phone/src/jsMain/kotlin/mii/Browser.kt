package mii

import kotlinx.browser.window
import kotlin.js.Date
import kotlin.js.Promise

/** The browser, as the till needs it. */
object Browser : Device {
    private val db = Db()

    override val name get() = if (isIpad) "iPad" else listOf("iPhone", "Android").firstOrNull { it in window.navigator.userAgent }
    override val mustShare get() = place == Place.COMPUTER
    override val zone get() = js("Intl.DateTimeFormat().resolvedOptions().timeZone") as String
    override val visible get() = window.document.asDynamic().visibilityState == "visible"

    override fun now() = Date.now().toLong()
    override fun newId() = mii.newId()
    override fun dateTime(at: Long) = localDateTime(at)
    override suspend fun hashPin(pin: String, salt: String) = mii.hashPin(pin, salt)
    override suspend fun seal(text: String, secret: String) = mii.seal(text, secret)
    override suspend fun sql(statements: List<Sql>) = db.run(statements)
    override fun toJson(value: Any?) = mii.toJson(value)
    override fun fromJson(text: String) = docFrom(JSON.parse(text))

    override suspend fun post(method: String, token: String?, body: String): Reply? {
        val how: dynamic = js("({ method: 'POST', credentials: 'omit', headers: { 'Content-Type': 'application/json' } })")
        if (token != null) how.headers["X-Mii-Phone"] = token
        how.body = body
        how.signal = js("AbortSignal.timeout(60000)")
        return try {
            val response = (window.asDynamic().fetch("/api/method/mii.api.$method", how) as Promise<dynamic>).await()
            Reply(response.status as Int, (response.text() as Promise<String>).await())
        } catch (e: Throwable) {
            null
        }
    }

    private var queue: Promise<Any?> = Promise.resolve(null)

    override suspend fun inTurn(block: suspend () -> Unit) {
        val turn = queue.then { Promise<Any?> { done, fail -> launch(fail) { block(); done(null) } } }.then { it }
        queue = turn.catch { null }
        turn.await()
    }

    override fun later(wait: Int, action: () -> Unit): () -> Unit {
        val timer = window.setTimeout(action, wait)
        return { window.clearTimeout(timer) }
    }

    override fun start(onError: (Throwable) -> Unit, block: suspend () -> Unit) = launch(onError, block)
}
