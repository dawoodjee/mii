package mii

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.viewinterop.UIKitView
import androidx.compose.ui.window.ComposeUIViewController
import kotlin.coroutines.resume
import kotlinx.cinterop.*
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.*
import platform.CoreCrypto.*
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGRectZero
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.*
import platform.PhotosUI.*
import platform.UIKit.*
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import platform.darwin.dispatch_queue_create

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal object Ios : Platform {
    override val name = if (UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad) "iPad" else "iPhone"

    override val database: String by lazy {
        val folder = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, true).first() as String
        NSFileManager.defaultManager.createDirectoryAtPath(folder, true, null, null)
        "$folder/mii.db"
    }

    override fun pbkdf2(password: String, salt: String, rounds: Int): ByteArray {
        val from = salt.encodeToByteArray().asUByteArray()
        val key = UByteArray(32)
        val status = from.usePinned { s ->
            key.usePinned { k ->
                CCKeyDerivationPBKDF(
                    kCCPBKDF2, password, password.encodeToByteArray().size.convert(), s.addressOf(0), from.size.convert(),
                    kCCPRFHmacAlgSHA256, rounds.convert(), k.addressOf(0), key.size.convert(),
                )
            }
        }
        check(status == kCCSuccess) { "Can't check the PIN" }
        return key.asByteArray()
    }

    /** Apple has this only for Swift: see Seal.swift. */
    var locker: ((NSData, String) -> NSData?)? = null

    override fun seal(text: ByteArray, secret: String): ByteArray? = locker?.invoke(text.toData(), secret)?.toBytes()

    private val session = NSURLSession.sessionWithConfiguration(NSURLSessionConfiguration.ephemeralSessionConfiguration)

    override suspend fun post(url: String, headers: Map<String, String>, body: String): Reply? = suspendCancellableCoroutine { then ->
        val request = NSMutableURLRequest(NSURL(string = url))
        request.setHTTPMethod("POST")
        request.setTimeoutInterval(60.0)
        for ((name, value) in headers) request.setValue(value, forHTTPHeaderField = name)
        request.setHTTPBody(body.encodeToByteArray().toData())
        val task = session.dataTaskWithRequest(request) { data, response, _ ->
            val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt()
            val text = data?.toBytes()?.decodeToString() ?: ""
            then.resume(status?.let { Reply(it, text) })
        }
        then.invokeOnCancellation { task.cancel() }
        task.resume()
    }

    override fun thumbnail(photo: ByteArray): ByteArray? {
        val whole = UIImage.imageWithData(photo.toData()) ?: return null
        val side = PHOTO_SIDE.toDouble()
        val (width, height) = whole.size.useContents { width to height }
        val scale = side / minOf(width, height)
        val format = UIGraphicsImageRendererFormat.defaultFormat().apply { this.scale = 1.0; opaque = true }
        // UIImage turns the photo the way the phone was held.
        val small = UIGraphicsImageRenderer(CGSizeMake(side, side), format).imageWithActions {
            whole.drawInRect(CGRectMake((side - width * scale) / 2, (side - height * scale) / 2, width * scale, height * scale))
        }
        return UIImageJPEGRepresentation(small, 0.75)?.toBytes()
    }

    override fun paper(photo: ByteArray, most: Int): ByteArray? {
        val whole = UIImage.imageWithData(photo.toData()) ?: return null
        val (width, height) = whole.size.useContents { width to height }
        val format = UIGraphicsImageRendererFormat.defaultFormat().apply { this.scale = 1.0; opaque = true }
        var side = PAPER_SIDE.toDouble()
        while (true) {
            val scale = minOf(1.0, side / maxOf(width, height))
            val small = UIGraphicsImageRenderer(CGSizeMake(width * scale, height * scale), format).imageWithActions { whole.drawInRect(CGRectMake(0.0, 0.0, width * scale, height * scale)) }
            val jpeg = UIImageJPEGRepresentation(small, PAPER_QUALITY / 100.0)?.toBytes() ?: return null
            if (jpeg.size <= most) return jpeg
            side *= .8
        }
    }

    override fun share(name: String, type: String, content: ByteArray, done: () -> Unit) {
        send(listOf(file(name, content)), "", done)
    }

    private fun file(name: String, content: ByteArray) = NSURL.fileURLWithPath(NSTemporaryDirectory() + name).also { content.toData().writeToURL(it, true) }

    override fun shareText(text: String, done: () -> Unit) = send(listOf(text), "", done)

    /** An iPhone lets no app hand a file to one that it names, so the person taps WhatsApp or Mail in the panel. */
    override fun send(parcel: Parcel, app: Chat) = send(listOf(file(parcel.name, parcel.pdf), parcel.text), parcel.subject) {}

    override fun open(url: String): Boolean {
        val address = NSURL.URLWithString(url) ?: return false
        UIApplication.sharedApplication.openURL(address, emptyMap<Any?, Any>(), null)
        return true
    }

    override fun print(name: String, make: (Paper) -> ByteArray): Boolean {
        if (!UIPrintInteractionController.isPrintingAvailable()) return false
        val panel = UIPrintInteractionController.sharedPrintController()
        panel.printInfo = UIPrintInfo.printInfo().apply { jobName = name; outputType = UIPrintInfoOutputType.UIPrintInfoOutputGrayscale }
        // The paper is only known once it prints, and the printer makes this fit.
        panel.printingItem = make(Paper(595, 842)).toData()
        val top = topController() ?: return false
        if (UIDevice.currentDevice.userInterfaceIdiom == UIUserInterfaceIdiomPad) {
            val middle = top.view.bounds.useContents { CGRectMake(size.width / 2, size.height / 2, 1.0, 1.0) }
            return panel.presentFromRect(middle, top.view, true, null)
        }
        return panel.presentAnimated(true, null)
    }

    private fun send(what: List<Any>, subject: String, done: () -> Unit) {
        val panel = UIActivityViewController(what, null)
        if (subject.isNotEmpty()) panel.setValue(subject, forKey = "subject")
        panel.completionWithItemsHandler = { _, completed, _, _ -> if (completed) done() }
        val top = topController() ?: return
        // An iPad shows it as a balloon, which needs a place to point at.
        panel.popoverPresentationController?.run {
            sourceView = top.view
            sourceRect = top.view.bounds.useContents { CGRectMake(size.width / 2, size.height / 2, 1.0, 1.0) }
        }
        top.presentViewController(panel, true, null)
    }
}

