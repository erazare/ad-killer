#!/bin/bash
# Ad Killer — manual SDK-tools build (no Gradle).
#
# Why this exists: on the Muse VM, Java processes are blocked from all direct
# TCP by the environment's network permission layer, so Gradle cannot resolve
# the Android Gradle Plugin from Maven. This script runs the exact same steps
# AGP runs — aapt2 compile/link, javac, d8, zipalign, apksigner — directly.
# On any normal machine, `gradle wrapper --gradle-version 8.10.2` followed by
# `./gradlew assembleDebug` builds the same project the standard way.
#
# Requires: JDK 17+, Android SDK platform 35 + build-tools 35.0.0.
set -e
SDK="${ANDROID_HOME:-$HOME/workspace/android-sdk}"
BT="$SDK/build-tools/35.0.0"
AJAR="$SDK/platforms/android-35/android.jar"
P="$(cd "$(dirname "$0")" && pwd)"
B="$P/build/manual"
rm -rf "$B"; mkdir -p "$B/gen" "$B/classes" "$B/dex"

# Standard Android debug keystore (created if absent).
mkdir -p ~/.android
[ -f ~/.android/debug.keystore ] || keytool -genkeypair \
  -keystore ~/.android/debug.keystore -storepass android \
  -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 \
  -validity 10000 -dname "C=US, O=Android, CN=Android Debug"

"$BT/aapt2" compile --dir "$P/app/src/main/res" -o "$B/compiled.zip"
"$BT/aapt2" link -o "$B/base.apk" -I "$AJAR" \
  --manifest "$P/app/src/main/AndroidManifest.xml" --java "$B/gen" \
  --min-sdk-version 26 --target-sdk-version 35 "$B/compiled.zip"

find "$P/app/src/main/java" "$B/gen" -name "*.java" > "$B/sources.txt"
javac -source 17 -target 17 -cp "$AJAR" -d "$B/classes" @"$B/sources.txt"
"$BT/d8" --lib "$AJAR" --min-api 26 --output "$B/dex" $(find "$B/classes" -name "*.class")

(cd "$B/dex" && zip -q "$B/base.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$B/base.apk" "$B/aligned.apk"
"$BT/apksigner" sign --ks ~/.android/debug.keystore --ks-pass pass:android \
  --key-pass pass:android --ks-key-alias androiddebugkey \
  --out "$P/ad-killer.apk" "$B/aligned.apk"
"$BT/apksigner" verify "$P/ad-killer.apk"
echo "Built: $P/ad-killer.apk"
