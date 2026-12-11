#!/usr/bin/env bash
# Build the app without Gradle: aapt2 -> javac -> d8 -> sign. Usage: ./build.sh [install]
# APP_ID=dev.player.x ./build.sh install  -> installs a side-by-side copy under another package name
# (for parallel testing). ADB_SERIAL picks the phone.
set -euo pipefail
cd "$(dirname "$0")"
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}; BT=$SDK/build-tools/35.0.0; JAR=$SDK/platforms/android-35/android.jar
KS=$HOME/.android/debug.keystore
rm -rf build && mkdir -p build/gen build/classes build/dex
"$BT/aapt2" compile --dir res -o build/res.zip
RENAME=(); [ -n "${APP_ID:-}" ] && RENAME=(--rename-manifest-package "$APP_ID")
# DEBUGGABLE=1 ./build.sh -> debuggable build for method tracing (slower; do not use for timing numbers)
[ -n "${DEBUGGABLE:-}" ] && RENAME+=(--debug-mode)
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --min-sdk-version 30 --target-sdk-version 35 "${RENAME[@]}" \
  --java build/gen -o build/unsigned.apk build/res.zip
javac -nowarn --release 17 -cp "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --lib "$JAR" --min-api 30 --output build/dex $(find build/classes -name '*.class')
(cd build/dex && zip -qj ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey \
  -dname "CN=Android Debug" -keyalg RSA -validity 10000 >/dev/null 2>&1
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:android --out build/player.apk build/aligned.apk
echo "built build/player.apk"
if [ "${1:-}" = install ]; then
  PKG=${APP_ID:-dev.player}; ADB=(adb); [ -n "${ADB_SERIAL:-}" ] && ADB=(adb -s "$ADB_SERIAL")
  timeout 90 "${ADB[@]}" install -r build/player.apk
  timeout 120 "${ADB[@]}" shell cmd package compile -m speed -f "$PKG" >/dev/null  # no first-run hitches
  timeout 15 "${ADB[@]}" shell am start -n "$PKG/dev.player.MainActivity" --ez debug_mute true  # ignored by the real app
fi
