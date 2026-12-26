package mii

import kotlinx.browser.document
import kotlinx.browser.window
import org.w3c.dom.*
import kotlin.js.Date
import kotlin.js.Promise

/** The kinds of barcode on goods, as browsers and as the reader for iPhones call them. */
private val KINDS = listOf("ean_13" to "EAN-13", "ean_8" to "EAN-8", "upc_a" to "UPC-A", "upc_e" to "UPC-E", "code_128" to "Code128", "code_39" to "Code39", "itf" to "ITF", "qr_code" to "QRCode")

private var reader: (suspend (HTMLVideoElement) -> String?)? = null

/** Android phones can read barcodes themselves. For all others there is a reader of 1 MB, which is only fetched when it is needed. */
private suspend fun findReader(): suspend (HTMLVideoElement) -> String? {
    reader?.let { return it }
    val own = window.asDynamic().BarcodeDetector
    if (own != undefined) {
        val there = (own.getSupportedFormats() as Promise<Array<String>>).await()
        if ("ean_13" in there) {
            val options: dynamic = js("({})")
            options.formats = KINDS.map { it.first }.filter { it in there }.toTypedArray()
            val detector: dynamic = js("new own(options)")
            return remember { video -> (detector.detect(video) as Promise<Array<dynamic>>).await().firstOrNull()?.rawValue as String? }
        }
    }
    if (window.asDynamic().ZXingWASM == undefined) Promise<Unit> { done, fail ->
        document.head!!.el("script") {
            asDynamic().onload = { done(Unit) }
            asDynamic().onerror = { remove(); fail(Exception("Connect to the internet once to get the barcode reader.")) }
            setAttribute("src", "/pos/scan/reader.js")
        }
    }.await()
    val zxing = window.asDynamic().ZXingWASM
    val options: dynamic = js("({ overrides: { locateFile: function () { return '/pos/scan/reader.wasm' } }, fireImmediately: true })")
    try {
        (zxing.prepareZXingModule(options) as Promise<Any?>).await()
    } catch (e: Throwable) {
        zxing.purgeZXingModule()
        throw Exception("Connect to the internet once to get the barcode reader.")
    }
    val canvas = document.createElement("canvas") as HTMLCanvasElement
    val how: dynamic = js("({ tryInvert: false, maxNumberOfSymbols: 1 })")
    how.formats = KINDS.map { it.second }.toTypedArray()
    return remember { video ->
        val scale = minOf(1.0, 960.0 / maxOf(video.videoWidth, video.videoHeight))
        canvas.width = (video.videoWidth * scale).toInt()
        canvas.height = (video.videoHeight * scale).toInt()
        val options2d: dynamic = js("({ willReadFrequently: true })")
        val pen = canvas.asDynamic().getContext("2d", options2d)
        pen.drawImage(video, 0, 0, canvas.width, canvas.height)
        val found = (zxing.readBarcodes(pen.getImageData(0, 0, canvas.width, canvas.height), how) as Promise<Array<dynamic>>).await()
        found.firstOrNull()?.text as String?
    }
}

private fun remember(read: suspend (HTMLVideoElement) -> String?): suspend (HTMLVideoElement) -> String? = read.also { reader = it }

/**
 * Shows the camera and gives each barcode to [found], until that says false or the picture leaves the page. A barcode that
 * stays in sight counts once.
 */
fun Element.camera(found: (String) -> Boolean) {
    val place = el("div", "camera")
    val note = place.el("p", "note", "Starting the camera.")
    launch({ e -> note.hidden = false; note.textContent = e.message ?: "The camera does not work here." }) {
        val devices = window.navigator.asDynamic().mediaDevices ?: throw Exception("This browser can't use the camera.")
        val wish: dynamic = js("({ audio: false, video: { facingMode: 'environment', width: { ideal: 1280 }, height: { ideal: 720 } } })")
        val stream = try {
            (devices.getUserMedia(wish) as Promise<dynamic>).await()
        } catch (e: Throwable) {
            throw Exception(if (e.asDynamic().name == "NotAllowedError") "Mii needs the camera to scan. Try again and tap Allow. If you are not asked, allow it in your phone's settings." else "No camera was found.")
        }
        fun stop() { for (track in stream.getTracks() as Array<dynamic>) track.stop() }
        try {
            if (!place.isConnected) return@launch
            val video = place.el("video") as HTMLVideoElement
            for (name in listOf("playsinline", "muted", "autoplay")) video.setAttribute(name, "")
            video.muted = true
            video.asDynamic().srcObject = stream
            (video.asDynamic().play() as Promise<Any?>).await()
            note.textContent = "Getting ready."
            val read = findReader()
            note.hidden = true
            var last: String? = null
            var seen = 0.0
            while (place.isConnected) {
                val code = if (video.videoWidth > 0) read(video) else null
                val now = Date.now()
                if (code != null && code.isNotBlank()) {
                    val again = code == last && now - seen < 1200
                    last = code
                    seen = now
                    if (!again && place.isConnected) {
                        beep()
                        if (!found(code.trim())) break
                    }
                }
                Promise<Unit> { done, _ -> window.setTimeout({ done(Unit) }, 120) }.await()
            }
        } finally {
            stop()
        }
    }
}

/** Scans one barcode over the panel that is open, which stays as it is. */
fun scanOne(then: (String) -> Unit) {
    val shade = document.body!!.el("div", "sheet over")
    shade.el("div", "panel") {
        setAttribute("role", "dialog")
        setAttribute("aria-label", "Scan")
        el("div", "row") {
            el("h2", text = "Scan")
            button("Close", "link") { shade.remove() }
        }
        camera { shade.remove(); then(it); false }
    }
}

private var sound: dynamic = null

private fun beep() {
    val nav = window.navigator.asDynamic()
    if (nav.vibrate != undefined) nav.vibrate(40)
    try {
        val audio = window.asDynamic().AudioContext ?: return
        if (sound == null) sound = js("new audio()")
        val tone = sound.createOscillator()
        val volume = sound.createGain()
        volume.gain.value = 0.1
        tone.frequency.value = 1500
        tone.connect(volume)
        volume.connect(sound.destination)
        tone.start()
        tone.stop(sound.currentTime + 0.08)
    } catch (e: Throwable) {
        // The tone is only a courtesy.
    }
}

/** A scanner with a cable or Bluetooth types the barcode like a very fast keyboard, and ends with Enter. */
fun watchScanner(found: (String) -> Unit) {
    var typed = ""
    var at = 0.0
    document.addEventListener("keydown", { e ->
        val key = e.asDynamic().key as String? // a browser that fills in a form sends events without one
        if (e.target is HTMLInputElement || key == null) return@addEventListener
        val now = Date.now()
        if (now - at > 120) typed = ""
        at = now
        if (key.length == 1) typed += key
        else if (key == "Enter" && typed.length >= 4) {
            e.preventDefault()
            e.stopPropagation()
            typed.also { typed = "" }.let(found)
        }
    }, true)
}
