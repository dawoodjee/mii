package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.*
import org.w3c.files.File
import kotlin.js.Date
import kotlin.js.Promise

private val crypto: dynamic get() = window.asDynamic().crypto

fun newId(): String = crypto.randomUUID() as String

private fun hex(buffer: dynamic): String =
    js("Array.from(new Uint8Array(buffer), function (b) { return b.toString(16).padStart(2, '0') }).join('')") as String

suspend fun hashPin(pin: String, salt: String): String {
    val encoder = js("new TextEncoder()")
    val key = (crypto.subtle.importKey("raw", encoder.encode(pin), "PBKDF2", false, arrayOf("deriveBits")) as Promise<dynamic>).await()
    val how: dynamic = js("({ name: 'PBKDF2', hash: 'SHA-256', iterations: 200000 })")
    how.salt = encoder.encode(salt)
    return hex((crypto.subtle.deriveBits(how, key, 256) as Promise<dynamic>).await())
}

private fun two(n: Int) = n.toString().padStart(2, '0')

fun localDateTime(at: Long): Pair<String, String> = Date(at.toDouble()).let {
    "${it.getFullYear()}-${two(it.getMonth() + 1)}-${two(it.getDate())}" to
        "${two(it.getHours())}:${two(it.getMinutes())}:${two(it.getSeconds())}"
}

/** Midnight at the start of the day [days] after the day of [at], in the phone's time zone. */
fun startOfDay(at: Long, days: Int = 0): Long =
    Date(at.toDouble()).let { Date(it.getFullYear(), it.getMonth(), it.getDate() + days).getTime().toLong() }

fun startOfToday(): Long = startOfDay(Date.now().toLong())

/** Shrinks a photo to a small square so the database stays light. */
suspend fun thumbnail(file: File): String {
    val bitmap = (window.asDynamic().createImageBitmap(file) as Promise<dynamic>).await()
    val side = 320
    val canvas = document.createElement("canvas") as HTMLCanvasElement
    canvas.width = side
    canvas.height = side
    val crop = minOf(bitmap.width as Int, bitmap.height as Int)
    val x = (bitmap.width as Int - crop) / 2
    val y = (bitmap.height as Int - crop) / 2
    canvas.getContext("2d").asDynamic().drawImage(bitmap, x, y, crop, crop, 0, 0, side, side)
    return canvas.toDataURL("image/jpeg", 0.75)
}

/** A photo of a paper: large enough to read, and small enough to share over a slow connection. */
suspend fun paperPhoto(file: File): String {
    val bitmap = (window.asDynamic().createImageBitmap(file) as Promise<dynamic>).await()
    val wide = bitmap.width as Int
    val high = bitmap.height as Int
    var side = 1100
    while (true) {
        val scale = minOf(1.0, side.toDouble() / maxOf(wide, high))
        val canvas = document.createElement("canvas") as HTMLCanvasElement
        canvas.width = maxOf(1, (wide * scale).toInt())
        canvas.height = maxOf(1, (high * scale).toInt())
        canvas.getContext("2d").asDynamic().drawImage(bitmap, 0, 0, canvas.width, canvas.height)
        val image = canvas.toDataURL("image/jpeg", 0.55)
        if (image.length <= MAX_PHOTO) return image
        side = side * 4 / 5
    }
}

private fun plain(value: Any?): dynamic = when (value) {
    is Map<*, *> -> {
        val o: dynamic = js("({})")
        for ((k, v) in value) o[k as String] = plain(v)
        o
    }
    is List<*> -> value.map { plain(it) }.toTypedArray()
    is Long -> value.toDouble()
    else -> value
}

private fun value(v: dynamic): Any? = when {
    v == null -> null
    js("Array.isArray(v)") as Boolean -> (v as Array<dynamic>).map { value(it) }
    jsTypeOf(v) == "object" -> docFrom(v)
    else -> v as Any
}

/** A record that came as JSON. */
fun docFrom(o: dynamic): Doc = (js("Object.keys(o)") as Array<String>).associateWith { value(o[it]) }

fun toJson(value: Any?): String = JSON.stringify(plain(value))

