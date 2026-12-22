#!/usr/bin/env bash
# Android 14 emulator only. Install the test copy first:
# APP_ID=dev.player.audiocheck DEBUGGABLE=1 ./build.sh && adb install -g build/player.apk
set -euo pipefail
[[ ${ANDROID_SERIAL:-} == emulator-* && $(adb shell getprop ro.build.version.sdk) == 34 ]] || {
    echo "Set ANDROID_SERIAL to an Android 14 emulator." >&2
    exit 1
}
pkg=dev.player.audiocheck
main=$pkg/dev.player.MainActivity
room=$pkg/dev.player.huddle.HuddleActivity
adb shell run-as "$pkg" true
work=$(mktemp -d)
name="MuseCheck${RANDOM}X$$"
music="/sdcard/Music/$name.mp3"
next="/sdcard/Music/${name}Next.mp3"
note="/sdcard/Download/$name.opus"
cleanup() {
    adb shell am force-stop "$pkg"
    adb shell unlink "$music" || true
    adb shell unlink "$next" || true
    adb shell unlink "$note" || true
    find "$work" -type f -delete
    rmdir "$work"
}
trap cleanup EXIT
for path in "$music" "$next" "$note"; do
    file="$work/${path##*/}"
    ffmpeg -v error -f lavfi -i sine=duration=120 "$file"
    adb push "$file" "$path" >/dev/null
    adb shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file://$path" >/dev/null
done
files=content://media/external/audio/media
id=$(adb shell content query --uri "$files" --projection _id:_display_name |
    sed -n "s/.*_id=\([0-9]*\), _display_name=$name.opus$/\1/p")
[[ $id =~ ^[0-9]+$ ]]
start() { adb shell am start -W "$@" >/dev/null; sleep 1; }
playing() {
    local session
    session=$(adb shell dumpsys media_session | grep -F -A15 "package=$pkg")
    grep -Fq 'state=PLAYING' <<<"$session"
    grep -Fq "description=$1" <<<"$session"
}
start -n "$main" --es debug_name AudioCheck --ez debug_mute true --es debug_music_folder /storage/emulated/0/Music
start -n "$room" --es huddle_play_paths "$name.mp3"
playing "$name"
start -a android.intent.action.VIEW -t audio/opus -d "$files/$id" --grant-read-uri-permission -p "$pkg"
playing "$name.opus"
start -n "$room" --es huddle_play_paths "$name.mp3,${name}Next.mp3"
playing "$name,"
start -a android.intent.action.SEND -t audio/ogg --eu android.intent.extra.STREAM "$files/$id" -p "$pkg"
playing "$name.opus"
start -n "$room" --ez huddle_host true
start -n "$room" --ez huddle_resume true
playing "$name,"
task=$(adb shell am stack list | sed -n "/taskId=.*$pkg/s/.*taskId=\([0-9]*\):.*/\1/p")
[[ $task =~ ^[0-9]+$ ]]
adb shell am stack remove "$task"
sleep 2
playing "$name,"
adb shell run-as "$pkg" cat no_backup/active-huddle | grep -x hosting=true
adb shell dumpsys activity services "$pkg" | grep -F 'ServiceRecord' | grep -F HuddleService
# Resume near the end. The host must switch tracks with the player screen hidden.
start -n "$room" --ei huddle_seek 117000 --ez huddle_pause true
adb shell dumpsys media_session | grep -F -A15 "package=$pkg" | grep -F 'state=PAUSED'
start -n "$room" --ez huddle_resume true
adb shell input keyevent KEYCODE_HOME
sleep 4
playing "${name}Next,"
start -n "$room" --ez huddle_leave true --ez huddle_pause true
adb shell run-as "$pkg" cat shared_prefs/player_place.xml | grep 'name="playing_song" value="0"'
echo 'Open, Share, queue recovery, Huddle, task removal, pause and background song changes passed.'
