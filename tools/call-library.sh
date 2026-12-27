#!/usr/bin/env bash
# Muse downloads the native WebRTC library the first time a phone needs it. This makes those files.
# Run it after you change the WebRTC version in build.sh, then publish the files:
#   tools/call-library.sh build/call
#   gh release create webrtc-VERSION build/call/*.gz --prerelease --latest=false
# Copy the printed checksums into CallLibrary.java.
set -euo pipefail
out=$(realpath -m "${1:?Give an output folder}")
cd "$(dirname "$0")/.."
version=$(sed -n 's/^RTC=//p' build.sh)
aar="${XDG_CACHE_HOME:-$HOME/.cache}/muse/android-$version.aar"
[[ -f "$aar" ]] || { echo "Run ./build.sh once to download WebRTC." >&2; exit 1; }
mkdir -p "$out"
for abi in arm64-v8a armeabi-v7a x86_64 x86; do
  unzip -p "$aar" "jni/$abi/libjingle_peerconnection_so.so" | gzip -9n >"$out/webrtc-$abi.so.gz"
done
(cd "$out" && sha256sum ./*.gz)
