# The native apps

Mii POS for Android 8 and later, and for iPhones and iPads with iOS 15 and later. The rules, the storage and the sharing are the web app's
own, from `../src/commonMain`. Only the screens are written again, once for both, with Compose Multiplatform. This is a
Gradle build of its own, so that building the web app doesn't need Android's tools.

- `ui/src/commonMain`: `Phone.kt` is the phone as the till needs it, `App.kt` is what happens on a touch, `Welcome.kt`, `Screens.kt`,
  `Paying.kt`, `Sending.kt`, `Updating.kt`, `Stocking.kt`, `Items.kt`, `Report.kt`, `More.kt`, `Sharing.kt`, `Scan.kt`, `Panels.kt` and `Look.kt` are what is on the screen.
- `ui/src/androidMain`, `ui/src/iosMain`: what each does in its own way: the PIN's hash, the connection, where the file is, photos, files, the camera, printing, WhatsApp.
- `ui/src/jvmTest`: whole sales on the screens, on real SQLite. It leaves pictures in `ui/build/pictures`.
- `android`: the Android app. The debug version is called "Mii test" and can be next to the real one.
- `ios`: the Xcode project.

It does what the web app does. On Android a bill goes straight to WhatsApp or the mail app, with its message. An iPhone lets no app
choose for its owner, so there they tap it in the share sheet. On Android the PDF is made for the paper that is chosen in the print window,
also a roll; on an iPhone it is A4, and the printer makes it fit. On Android the app offers its own updates, see below. On an iPhone only Apple can.

    ./gradlew :ui:jvmTest                # the screens, without a phone
    ./gradlew :android:assembleDebug     # android/build/outputs/apk/debug
    ./gradlew :android:assembleTrial     # the same, small and fast, to try on a phone
    sh try-android.sh                    # on a phone or emulator
    sh try-iphone.sh                     # on a simulated iPhone, on a Mac with Xcode

## Links that open the Android app

`mii://open` opens it, and `mii://join/12345678` also fills in the code of an invitation. It joins nothing until the person taps Continue. The website uses them for
"Open Mii". Versions before 0.15 don't know them, and then Chrome goes to the landing page.

## A new version for Android

1. Raise `versionCode` in `android/build.gradle.kts`, and `APP_VERSION` in `Shop.kt`.
2. Build it. `assembleTrial` makes Mii test, signed with the debug key of this computer (`~/.android/debug.keystore`).
   `assembleRelease` makes Mii POS, not signed yet. Sign it with the app's own key:
   `apksigner sign --ks <key> --out mii.apk android/build/outputs/apk/release/android-release-unsigned.apk`
3. Put it on Mii Settings of the server, as the main README says.

The phone downloads it into its own storage, and compares the size and the SHA-256 with what the server said. Then it looks whether it is the
same app, newer and signed with the same key, before Android's own window asks the person. A version signed on another
computer's debug key can't replace Mii test, so always build that one with the same `debug.keystore`.

Google Play does not allow an app that updates itself. A version for the Play Store has to go without `REQUEST_INSTALL_PACKAGES`
in the manifest and without `updates` in `Android.kt`.

The app ID `com.adawoodjee.mii` and the key that signs the app must never change once people have it: a phone would take it for
another app, without the shop's data. The key does not belong in this repository.
