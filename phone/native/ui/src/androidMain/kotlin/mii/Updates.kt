package mii

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext

/** Android checks the package, the version and the key again when it installs. Looking first means nobody is asked to install what would fail. */
class AndroidUpdates(private val context: Context) : Updates {
    override val app: String = context.packageName
    override val version: Long get() = PackageInfoCompat.getLongVersionCode(context.packageManager.getPackageInfo(app, 0))

    /** In the app's own storage, where no other app can change it. */
    private val folder = File(context.cacheDir, "updates")
    private fun file(update: Update) = File(folder, "mii-${update.code}.apk")

    init {
        // What was installed since is not needed any more.
        folder.listFiles()?.filter { (it.name.removeSurrounding("mii-", ".apk").toLongOrNull() ?: 0) <= version }?.forEach { it.delete() }
    }

    override suspend fun fetch(update: Update, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        folder.mkdirs()
        val file = file(update)
        folder.listFiles()?.filter { it != file }?.forEach { it.delete() }
        if (!update.isIn(file)) update.download(SERVER + update.path, file, { !isActive }, progress)
        ensureActive()
        problemWith(file, update.code)?.let { file.delete(); throw NoUpdate(it) }
        progress(1f)
    }

    /** Why this file can't replace this app, or null. */
    fun problemWith(file: File, code: Long): String? {
        val new = read(file)
        return when {
            new == null || new.packageName != app -> "The download is not this app."
            PackageInfoCompat.getLongVersionCode(new).let { it != code || it <= version } -> "The download is not a newer version."
            !signedAlike(new) -> "The download is signed with another key, so it can't replace this app."
            else -> null
        }
    }

    private fun read(file: File): PackageInfo? {
        val packages = context.packageManager
        // Some versions of Android only read the old field from a file.
        return packages.getPackageArchiveInfo(file.path, KEYS)?.takeIf { it.keys().isNotEmpty() }
            ?: @Suppress("DEPRECATION") packages.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES)
    }

    private fun signedAlike(new: PackageInfo): Boolean {
        val mine = context.packageManager.getPackageInfo(app, KEYS).keys()
        val theirs = new.keys()
        return mine.isNotEmpty() && mine == theirs
    }

    @Suppress("DEPRECATION")
    private fun PackageInfo.keys(): Set<Signature> = (if (Build.VERSION.SDK_INT >= 28) signingInfo?.apkContentsSigners ?: signatures else signatures).orEmpty().toSet()

    override fun install(update: Update): Boolean {
        val file = file(update)
        if (file.length() != update.size) return false
        val uri = FileProvider.getUriForFile(context, "$app.sent", file)
        val show = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            // Android itself asks the first time whether this app may install, and then goes on.
            context.startActivity(show)
            true
        } catch (e: ActivityNotFoundException) {
            false
        }
    }

    private companion object {
        @Suppress("DEPRECATION")
        val KEYS = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    }
}
