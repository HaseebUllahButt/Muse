# Pinned Google Play location settings client and its runtime dependencies.
# Called by build.sh. The client only checks the system switch.
fetch_location_library() {
  local hash=$1 path=$2 file="$CACHE/${2##*/}" repo
  case "$path" in
    org/*) repo=https://repo.maven.apache.org/maven2 ;;
    *) repo=https://dl.google.com/dl/android/maven2 ;;
  esac
  if ! echo "$hash  $file" | sha256sum -c --status 2>/dev/null; then
    local tmp
    tmp=$(mktemp "$file.XXXXXXXX")
    curl -fsSL --retry 2 "$repo/$path" -o "$tmp"
    echo "$hash  $tmp" | sha256sum -c --status
    mv "$tmp" "$file"
  fi
}
export CACHE
export -f fetch_location_library
xargs -n2 -P6 bash -ec 'fetch_location_library "$@"' _ <tools/location-deps.sha256
LOCATION_RES=()
LOCATION_PACKAGES=()
while read -r hash path; do
  file="$CACHE/${path##*/}"
  if [[ $file == *.jar ]]; then
    cp "$file" build/
  else
    name=${path##*/}
    unzip -p "$file" classes.jar >"build/${name%.aar}.jar"
    if unzip -Z1 "$file" 'res/*' >/dev/null 2>&1; then
      dest="build/${name%.aar}"
      unzip -q "$file" 'res/*' AndroidManifest.xml -d "$dest"
      "$BT/aapt2" compile --dir "$dest/res" -o "$dest.zip"
      LOCATION_RES+=("$dest.zip")
      LOCATION_PACKAGES+=("$(sed -n 's/.*package="\([^"]*\)".*/\1/p' "$dest/AndroidManifest.xml")")
    fi
  fi
done <tools/location-deps.sha256
