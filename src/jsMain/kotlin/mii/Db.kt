package mii

import kotlin.coroutines.*
import kotlin.js.Promise

suspend fun <T> Promise<T>.await(): T = suspendCoroutine { c -> then({ c.resume(it) }, { c.resumeWithException(it) }) }

/** Starts [block]; failures go to [onError] so none is lost. */
fun launch(onError: (Throwable) -> Unit, block: suspend () -> Unit) =
    block.startCoroutine(Continuation(EmptyCoroutineContext) { r -> r.exceptionOrNull()?.let(onError) })

/** Talks to SQLite, which runs in a worker because the phone's private file storage is only open to workers. */
class Db {
    private val worker: dynamic = js("new Worker(new URL('db-worker.js', document.baseURI), { type: 'module' })")
    private val waiting = mutableMapOf<Int, Pair<(dynamic) -> Unit, (Throwable) -> Unit>>()
    private var next = 0

    init {
        worker.onmessage = { event: dynamic ->
            val (ok, fail) = waiting.remove(event.data.id as Int)!!
            if (event.data.error != null) fail(Exception(event.data.error as String)) else ok(event.data.rows)
        }
        worker.onerror = { event: dynamic ->
            val error = Exception("Storage did not start: ${event.message}")
            waiting.values.toList().also { waiting.clear() }.forEach { it.second(error) }
        }
    }

    /** Runs the statements as one transaction and returns the rows of each. */
    suspend fun run(statements: List<Sql>): List<List<List<Any?>>> {
        val id = next++
        val list = statements.map { s -> arrayOf(s.text, s.args.map { if (it is Long) it.toDouble() else it }.toTypedArray()) }.toTypedArray()
        val rows = Promise<dynamic> { ok, fail ->
            waiting[id] = Pair({ v: dynamic -> ok(v) }, { e: Throwable -> fail(e) })
            val message: dynamic = js("({})")
            message.id = id
            message.statements = list
            worker.postMessage(message)
        }.await()
        return rows.unsafeCast<Array<Array<Array<Any?>>>>().map { t -> t.map { it.toList() } }
    }
}
