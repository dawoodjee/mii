package mii

import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** What Android and iOS each do in their own way. Everything here may block, and is called away from the screens. */
interface Platform {
    /** "iPhone", "iPad" or "Android". */
    val name: String

    /** The file that holds the shop. Its folder is there already. */
    val database: String

    /** PBKDF2 with SHA-256, 256 bits. */
    fun pbkdf2(password: String, salt: String, rounds: Int): ByteArray

    /** Null when there is no connection, or no answer within a minute. */
    suspend fun post(url: String, headers: Map<String, String>, body: String): Reply?
}

/** Where shops are shared. */
const val SERVER = "https://mii.bantoo.app"

/** A phone with the native app, as the till needs it. The screens run in [scope]. */
class Phone(
    private val platform: Platform,
    private val scope: CoroutineScope,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : Device {
    override val name get() = platform.name
    override val zone get() = TimeZoneContext.System.currentTimeZone().id
    override var visible = true

    override fun now() = clock()
    override fun newId() = Uuid.random().toString()

    override fun dateTime(at: Long): Pair<String, String> {
        val local = Instant.fromEpochMilliseconds(at).toLocalDateTime(TimeZoneContext.System.currentTimeZone())
        fun two(n: Int) = n.toString().padStart(2, '0')
        return "${local.date}" to "${two(local.hour)}:${two(local.minute)}:${two(local.second)}"
    }

    override suspend fun hashPin(pin: String, salt: String) =
        withContext(Dispatchers.Default) { platform.pbkdf2(pin, salt, 200_000).toHexString() }

    // One thing at a time, because a connection can't be shared between threads.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val storage = Dispatchers.Default.limitedParallelism(1)
    private var connection: SQLiteConnection? = null

    private fun open() = connection ?: BundledSQLiteDriver().open(platform.database).also {
        // With FULL, a sale is on the disk once it is saved, also when the battery dies right after.
        it.prepare("PRAGMA journal_mode = WAL").use { s -> s.step() }
        it.execSQL("PRAGMA synchronous = FULL")
        it.execSQL("CREATE TABLE IF NOT EXISTS this_phone (name TEXT PRIMARY KEY, value TEXT NOT NULL)")
        connection = it
    }

    // Never cancelled halfway: whoever asked must hear whether it was stored.
    override suspend fun sql(statements: List<Sql>) = withContext(storage + NonCancellable) {
        val db = open()
        db.execSQL("BEGIN IMMEDIATE")
        try {
            statements.map { db.prepare(it.text).use { s -> s.fill(it.args); s.rows() } }.also { db.execSQL("COMMIT") }
        } catch (e: Throwable) {
            runCatching { db.execSQL("ROLLBACK") }
            throw e
        }
    }

    suspend fun close() = withContext(storage) { connection?.close(); connection = null }

    /** How this one phone is set up. It is not part of the shop, and not shared. */
    suspend fun recall(name: String): String? =
        sql(listOf(Sql("this_phone", "SELECT value FROM this_phone WHERE name = ?", listOf(name))))[0].firstOrNull()?.get(0) as String?

    suspend fun remember(name: String, value: String) { sql(listOf(Sql("this_phone", "INSERT OR REPLACE INTO this_phone VALUES (?,?)", listOf(name, value)))) }

    override suspend fun post(method: String, token: String?, body: String): Reply? = withContext(Dispatchers.Default) {
        val headers = mapOf("Content-Type" to "application/json") + if (token == null) emptyMap() else mapOf("X-Mii-Phone" to token)
        platform.post("$SERVER/api/method/mii.api.$method", headers, body)
    }

    override fun toJson(value: Any?) = element(value).toString()

    @Suppress("UNCHECKED_CAST")
    override fun fromJson(text: String) = plain(Json.parseToJsonElement(text)) as Doc

    private val turns = Mutex()

    override suspend fun inTurn(block: suspend () -> Unit) = turns.withLock { block() }

    override fun later(wait: Int, action: () -> Unit): () -> Unit {
        val job = scope.launch { delay(wait.toLong()); action() }
        return { job.cancel() }
    }

    override fun start(onError: (Throwable) -> Unit, block: suspend () -> Unit) {
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                onError(e)
            }
        }
    }
}

/** Midnight at the start of the day of [at], where the phone is. */
fun startOfDay(at: Long): Long = TimeZoneContext.System.currentTimeZone().let { zone ->
    Instant.fromEpochMilliseconds(at).toLocalDateTime(zone).date.atStartOfDayIn(zone).toEpochMilliseconds()
}

private fun SQLiteStatement.fill(args: List<Any?>) = args.forEachIndexed { i, value ->
    when (value) {
        null -> bindNull(i + 1)
        is String -> bindText(i + 1, value)
        is Long -> bindLong(i + 1, value)
        is Int -> bindLong(i + 1, value.toLong())
        else -> error("Can't store a ${value::class}")
    }
}

private fun SQLiteStatement.rows(): List<List<Any?>> = buildList {
    while (step()) add(List(getColumnCount()) { i ->
        when (getColumnType(i)) {
            SQLITE_DATA_NULL -> null
            SQLITE_DATA_INTEGER -> getLong(i)
            SQLITE_DATA_FLOAT -> getDouble(i)
            else -> getText(i)
        }
    })
}

private fun element(value: Any?): JsonElement = when (value) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(value.entries.associate { (k, v) -> k as String to element(v) })
    is List<*> -> JsonArray(value.map(::element))
    is Boolean -> JsonPrimitive(value)
    is Number -> JsonPrimitive(value)
    else -> JsonPrimitive(value as String)
}

private fun plain(e: JsonElement): Any? = when (e) {
    is JsonNull -> null
    is JsonObject -> e.mapValues { plain(it.value) }
    is JsonArray -> e.map(::plain)
    is JsonPrimitive -> if (e.isString) e.content else e.booleanOrNull ?: e.longOrNull ?: e.double
}
