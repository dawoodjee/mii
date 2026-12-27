#!/bin/sh
# Starts the app on a simulated iPhone and takes a picture of it. Needs a Mac with Xcode.
set -ex
mkdir -p pictures
id=$(xcrun simctl list devices available | grep -E '^ +iPhone' | head -1 | grep -oE '[0-9A-F]{8}-[0-9A-F-]{27}')
xcodebuild -project ios/Mii.xcodeproj -scheme Mii -configuration Debug -destination "id=$id" -derivedDataPath build/ios -quiet
xcrun simctl bootstatus "$id" -b
xcrun simctl install "$id" build/ios/Build/Products/Debug-iphonesimulator/Mii.app
xcrun simctl launch "$id" com.adawoodjee.mii
sleep 20
xcrun simctl io "$id" screenshot pictures/iphone.png
sips -Z 1200 pictures/iphone.png
xcrun simctl spawn "$id" launchctl list | grep com.adawoodjee.mii
