package mii

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.media.ExifInterface
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File

class Android(private val context: Context) : JavaPlatform() {
    override val name = "Android"
    override val database: String = context.getDatabasePath("mii.db").apply { parentFile?.mkdirs() }.path

    override fun thumbnail(photo: ByteArray): ByteArray? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo, 0, photo.size, size)
        val side = minOf(size.outWidth, size.outHeight)
        if (side <= 0) return null
        // A photo of a new phone would take 200 MB in full, so it is read smaller, but never smaller than needed.
        val options = BitmapFactory.Options().apply { inSampleSize = (side / PHOTO_SIDE).coerceAtLeast(1).takeHighestOneBit() }
        val whole = BitmapFactory.decodeByteArray(photo, 0, photo.size, options) ?: return null
        // The camera stores how it was held, and doesn't turn the picture itself.
        val turned = when (runCatching { ExifInterface(photo.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val small = Bitmap.createBitmap(PHOTO_SIDE, PHOTO_SIDE, Bitmap.Config.ARGB_8888)
        val crop = minOf(whole.width, whole.height)
        val x = (whole.width - crop) / 2
        val y = (whole.height - crop) / 2
        Canvas(small).apply {
            drawColor(Color.WHITE)
            rotate(turned, PHOTO_SIDE / 2f, PHOTO_SIDE / 2f)
            drawBitmap(whole, Rect(x, y, x + crop, y + crop), Rect(0, 0, PHOTO_SIDE, PHOTO_SIDE), Paint(Paint.FILTER_BITMAP_FLAG))
        }
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 75, it) }.toByteArray()
    }

    override fun share(name: String, type: String, content: ByteArray) {
        // Only the last one is kept: the app that it went to has read it by the time there is another.
        val folder = File(context.cacheDir, "sent").apply { deleteRecursively(); mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.sent", File(folder, name).apply { writeBytes(content) })
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        context.startActivity(Intent.createChooser(send, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

@Composable
actual fun photoPicker(then: (ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let(then)
    }
    return { launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
}
