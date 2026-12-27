#!/bin/sh
# Starts the app on a simulated iPhone and takes a picture of it. Needs a Mac with Xcode.
set -ex
mkdir -p pictures build
# What Swift locks has to open the way the web page of a link does it.
echo 'import Foundation; print(seal(text: Data("K1,232 – Café".utf8), secret: "abc")!.base64EncodedString())' > build/main.swift
swiftc ios/Mii/Seal.swift build/main.swift -o build/seal
node -e '(async () => {
  const all = Buffer.from(process.argv[1], "base64")
  const key = await crypto.subtle.importKey("raw", await crypto.subtle.digest("SHA-256", Buffer.from("abc")), "AES-GCM", false, ["decrypt"])
  const text = Buffer.from(await crypto.subtle.decrypt({ name: "AES-GCM", iv: all.subarray(0, 12) }, key, all.subarray(12))).toString()
  if (text !== "K1,232 – Café") throw text
})().catch(e => { console.error(e); process.exit(1) })' "$(build/seal)"
id=$(xcrun simctl list devices available | grep -E '^ +iPhone' | head -1 | grep -oE '[0-9A-F]{8}-[0-9A-F-]{27}')
xcodebuild -project ios/Mii.xcodeproj -scheme Mii -configuration Debug -destination "id=$id" -derivedDataPath build/ios -quiet
xcrun simctl bootstatus "$id" -b
xcrun simctl install "$id" build/ios/Build/Products/Debug-iphonesimulator/Mii.app
xcrun simctl launch "$id" com.adawoodjee.mii
sleep 20
xcrun simctl io "$id" screenshot pictures/iphone.png
sips -Z 1200 pictures/iphone.png
xcrun simctl spawn "$id" launchctl list | grep com.adawoodjee.mii
