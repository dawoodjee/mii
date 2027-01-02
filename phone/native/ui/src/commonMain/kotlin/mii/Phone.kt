package mii

import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.io.encoding.Base64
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

    /** See [Device.seal]: the 12 bytes it starts from, what was locked, and the tag. */
    fun seal(text: ByteArray, secret: String): ByteArray?

    /** Null when there is no connection, or no answer within a minute. */
    suspend fun post(url: String, headers: Map<String, String>, body: String): Reply?

    /** The middle of a photo as a small square JPEG, so that the database stays light. Null when it is not a picture. */
    fun thumbnail(photo: ByteArray): ByteArray?

    /** All of a photo of a paper as a JPEG of at most [most] bytes, that can still be read. Null when it is not a picture. */
    fun paper(photo: ByteArray, most: Int): ByteArray?

    /** Opens the phone's own panel to send or keep a file, and calls [done] if that was done. Called on the thread of the screens. */
    fun share(name: String, type: String, content: ByteArray, done: () -> Unit)

    /** The same for a short text, for a chat. */
    fun shareText(text: String, done: () -> Unit)

    /** Opens [app] with [parcel] in it, ready to be sent, or the phone's own panel where that can't be done. */
    fun send(parcel: Parcel, app: Chat)

    /** Opens a page in the browser, or in the app that it belongs to. False when nothing can. */
    fun open(url: String): Boolean

    /** Opens the phone's print window. [make] writes the PDF for the paper that is chosen there. False when this phone can't print. */
    fun print(name: String, make: (Paper) -> ByteArray): Boolean

    /** How this app replaces itself, or null where only a store may do that. */
    val updates: Updates? get() = null
}

enum class Chat { WHATSAPP, EMAIL }

/** A PDF with the words that go with it. [subject] and [email] are only for the mail app. */
class Parcel(val name: String, val pdf: ByteArray, val text: String, val subject: String, val email: String)

/** How wide and high a photo of an item is stored. */
const val PHOTO_SIDE = 320

/** The longest side of a photo of a paper, and how good it is. It gets smaller until it takes little enough room. */
const val PAPER_SIDE = 1100
const val PAPER_QUALITY = 55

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

    override suspend fun seal(text: String, secret: String) =
        withContext(Dispatchers.Default) { platform.seal(text.encodeToByteArray(), secret)?.let { Base64.encode(it) } }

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

    suspend fun thumbnail(photo: ByteArray): String = withContext(Dispatchers.Default) {
        "data:image/jpeg;base64," + Base64.encode(requireNotNull(platform.thumbnail(photo)) { "That photo can't be read" })
    }

    suspend fun paperPhoto(photo: ByteArray): String = withContext(Dispatchers.Default) {
        val start = "data:image/jpeg;base64,"
        start + Base64.encode(requireNotNull(platform.paper(photo, (MAX_PHOTO - start.length) / 4 * 3)) { "That photo can't be read" })
    }

    fun share(name: String, type: String, content: ByteArray, done: () -> Unit = {}) = platform.share(name, type, content, done)

    fun shareText(text: String, done: () -> Unit = {}) = platform.shareText(text, done)

    fun send(parcel: Parcel, app: Chat) = platform.send(parcel, app)

    fun open(url: String) = platform.open(url)

    fun print(name: String, make: (Paper) -> ByteArray) = platform.print(name, make)

    val updates get() = platform.updates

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

/** Writes a text so that it can be a part of an address. */
internal fun forUrl(text: String) = text.encodeToByteArray().joinToString("") { b ->
    val c = (b.toInt() and 0xff).toChar()
    if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-_.~") "$c" else "%" + b.toHexString(HexFormat.UpperCase)
}

private fun dayOf(at: Long) = Instant.fromEpochMilliseconds(at).toLocalDateTime(TimeZoneContext.System.currentTimeZone()).date

/** Midnight at the start of the day [days] after the day of [at], where the phone is. */
fun startOfDay(at: Long, days: Int = 0): Long =
    dayOf(at).plus(days, DateTimeUnit.DAY).atStartOfDayIn(TimeZoneContext.System.currentTimeZone()).toEpochMilliseconds()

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
