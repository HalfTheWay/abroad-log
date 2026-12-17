#!/usr/bin/env bash
# Signs with the same keystore every time. Same signature + higher versionCode = installs over the old app.
set -e
BT="$ANDROID_HOME/build-tools/$(ls "$ANDROID_HOME/build-tools" | sort -V | tail -1)"
echo "$KS_B64" | base64 -d > ks.jks
"$BT/zipalign" -p -f 4 android/app/build/outputs/apk/release/app-release-unsigned.apk aligned.apk
"$BT/apksigner" sign --ks ks.jks --ks-key-alias "$KS_ALIAS" --ks-pass env:KS_PASS --key-pass env:KS_PASS --out abroad-log.apk aligned.apk
"$BT/apksigner" verify abroad-log.apk
rm -f ks.jks aligned.apk
