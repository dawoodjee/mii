#!/bin/sh
# On an Android phone or emulator that is connected: makes the first sale, then starts the small version that shops get.
set -ex
mkdir -p pictures
# On a slow emulator Android's own "System UI isn't responding" can lie over the app.
adb shell settings put global hide_error_dialogs 1
./gradlew :android:connectedDebugAndroidTest
apk=android/build/outputs/apk/release/android-release-unsigned.apk
key=$(mktemp -d)/try.keystore
keytool -genkeypair -keystore "$key" -storepass android -alias try -keyalg RSA -dname CN=Try
"$ANDROID_HOME/build-tools/37.0.0/apksigner" sign --ks "$key" --ks-pass pass:android --out pictures/try.apk "$apk"
adb install -r pictures/try.apk
rm pictures/try.apk*
adb logcat -c || true # Android 8 sometimes refuses
adb shell am start -W -n com.adawoodjee.mii/.MainActivity
sleep 15
adb exec-out screencap -p > pictures/android.png
adb shell pidof com.adawoodjee.mii || { adb logcat -d | grep -A30 AndroidRuntime; exit 1; }
adb shell uiautomator dump /sdcard/screen.xml
adb shell cat /sdcard/screen.xml | grep -q "Add yourself to start selling"
