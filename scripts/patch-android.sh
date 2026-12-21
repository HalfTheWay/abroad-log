#!/usr/bin/env bash
# Runs in CI after "cap add android". $1 = build number, used as versionCode so every build can update the last one.
set -e
M=android/app/src/main/AndroidManifest.xml
sed -i 's#<application#<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />\n    <uses-permission android:name="android.permission.USE_EXACT_ALARM" />\n    <uses-permission android:name="android.permission.SCHEDULE_EXACT_ALARM" android:maxSdkVersion="32" />\n    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />\n    <application#' "$M"
# Keep the stored API key out of Google backups.
sed -i 's/android:allowBackup="true"/android:allowBackup="false"/' "$M"
sed -i -E "s/versionCode [0-9]+/versionCode $1/;s/versionName \"[^\"]*\"/versionName \"1.0.$1\"/" android/app/build.gradle
grep -n "versionCode" android/app/build.gradle
grep -n "allowBackup" "$M"
