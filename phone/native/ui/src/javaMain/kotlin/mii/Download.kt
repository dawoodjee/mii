package mii

import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** True when [file] is exactly what the server promised. */
internal fun Update.isIn(file: File): Boolean {
    if (file.length() != size) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { from ->
        val some = ByteArray(65_536)
        while (true) { val n = from.read(some); if (n < 0) break; digest.update(some, 0, n) }
    }
    return digest.digest().toHexString() == sha256
}

/** Puts the file at [url] into [to], which is only there once it is whole and right. [stopped] is asked all the time. */
internal fun Update.download(url: String, to: File, stopped: () -> Boolean = { false }, progress: (Float) -> Unit) {
    val part = File(to.path + ".part")
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        // The address is known, so being sent elsewhere is never right.
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 20_000
        connection.readTimeout = 30_000
        if (connection.responseCode != 200) throw NoUpdate("The update is not there now. Try again later.")
        var got = 0L
        var shown = -1L
        connection.inputStream.use { from ->
            part.outputStream().use { out ->
                val some = ByteArray(65_536)
                while (true) {
                    val n = from.read(some)
                    if (n < 0 || stopped()) break
                    got += n
                    if (got > size) break
                    out.write(some, 0, n)
                    if (got * 100 / size != shown) { shown = got * 100 / size; progress(got.toFloat() / size) }
                }
            }
        }
        if (stopped()) return
        if (!isIn(part)) throw NoUpdate(if (got < size) "The download stopped halfway. Try again." else "The download is damaged. Try again.")
        to.delete()
        if (!part.renameTo(to)) throw IOException()
    } catch (e: IOException) {
        throw NoUpdate("The download stopped. Check your connection and the free space, then try again.")
    } finally {
        part.delete()
        connection.disconnect()
    }
}