@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun ByteArray.toData(): NSData = if (isEmpty()) NSData() else usePinned { NSData.create(it.addressOf(0), size.convert()) }

@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toBytes(): ByteArray = if (length == 0uL) ByteArray(0) else bytes!!.readBytes(length.toInt())

private fun topController(): UIViewController? {
    var top = UIApplication.sharedApplication.connectedScenes.filterIsInstance<UIWindowScene>()
        .firstNotNullOfOrNull { scene -> scene.windows.filterIsInstance<UIWindow>().firstOrNull { it.isKeyWindow() } }?.rootViewController
    while (top?.presentedViewController != null) top = top.presentedViewController
    return top
}

/** Apple's own photo panel runs outside the app, so that it needs no permission to see the photos. */
private class Picker(private val then: (ByteArray) -> Unit) : NSObject(), PHPickerViewControllerDelegateProtocol {
    fun open() {
        val panel = PHPickerViewController(PHPickerConfiguration().apply { filter = PHPickerFilter.imagesFilter })
        panel.delegate = this
        topController()?.presentViewController(panel, true, null)
    }

    override fun picker(picker: PHPickerViewController, didFinishPicking: List<*>) {
        picker.dismissViewControllerAnimated(true, null)
        val chosen = (didFinishPicking.firstOrNull() as? PHPickerResult)?.itemProvider ?: return
        chosen.loadDataRepresentationForTypeIdentifier("public.image") { data, _ ->
            data?.toBytes()?.let { dispatch_async(dispatch_get_main_queue()) { then(it) } }
        }
    }
}

@Composable
actual fun photoPicker(then: (ByteArray) -> Unit): () -> Unit {
    val latest by rememberUpdatedState(then)
    // Kept, because the panel itself doesn't hold on to whoever it answers.
    val picker = remember { Picker { latest(it) } }
    return picker::open
}

private val app by lazy { MainScope().let { App(Phone(Ios, it), it) } }

