package mii

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.*
import android.media.ExifInterface
import android.os.Build
import android.util.Size
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import androidx.camera.core.*
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.*
import com.google.zxing.common.HybridBinarizer
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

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

    override fun share(name: String, type: String, content: ByteArray, done: () -> Unit) {
        // Only the last one is kept: the app that it went to has read it by the time there is another.
        val folder = File(context.cacheDir, "sent").apply { deleteRecursively(); mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.sent", File(folder, name).apply { writeBytes(content) })
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        choose(send, name, done)
    }

    override fun shareText(text: String, done: () -> Unit) = choose(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null, done)

    /** Android only tells that an app was chosen, not what became of it there. */
    private fun choose(send: Intent, title: String?, done: () -> Unit) {
        val chosen = "${context.packageName}.CHOSEN"
        listening?.let(context::unregisterReceiver)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(from: Context, intent: Intent) = done()
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(chosen), ContextCompat.RECEIVER_NOT_EXPORTED)
        listening = receiver
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val tell = PendingIntent.getBroadcast(context, 0, Intent(chosen).setPackage(context.packageName), flags)
        context.startActivity(Intent.createChooser(send, title, tell.intentSender).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private var listening: BroadcastReceiver? = null
}

@Composable
actual fun photoPicker(then: (ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let(then)
    }
    return { launcher.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly)) }
}

@Composable
actual fun filePicker(then: (ByteArray) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        if (uri != null) context.contentResolver.openInputStream(uri)?.use { it.readBytes() }?.let(then)
    }
    // Any kind, because a backup that came through a chat may have lost what it is.
    return { launcher.launch(arrayOf("*/*")) }
}

/** The kinds of barcode on goods. */
private val KINDS = listOf(
    BarcodeFormat.EAN_13, BarcodeFormat.EAN_8, BarcodeFormat.UPC_A, BarcodeFormat.UPC_E, BarcodeFormat.CODE_128, BarcodeFormat.CODE_39, BarcodeFormat.ITF, BarcodeFormat.QR_CODE,
)

/** Finds a barcode in the brightness of a picture, also when the phone or the barcode is turned a quarter. */
class BarcodeReader {
    private val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to KINDS, DecodeHintType.TRY_HARDER to true)) }

    fun read(bright: ByteArray, width: Int, height: Int): String? {
        val turned = ByteArray(width * height)
        for (y in 0 until height) for (x in 0 until width) turned[x * height + height - 1 - y] = bright[y * width + x]
        return find(PlanarYUVLuminanceSource(bright, width, height, 0, 0, width, height, false))
            ?: find(PlanarYUVLuminanceSource(turned, height, width, 0, 0, height, width, false))
    }

    private fun find(picture: LuminanceSource): String? = try {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(picture))).text
    } catch (e: ReaderException) {
        null
    } finally {
        reader.reset()
    }
}

@Composable
actual fun Camera(modifier: Modifier, found: (String) -> Unit, problem: (String) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(RequestPermission()) { if (it) allowed = true else problem(NO_CAMERA_ALLOWED) }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    if (!allowed) return
    val latest by rememberUpdatedState(found)
    val view = remember { PreviewView(context).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner) {
        val main = ContextCompat.getMainExecutor(context)
        val worker = Executors.newSingleThreadExecutor()
        val coming = ProcessCameraProvider.getInstance(context)
        var gone = false
        var uses = emptyArray<UseCase>()
        coming.addListener({
            if (!gone) try {
                val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
                val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(1280, 720), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build()
                val pictures = ImageAnalysis.Builder().setResolutionSelector(size).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                val reader = BarcodeReader()
                pictures.setAnalyzer(worker) { image ->
                    val code = image.use { reader.read(it.brightness(), it.width, it.height) }
                    if (code != null) main.execute { if (!gone) latest(code) }
                }
                uses = arrayOf(preview, pictures)
                coming.get().bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, *uses)
            } catch (e: Exception) {
                problem("No camera was found.")
            }
        }, main)
        onDispose {
            gone = true
            if (uses.isNotEmpty()) coming.get().unbind(*uses)
            worker.shutdown()
        }
    }
    AndroidView({ view }, modifier)
}

/** The rows of the picture without what the camera may have put behind each. */
private fun ImageProxy.brightness(): ByteArray {
    val plane = planes[0]
    val bytes = ByteArray(width * height)
    for (y in 0 until height) {
        plane.buffer.position(y * plane.rowStride)
        plane.buffer.get(bytes, y * width, width)
    }
    return bytes
}