/** Shares a short text, for a chat, or downloads it as a file. False if the person closed the share sheet. */
suspend fun sendText(name: String, text: String): Boolean {
    val nav = window.navigator.asDynamic()
    if (nav.share == undefined) return saveFile(name, "text/plain", text)
    val share: dynamic = js("({})")
    share.text = text
    return try {
        (nav.share(share) as Promise<Any?>).await()
        true
    } catch (e: Throwable) {
        if (e.asDynamic().name == "AbortError") false else saveFile(name, "text/plain", text)
    }
}

/**
 * Sends a message with the phone's share sheet, or with WhatsApp in the browser where there is none. False when the
 * browser wants another tap first, because too much time went by since the last one.
 */
suspend fun sendMessage(text: String): Boolean {
    val nav = window.navigator.asDynamic()
    if (nav.share == undefined) return window.open("https://wa.me/?text=" + js("encodeURIComponent(text)") as String, "_blank") != null
    val share: dynamic = js("({})")
    share.text = text
    return try {
        (nav.share(share) as Promise<Any?>).await()
        true
    } catch (e: Throwable) {
        e.asDynamic().name != "NotAllowedError"
    }
}

enum class Shared { DONE, CLOSED, TAP_AGAIN, NOT_HERE }

/** Shares a file with a message through the phone's share sheet. Some apps only take one of the two. */
suspend fun shareFile(name: String, type: String, content: ByteArray, text: String, title: String): Shared {
    val file: dynamic = js("new File([content], name, { type: type })")
    val share: dynamic = js("({ files: [file] })")
    val nav = window.navigator.asDynamic()
    if (nav.canShare == undefined || !(nav.canShare(share) as Boolean)) return Shared.NOT_HERE
    share.text = text
    share.title = title
    return try {
        (nav.share(share) as Promise<dynamic>).await()
        Shared.DONE
    } catch (e: Throwable) {
        when (e.asDynamic().name) { "AbortError" -> Shared.CLOSED; "NotAllowedError" -> Shared.TAP_AGAIN; else -> Shared.NOT_HERE }
    }
}

private suspend fun keyFrom(secret: String): dynamic {
    val hash = (crypto.subtle.digest("SHA-256", js("new TextEncoder()").encode(secret)) as Promise<dynamic>).await()
    return (crypto.subtle.importKey("raw", hash, "AES-GCM", false, arrayOf("encrypt", "decrypt")) as Promise<dynamic>).await()
}

/** See [Device.seal]. */
suspend fun seal(text: String, secret: String): String {
    val start = crypto.getRandomValues(js("new Uint8Array(12)"))
    val how: dynamic = js("({ name: 'AES-GCM' })")
    how.iv = start
    val locked = (crypto.subtle.encrypt(how, keyFrom(secret), js("new TextEncoder()").encode(text)) as Promise<dynamic>).await()
    return js("btoa(Array.from(start).concat(Array.from(new Uint8Array(locked))).map(function (b) { return String.fromCharCode(b) }).join(''))") as String
}

/** Opens what [seal] locked. Fails when the secret is not the right one, or when something was changed. */
suspend fun unseal(sealed: String, secret: String): String {
    val bytes: dynamic = js("Uint8Array.from(atob(sealed), function (c) { return c.charCodeAt(0) })")
    val how: dynamic = js("({ name: 'AES-GCM' })")
    how.iv = bytes.slice(0, 12)
    val open = (crypto.subtle.decrypt(how, keyFrom(secret), bytes.slice(12)) as Promise<dynamic>).await()
    return js("new TextDecoder()").decode(open) as String
}

/**
 * Opens the share sheet where there is one that takes the file (phones), otherwise downloads it, and then calls
 * [downloaded]. False if the person closed the share sheet.
 */
suspend fun saveFile(name: String, type: String, content: Any, downloaded: () -> Unit = {}): Boolean {
    val file: dynamic = js("new File([content], name, { type: type })")
    val share: dynamic = js("({ files: [file] })")
    val nav = window.navigator.asDynamic()
    if (nav.canShare != undefined && nav.canShare(share) as Boolean) {
        try {
            (nav.share(share) as Promise<dynamic>).await()
            return true
        } catch (e: Throwable) {
            if (e.asDynamic().name == "AbortError") return false
            // The phone refused to open the share sheet, so download the file instead.
        }
    }
    val url = js("URL.createObjectURL(file)") as String
    val a = document.createElement("a") as HTMLAnchorElement
    a.href = url
    a.download = name
    a.click()
    window.setTimeout({ js("URL.revokeObjectURL(url)") }, 10_000)
    downloaded()
    return true
}
