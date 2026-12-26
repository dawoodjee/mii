package mii

import androidx.compose.ui.uikit.OnFocusBehavior
import androidx.compose.ui.window.ComposeUIViewController
import kotlin.coroutines.resume
import kotlinx.cinterop.*
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.CoreCrypto.*
import platform.Foundation.*
import platform.UIKit.UIDevice
import platform.UIKit.UIUserInterfaceIdiomPad
import platform.UIKit.UIViewController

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
        val bytes = body.encodeToByteArray()
        request.setHTTPBody(bytes.usePinned { NSData.create(it.addressOf(0), bytes.size.convert()) })
        val task = session.dataTaskWithRequest(request) { data, response, _ ->
            val status = (response as? NSHTTPURLResponse)?.statusCode?.toInt()
            val text = data?.takeIf { it.length > 0u }?.run { this.bytes!!.readBytes(length.toInt()).decodeToString() } ?: ""
            then.resume(status?.let { Reply(it, text) })
        }
        then.invokeOnCancellation { task.cancel() }
        task.resume()
    }
}

private val app by lazy { MainScope().let { App(Phone(Ios, it), it) } }

/** What the Xcode project shows. The panels make room for the keyboard themselves. */
@Suppress("FunctionName", "unused")
fun MiiViewController(): UIViewController = ComposeUIViewController({ onFocusBehavior = OnFocusBehavior.DoNothing }) { MiiApp(app) }
