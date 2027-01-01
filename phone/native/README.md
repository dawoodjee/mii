# The native apps

Mii POS for Android 8 and later, and for iPhones and iPads with iOS 15 and later. The rules, the storage and the sharing are the web app's
own, from `../src/commonMain`. Only the screens are written again, once for both, with Compose Multiplatform. This is a
Gradle build of its own, so that building the web app doesn't need Android's tools.

- `ui/src/commonMain`: `Phone.kt` is the phone as the till needs it, `App.kt` is what happens on a touch, `Screens.kt`,
  `Paying.kt`, `Sending.kt`, `Stocking.kt`, `Items.kt`, `Report.kt`, `More.kt`, `Sharing.kt`, `Scan.kt`, `Panels.kt` and `Look.kt` are what is on the screen.
- `ui/src/androidMain`, `ui/src/iosMain`: what each does in its own way: the PIN's hash, the connection, where the file is, photos, files, the camera, printing, WhatsApp.
- `ui/src/jvmTest`: whole sales on the screens, on real SQLite. It leaves pictures in `ui/build/pictures`.
- `android`: the Android app. The debug version is called "Mii test" and can be next to the real one.
- `ios`: the Xcode project.

It does what the web app does. On Android a bill goes straight to WhatsApp or the mail app, with its message. An iPhone lets no app
choose for its owner, so there they tap it in the share sheet. On Android the PDF is made for the paper that is chosen in the print window,
also a roll; on an iPhone it is A4, and the printer makes it fit. Updates come as a new version of the app, not by themselves.

    ./gradlew :ui:jvmTest                # the screens, without a phone
    ./gradlew :android:assembleDebug     # android/build/outputs/apk/debug
    ./gradlew :android:assembleTrial     # the same, small and fast, to try on a phone
    sh try-android.sh                    # on a phone or emulator
    sh try-iphone.sh                     # on a simulated iPhone, on a Mac with Xcode

The app ID `com.adawoodjee.mii` and the key that signs the app must never change once people have it: a phone would take it for
another app, without the shop's data. The key does not belong in this repository.
