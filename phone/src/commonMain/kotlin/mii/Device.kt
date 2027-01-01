package mii

/** What the server answered: the HTTP status and the text that came with it. */
class Reply(val status: Int, val text: String)

/**
 * What the till needs from the phone or browser that it runs on. All of it is called from one thread, the one that the
 * screens are on.
 */
interface Device {
    /** "iPhone", "iPad" or "Android", or null when it is something else. */
    val name: String?

    /** The time zone, such as "Africa/Lusaka". */
    val zone: String

    /** True while the app is on screen. */
    val visible: Boolean

    /** True where a shop may only be used while it is shared: a browser on a computer can lose what it keeps. */
    val mustShare: Boolean get() = false

    fun now(): Long
    fun newId(): String

    /** The date and the time of day where the phone is, as ERPNext writes them. */
    fun dateTime(at: Long): Pair<String, String>

    /** PBKDF2 with SHA-256 and 200,000 rounds, 256 bits as hex. The same everywhere, so that a stored PIN stays valid. */
    suspend fun hashPin(pin: String, salt: String): String

    /**
     * Locks [text] with AES-256-GCM. The key is the SHA-256 of [secret], which belongs to one link. The result is the
     * 12 bytes that GCM starts from, followed by what it wrote and its tag, as base64. Those 12 bytes have to be new and
     * random each time, because a live bill is locked with the same key again. Null where this can't be done yet.
     */
    suspend fun seal(text: String, secret: String): String? = null

    /** Runs the statements as one transaction and returns the rows of each. Nothing may be lost once this has returned. */
    suspend fun sql(statements: List<Sql>): List<List<List<Any?>>>

    /** Sends [body] to one of the methods in mii/api.py. Null when there is no connection, or no answer within a minute. */
    suspend fun post(method: String, token: String?, body: String): Reply?

    /** Writes maps, lists, texts, numbers and booleans as JSON. */
    fun toJson(value: Any?): String

    /** Reads a JSON object. A whole number must not come back as a fraction, because revisions are compared as text. */
    fun fromJson(text: String): Doc

    /** Runs [block] once all earlier ones are done, and passes on its failure. Taps and the server's news take turns this way. */
    suspend fun inTurn(block: suspend () -> Unit)

    /** Runs [action] after [wait] milliseconds, unless the function it returns is called before. */
    fun later(wait: Int, action: () -> Unit): () -> Unit

    /** Starts [block]. A failure goes to [onError]. */
    fun start(onError: (Throwable) -> Unit, block: suspend () -> Unit)
}
