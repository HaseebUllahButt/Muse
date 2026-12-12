#!/usr/bin/env bash
# Prepare the signed Android package. Publish only from the release account.
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ -n $(git status --porcelain) ]]; then
    echo "Commit your changes before you build a release." >&2
    exit 1
fi
unset APP_ID DEBUGGABLE
tools="${ANDROID_HOME:-$HOME/Android/Sdk}/build-tools/35.0.0"
expected=556bb93d3823669a6952e41cde109a11851145eb9b90b146c518ef23f746f4a3
[[ -f $HOME/.android/debug.keystore ]] || { echo "The original Muse signing key is missing." >&2; exit 1; }
bash tests/run.sh
./build.sh
cert=$("$tools/apksigner" verify --print-certs build/player.apk | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
[[ "$cert" == "$expected" ]] || { echo "This key cannot update existing Muse installations." >&2; exit 1; }
"$tools/aapt2" dump badging build/player.apk > build/package.txt
tag=$(python3 - <<'PY'
from pathlib import Path
import re
line = Path('build/package.txt').read_text().splitlines()[0]
match = re.match(r"package: name='dev.player' versionCode='(\d+)' versionName='([1-9]\d{0,2})\.((?:0|[1-9]\d{0,2}))\.((?:0|[1-9]\d{0,2}))'", line)
if not match:
    raise SystemExit('Check the package name and version in AndroidManifest.xml.')
code, major, minor, patch = map(int, match.groups())
if code != major * 1000000 + minor * 1000 + patch:
    raise SystemExit('The version code does not match the release tag.')
print(f'v{major}.{minor}.{patch}')
PY
)
cp build/player.apk build/Muse.apk
(cd build; sha256sum Muse.apk | tee Muse.apk.sha256)
printf '%s\n' "$tag" >build/release-tag
echo "Ready for GitHub Releases: $tag, build/Muse.apk and build/Muse.apk.sha256"