/** What the Xcode project shows. [seal] is [Platform.seal]. The panels make room for the keyboard themselves. */
@Suppress("FunctionName", "unused")
fun MiiViewController(seal: (NSData, String) -> NSData?): UIViewController {
    Ios.locker = seal
    return ComposeUIViewController({ onFocusBehavior = OnFocusBehavior.DoNothing }) { MiiApp(app) }
}

private class Files(private val then: (ByteArray) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
    fun open() {
        // Any kind, because a backup that came through a chat may have lost what it is.
        val panel = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
        panel.delegate = this
        topController()?.presentViewController(panel, true, null)
    }

    override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) {
        (didPickDocumentsAtURLs.firstOrNull() as? NSURL)?.let(NSData::dataWithContentsOfURL)?.toBytes()?.let(then)
    }
}

@Composable
actual fun filePicker(then: (ByteArray) -> Unit): () -> Unit {
    val latest by rememberUpdatedState(then)
    val files = remember { Files { latest(it) } }
    return files::open
}

/** The kinds of barcode on goods. An American 12-digit code comes as a 13-digit one with a zero in front. */
private val KINDS = listOf(
    AVMetadataObjectTypeEAN13Code, AVMetadataObjectTypeEAN8Code, AVMetadataObjectTypeUPCECode, AVMetadataObjectTypeCode128Code,
    AVMetadataObjectTypeCode39Code, AVMetadataObjectTypeITF14Code, AVMetadataObjectTypeInterleaved2of5Code, AVMetadataObjectTypeQRCode,
)

@OptIn(ExperimentalForeignApi::class)
private class CameraView(private val found: (String) -> Unit) : UIView(CGRectZero.readValue()), AVCaptureMetadataOutputObjectsDelegateProtocol {
    private val session = AVCaptureSession()
    private val picture = AVCaptureVideoPreviewLayer(session = session).apply { videoGravity = AVLayerVideoGravityResizeAspectFill }
    private val worker = dispatch_queue_create("camera", null) // starting and stopping take a moment

    /** False when there is no camera. */
    fun start(): Boolean {
        val camera = AVCaptureDevice.defaultDeviceWithMediaType(AVMediaTypeVideo) ?: return false
        val input = AVCaptureDeviceInput.deviceInputWithDevice(camera, null) ?: return false
        if (!session.canAddInput(input)) return false
        session.addInput(input)
        val output = AVCaptureMetadataOutput()
        if (!session.canAddOutput(output)) return false
        session.addOutput(output)
        output.setMetadataObjectsDelegate(this, dispatch_get_main_queue())
        output.metadataObjectTypes = KINDS.filter { it in output.availableMetadataObjectTypes }
        layer.addSublayer(picture)
        dispatch_async(worker) { session.startRunning() }
        return true
    }

    fun stop() = dispatch_async(worker) { session.stopRunning() }

    override fun layoutSubviews() {
        super.layoutSubviews()
        picture.setFrame(bounds)
        val turned = when (window?.windowScene?.interfaceOrientation) {
            UIInterfaceOrientationLandscapeLeft -> AVCaptureVideoOrientationLandscapeLeft
            UIInterfaceOrientationLandscapeRight -> AVCaptureVideoOrientationLandscapeRight
            UIInterfaceOrientationPortraitUpsideDown -> AVCaptureVideoOrientationPortraitUpsideDown
            else -> AVCaptureVideoOrientationPortrait
        }
        picture.connection?.run { if (isVideoOrientationSupported()) videoOrientation = turned }
    }

    override fun captureOutput(output: AVCaptureOutput, didOutputMetadataObjects: List<*>, fromConnection: AVCaptureConnection) {
        didOutputMetadataObjects.firstNotNullOfOrNull { (it as? AVMetadataMachineReadableCodeObject)?.stringValue }?.let(found)
    }
}

@OptIn(ExperimentalForeignApi::class)
@Composable
actual fun Camera(modifier: Modifier, found: (String) -> Unit, problem: (String) -> Unit) {
    val latest by rememberUpdatedState(found)
    var allowed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { yes ->
            dispatch_async(dispatch_get_main_queue()) { if (yes) allowed = true else problem(NO_CAMERA_ALLOWED) }
        }
    }
    if (allowed) UIKitView(
        factory = { CameraView { latest(it) }.also { if (!it.start()) problem("No camera was found.") } }, modifier = modifier, onRelease = { it.stop() },
    )
}
