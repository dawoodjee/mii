package mii

import kotlinx.browser.window
import kotlin.js.Promise

/** Where this page is open, which decides whether Mii sells here or belongs somewhere else. */
enum class Place {
    /** A browser on Android, or the icon that one made. Mii for Android is an app of its own. */
    ANDROID,
    /** A browser on an iPhone or iPad. The Home Screen app does not share its data. */
    IPHONE,
    /** Mii from its icon on the Home Screen of an iPhone or iPad. */
    HOME_SCREEN,
    COMPUTER,
}

private val agent get() = window.navigator.userAgent

/** An iPad calls itself a Mac, and no Mac has a touch screen. */
internal val isIpad: Boolean get() = "iPad" in agent || ("Macintosh" in agent && (window.navigator.asDynamic().maxTouchPoints as? Int ?: 0) > 1)

/** The Android app only knows the shops on this server. On a site of its own, Mii goes on working in Android's browser. */
private val hasAndroidApp: Boolean get() = window.location.hostname.let { it == "mii.bantoo.app" || it == "localhost" }

internal val place: Place get() = when {
    "Android" in agent -> Place.ANDROID
    "iPhone" in agent || "iPod" in agent || isIpad ->
        if (window.navigator.asDynamic().standalone == true || window.matchMedia("(display-mode: standalone)").matches) Place.HOME_SCREEN else Place.IPHONE
    else -> Place.COMPUTER
}

/** True in a browser that a shop should leave for the app. What is sold there already stays, and can go along. */
internal val belongsElsewhere: Boolean get() = place == Place.IPHONE || (place == Place.ANDROID && hasAndroidApp)

/** Where the newest Android app is, whatever version the server offers. */
internal const val ANDROID_APP = "/api/method/mii.api.android_app"

/** Opens the Android app, with an invitation if there is one. Without the app, or with one that is too old for this, Chrome goes to the first page. */
internal fun androidLink(code: String? = null): String {
    val back = js("encodeURIComponent")("${window.location.origin}/?android=missing") as String
    return "intent://${if (code == null) "open" else "join/$code"}#Intent;scheme=mii;package=com.adawoodjee.mii;S.browser_fallback_url=$back;end"
}

/** The invitation that this page was opened with, by a phone's own camera. It leaves the address, so that it is not used twice. */
internal var invitation: String? = null
    private set

internal fun readInvitation() {
    val code = inviteIn(window.location.origin + "/pos" + window.location.hash, window.location.origin) ?: return
    invitation = code
    window.history.replaceState(null, "", window.location.pathname + window.location.search)
}

internal fun forgetInvitation() { invitation = null }

// What the browser promises about what is kept here

/** True when the browser will not clear what Mii keeps to make room. Null until it has said so. */
internal var isProtected: Boolean? = null
    private set

/** True when there is hardly any room left. */
internal var isFull = false
    private set

/** Asks the browser to protect the storage, and looks whether it did: some say yes and some only once Mii is used more. */
internal suspend fun checkStorage() {
    val storage = window.navigator.asDynamic().storage
    if (storage == undefined || storage.persist == undefined) { isProtected = false; return }
    isProtected = try {
        (storage.persisted() as Promise<Boolean>).await() || (storage.persist() as Promise<Boolean>).await()
    } catch (e: Throwable) {
        false
    }
    try {
        val now = (storage.estimate() as Promise<dynamic>).await()
        isFull = (now.usage as Double) > (now.quota as Double) * .9
    } catch (e: Throwable) {
        // It does not say.
    }
}

/** What opens the browser's own question to install Mii, where there is one. */
internal var installer: dynamic = null
    private set

internal fun watchInstaller(changed: () -> Unit) {
    window.addEventListener("beforeinstallprompt", { e -> e.preventDefault(); installer = e; changed() })
    window.addEventListener("appinstalled", { installer = null; launch({}) { checkStorage(); changed() } })
}

internal fun install() {
    val ask = installer ?: return
    installer = null
    ask.prompt()
}
