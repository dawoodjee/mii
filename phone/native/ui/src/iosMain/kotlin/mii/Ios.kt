package mii

import androidx.compose.runtime.*
import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import kotlin.coroutines.resume
import kotlinx.cinterop.*
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreCrypto.*
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.*
import platform.PhotosUI.*
import platform.UIKit.*
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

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

    override fun share(name: String, type: String, content: ByteArray) {
        val url = NSURL.fileURLWithPath(NSTemporaryDirectory() + name)
        content.toData().writeToURL(url, true)
        val panel = UIActivityViewController(listOf(url), null)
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

/** What the Xcode project shows. The panels make room for the keyboard themselves. */
@Suppress("FunctionName", "unused")
fun MiiViewController(): UIViewController = ComposeUIViewController({ onFocusBehavior = OnFocusBehavior.DoNothing }) { MiiApp(app) }
