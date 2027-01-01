package mii

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

// Android only: a newer app that the server offers (mii/android.py), for a phone that got its app from there and not from a store.

/** A newer version. [path] is where its file is on [SERVER], and the file has to be exactly [size] bytes with this [sha256]. */
class Update(val code: Long, val name: String, val notes: String, val path: String, val size: Long, val sha256: String)

/** What a phone needs to replace its own app. */
interface Updates {
    /** The app's permanent name, such as "com.adawoodjee.mii". */
    val app: String
    /** Counts up with each version. */
    val version: Long

    /** Downloads the file, unless it is here already, and makes sure that it is this app, newer and signed by the same key. [progress] goes to 1. */
    suspend fun fetch(update: Update, progress: (Float) -> Unit)

    /** Opens Android's own window, which asks the person. False when the file is gone or nothing can open it. */
    fun install(update: Update): Boolean
}

/** Why an update did not work, in words for the person. */
class NoUpdate(message: String) : Exception(message)

private const val MAX_APK = 150_000_000L // also in mii/android.py

/** What the server said, or null when there is nothing newer than [version] or it makes no sense. The file can only come from [SERVER]. */
internal fun updateFrom(answer: Doc, version: Long): Update? {
    val code = (answer["code"] as? Number)?.toLong() ?: return null
    val size = (answer["size"] as? Number)?.toLong() ?: return null
    val (name, path, sha) = listOf("name", "path", "sha256").map { answer[it] as? String ?: return null }
    val right = code > version && size in 1..MAX_APK && Regex("""[\w.+-]{1,30}""").matches(name) &&
        Regex("""/files/[A-Za-z0-9._~%-]+""").matches(path) && Regex("[0-9a-f]{64}").matches(sha)
    return if (right) Update(code, name, (answer["notes"] as? String).orEmpty().trim().take(500), path, size, sha) else null
}

/** Asks the server for something newer. Fails when there is no answer. */
internal suspend fun Phone.findUpdate(mine: Updates): Update? {
    val reply = post("android_update", null, toJson(mapOf("app" to mine.app, "version" to mine.version)))
    if (reply?.status != 200) throw NoUpdate("No connection.")
    return updateFrom(fromJson(reply.text)["message"] as? Doc ?: return null, mine.version)
}

/** Small, and only on the page that is not for selling. */
@Composable
internal fun UpdatePill(app: App) {
    val update = app.update ?: return
    val done = app.updating
    Pill(if (done == null) "↑ ${update.name}" else "↑ ${percent(done)}", on = true, label = if (done == null) "Update to ${update.name}" else "Updating, ${percent(done)}") { app.showUpdate() }
}

private fun percent(done: Float) = "${(done * 100).toInt()}%"

internal fun App.showUpdate() = show("Update Mii") { close ->
    val update = update
    if (update == null) {
        Say("This is the newest version.")
        return@show Pill("OK", Modifier.fillMaxWidth(), strong = true) { close() }
    }
    Say("$APP_VERSION → ${update.name}", bold = true)
    if (update.notes.isNotEmpty()) Say(update.notes)
    Note("${(update.size + 999_999) / 1_000_000} MB. Your sales stay. Android asks before it installs.")
    val done = updating
    if (done != null) {
        Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(Moss.pill).semantics { progressBarRangeInfo = ProgressBarRangeInfo(done, 0f..1f) }) {
            Box(Modifier.fillMaxWidth(done).fillMaxHeight().background(Moss.strong))
        }
        Note("${percent(done)}. You can go on selling.")
    }
    updateProblem?.let { Say(it) }
    Pill(if (done != null) "Downloading…" else if (updateHere) "Install" else "Update", Modifier.fillMaxWidth(), strong = true, enabled = done == null) { getUpdate() }
    Link(if (done == null) "Later" else "Hide", Modifier.fillMaxWidth()) { close() }
}
