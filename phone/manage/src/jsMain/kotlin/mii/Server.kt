package mii

import kotlinx.browser.document
import kotlinx.browser.window
import kotlin.coroutines.*
import kotlin.js.Json
import kotlin.js.Promise
import kotlin.js.json

suspend fun <T> Promise<T>.await(): T = suspendCoroutine { c -> then({ c.resume(it) }, { c.resumeWithException(it) }) }

/** Starts [block]; failures go to [onError] so none is lost. */
fun launch(onError: (Throwable) -> Unit, block: suspend () -> Unit) =
    block.startCoroutine(Continuation(EmptyCoroutineContext) { r -> r.exceptionOrNull()?.let(onError) })

/** Asks mii/office.py, or another part of the server, as the person who is signed in. */
suspend fun ask(method: String, vararg what: Pair<String, Any?>): dynamic {
    val name = if ('.' in method) method else "office.$method"
    val how: dynamic = json(
        "method" to "POST", "credentials" to "same-origin", "body" to JSON.stringify(json(*what)),
        "headers" to json("Content-Type" to "application/json", "Accept" to "application/json", "X-Frappe-CSRF-Token" to document.querySelector("meta[name=csrf]")!!.getAttribute("content")),
    )
    val response = try {
        (window.asDynamic().fetch("/api/method/mii.$name", how) as Promise<dynamic>).await()
    } catch (e: Throwable) {
        throw Exception("No connection. Try again.")
    }
    val answer = try { (response.json() as Promise<dynamic>).await() } catch (e: Throwable) { json() }
    if (response.ok as Boolean) return answer.message
    if (response.status == 403 || answer.exc_type == "CSRFTokenError") throw Exception("You are signed out. Reload this page and sign in.")
    throw Exception(problem(answer))
}

/** Frappe sends what it wants to say as JSON in a list in JSON. */
private fun problem(answer: dynamic): String = try {
    val said = JSON.parse<Array<String>>(answer._server_messages as String)
    val text = JSON.parse<Json>(said.last())["message"] as String
    text.replace(Regex("<[^>]*>"), "")
} catch (e: Throwable) {
    "The server could not do that. Try again."
}

fun list(of: dynamic): List<dynamic> = (of as Array<dynamic>).toList()
