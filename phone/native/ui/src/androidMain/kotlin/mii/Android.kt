package mii

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.*
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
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
import java.util.UUID
import java.util.concurrent.Executors

class Android(private val context: Context) : JavaPlatform() {
    override val name = "Android"
    override val updates = AndroidUpdates(context)
    override val database: String = context.getDatabasePath("mii.db").apply { parentFile?.mkdirs() }.path

    override fun thumbnail(photo: ByteArray): ByteArray? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo, 0, photo.size, size)
        val side = minOf(size.outWidth, size.outHeight)
        if (side <= 0) return null
        // A photo of a new phone would take 200 MB in full, so it is read smaller, but never smaller than needed.
        val options = BitmapFactory.Options().apply { inSampleSize = (side / PHOTO_SIDE).coerceAtLeast(1).takeHighestOneBit() }
        val whole = BitmapFactory.decodeByteArray(photo, 0, photo.size, options) ?: return null
        val turned = turnOf(photo)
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

    override fun paper(photo: ByteArray, most: Int): ByteArray? {
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(photo, 0, photo.size, size)
        val long = maxOf(size.outWidth, size.outHeight)
        if (long <= 0) return null
        val whole = BitmapFactory.decodeByteArray(photo, 0, photo.size, BitmapFactory.Options().apply { inSampleSize = (long / PAPER_SIDE).coerceAtLeast(1).takeHighestOneBit() }) ?: return null
        val turned = turnOf(photo)
        var side = PAPER_SIDE
        while (true) {
            val scale = minOf(1f, side.toFloat() / maxOf(whole.width, whole.height))
            val turn = Matrix().apply { postScale(scale, scale); postRotate(turned) }
            val jpeg = ByteArrayOutputStream().also { Bitmap.createBitmap(whole, 0, 0, whole.width, whole.height, turn, true).compress(Bitmap.CompressFormat.JPEG, PAPER_QUALITY, it) }.toByteArray()
            if (jpeg.size <= most) return jpeg
            side = side * 4 / 5
        }
    }

    /** The camera stores how it was held, and doesn't turn the picture itself. */
    private fun turnOf(photo: ByteArray) = when (runCatching { ExifInterface(photo.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)) {
        ExifInterface.ORIENTATION_ROTATE_90 -> 90f
        ExifInterface.ORIENTATION_ROTATE_180 -> 180f
        ExifInterface.ORIENTATION_ROTATE_270 -> 270f
        else -> 0f
    }

    /** The file as another app may read it. Each has a folder of its own, because bills go out one right after the other. */
    private fun sending(name: String, type: String, content: ByteArray): Intent {
        val all = File(context.cacheDir, "sent")
        all.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 3_600_000 }?.forEach { it.deleteRecursively() }
        val folder = File(all, UUID.randomUUID().toString()).apply { mkdirs() }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.sent", File(folder, name).apply { writeBytes(content) })
        val send = Intent(Intent.ACTION_SEND).setType(type).putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(name, uri)
        return send
    }

    override fun share(name: String, type: String, content: ByteArray, done: () -> Unit) = choose(sending(name, type, content), name, done)

    override fun send(parcel: Parcel, app: Chat) {
        fun intent() = sending(parcel.name, "application/pdf", parcel.pdf).putExtra(Intent.EXTRA_TEXT, parcel.text).putExtra(Intent.EXTRA_SUBJECT, parcel.subject)
            .apply { if (parcel.email.isNotEmpty()) putExtra(Intent.EXTRA_EMAIL, arrayOf(parcel.email)) }
        val ready = when (app) {
            Chat.WHATSAPP -> WHATSAPPS.filter(::isHere).map { intent().setPackage(it) }.let { found ->
                // With both WhatsApps on the phone, only the person knows which one the shop uses.
                if (found.size > 1) Intent.createChooser(found[0], parcel.name).putExtra(Intent.EXTRA_INITIAL_INTENTS, found.drop(1).toTypedArray()) else found.firstOrNull()
            }
            // Only mail apps answer to this address.
            Chat.EMAIL -> intent().apply { selector = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")) }
        }
        if (ready == null || !start(ready)) choose(intent(), parcel.name) {}
    }

    private fun isHere(app: String) = try {
        context.packageManager.getPackageInfo(app, 0)
        true
    } catch (e: PackageManager.NameNotFoundException) {
        false
    }

    private fun start(intent: Intent) = try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }

    override fun open(url: String) = start(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    /** The window on the screen, because Android prints only from one. */
    private var window: Activity? = null

    init {
        (context.applicationContext as? Application)?.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { window = activity }
            override fun onActivityResumed(activity: Activity) { window = activity }
            override fun onActivityDestroyed(activity: Activity) { if (window === activity) window = null }
            override fun onActivityCreated(activity: Activity, saved: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
    }

    override fun print(name: String, make: (Paper) -> ByteArray): Boolean {
        val printer = window?.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return false
        printer.print(name, Printout(name, make), null)
        return true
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

/** The one that most people have, and the one for shops. */
private val WHATSAPPS = listOf("com.whatsapp", "com.whatsapp.w4b")

/** Writes the PDF again for each paper that is tried in the print window: a large sheet, or the roll of a receipt printer. */
private class Printout(private val name: String, private val make: (Paper) -> ByteArray) : PrintDocumentAdapter() {
    private var pdf = ByteArray(0)

    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, cancel: CancellationSignal, then: LayoutResultCallback, extras: Bundle?) {
        val size = new.mediaSize ?: PrintAttributes.MediaSize.ISO_A4
        fun points(mils: Int) = mils * 72 / 1000
        try {
            val next = make(Paper(points(size.widthMils), points(size.heightMils)))
            val same = next.contentEquals(pdf)
            pdf = next
            val info = PrintDocumentInfo.Builder("$name.pdf").setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build()
            then.onLayoutFinished(info, !same)
        } catch (e: Exception) {
            then.onLayoutFailed("This can't be printed")
        }
    }

    override fun onWrite(pages: Array<out PageRange>, to: ParcelFileDescriptor, cancel: CancellationSignal, then: WriteResultCallback) = try {
        ParcelFileDescriptor.AutoCloseOutputStream(to).use { it.write(pdf) }
        then.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
    } catch (e: java.io.IOException) {
        then.onWriteFailed("This can't be printed")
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
