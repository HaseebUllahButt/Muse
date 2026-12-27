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
# Android WebRTC gives invite links a direct path. The app carries only its Java part.
# Phones download the native library when they need it. See tools/call-library.sh.
RTC=144.7559.14
CACHE=${XDG_CACHE_HOME:-$HOME/.cache}/muse
mkdir -p "$CACHE"
aar="$CACHE/android-$RTC.aar"
hash=44c243bb0c6ac5b0a4425e6211f7994b0d60df3cf2f5721c20c6a88aa1a68f64
if ! echo "$hash  $aar" | sha256sum -c --status 2>/dev/null; then
  curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/io/github/webrtc-sdk/android/$RTC/android-$RTC.aar" -o "$aar.tmp"
  echo "$hash  $aar.tmp" | sha256sum -c --status
  mv "$aar.tmp" "$aar"
fi
unzip -q "$aar" classes.jar -d build
# WebSocket relay for networks that block peer-to-peer traffic.
fetch_jar() {
  local path="$1" sha="$2" jar="$CACHE/${1##*/}"
  if ! echo "$sha  $jar" | sha256sum -c --status 2>/dev/null; then
    curl -fsSL --retry 2 "https://repo.maven.apache.org/maven2/com/squareup/$path" -o "$jar.tmp"
    echo "$sha  $jar.tmp" | sha256sum -c --status
    mv "$jar.tmp" "$jar"
  fi
  cp "$jar" build/
}
fetch_jar okhttp3/okhttp/3.14.9/okhttp-3.14.9.jar 2570fab55515cbf881d7a4ceef49fc515490bc027057e666776a2832465aeca0
fetch_jar okio/okio/1.17.2/okio-1.17.2.jar f80ce42d2ffac47ad4c47e1d6f980d604d247ceb1a886705cf4581ab0c9fe2b8
source tools/location-deps.sh
RENAME=()
if [ -n "${APP_ID:-}" ]; then
  RENAME=(--rename-manifest-package "$APP_ID")
fi
# DEBUGGABLE=1 ./build.sh -> debuggable build for method tracing (slower; do not use for timing numbers)
[ -n "${DEBUGGABLE:-}" ] && RENAME+=(--debug-mode)
"$BT/aapt2" link -I "$JAR" --manifest AndroidManifest.xml --min-sdk-version 26 --target-sdk-version 35 "${RENAME[@]}" \
  --extra-packages "$(IFS=:; echo "${LOCATION_PACKAGES[*]}")" \
  --proguard build/manifest.pro --java build/gen -o build/unsigned.apk "${LOCATION_RES[@]}" build/res.zip
javac -nowarn --release 17 -cp "$JAR:build/*" -d build/classes $(find src build/gen -name '*.java')
# Remove unused library code. The Google libraries bring their own rules.
for aar in "$CACHE"/play-services-*.aar; do unzip -p "$aar" proguard.txt 2>/dev/null || true; echo; done >build/google.pro
(cd build/classes && zip -qr ../app.jar .)
java -cp "$BT/lib/d8.jar" com.android.tools.r8.R8 --release --lib "$JAR" --min-api 26 --output build/dex \
  --pg-conf tools/shrink.pro --pg-conf build/manifest.pro --pg-conf build/google.pro build/*.jar
(cd build/dex && zip -qj ../unsigned.apk classes*.dex)
# The updater gives this list to Android, so a new version runs at full speed at once.
[ ! -e build/dex/classes2.dex ] || { echo "tools/speed-list.py reads one dex file only." >&2; exit 1; }
mkdir -p build/extra/assets
python3 tools/speed-list.py build/dex/classes.dex build/extra/assets/base.dm
(cd build/extra && zip -qr ../unsigned.apk assets)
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
