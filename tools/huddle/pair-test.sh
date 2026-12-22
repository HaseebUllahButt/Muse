#!/usr/bin/env bash
# Huddle test on two Android devices (emulators from crewdroid, or a phone).
# Usage: [JOIN=ip:port] tools/huddle/pair-test.sh <host-serial> <guest-serial> <apk> <songs-dir> [package]
# The host plays the songs. The guest joins through the laptop (adb port forwards),
# or straight at JOIN when both phones share a Wi-Fi (JOIN=<host Wi-Fi ip>:47820).
# Prints one PASS/FAIL line per check and keeps logs and screenshots in /tmp/hd-pair-<host>-<guest>/.
set -uo pipefail
H=$1 G=$2 APK=$3 SONGS=$4 P=${5:-dev.player.hdtest}
OUT=/tmp/hd-pair-$H-$G; rm -rf "$OUT"; mkdir -p "$OUT"
A="dev.player.huddle.HuddleActivity"
api() { adb -s "$1" shell getprop ro.build.version.sdk | tr -d '\r'; }
say() { printf '%-34s %s\n' "$1" "$2" | tee -a "$OUT/summary.txt"; }
start() { adb -s "$1" shell "am start -n $P/$A $(printf '%q ' "${@:2}")" >/dev/null 2>&1; }
log() { adb -s "$1" logcat -d -s Huddle HuddleOpus HuddleFind AndroidRuntime 2>/dev/null; }

# At normal speed, update time minus song position is the start time on this phone.
# A pause samples the speaker again. Its start time must match the timer shown before pause.
timer_origin() {
  adb -s "$1" shell dumpsys media_session | grep -F -A16 "package=$P" |
    sed -nE "s/.*state=$2[(][0-9]+[)], position=([0-9]+),.*speed=$3[.]0+, updated=([0-9]+).*/\2 \1/p" |
    awk 'NR == 1 {printf "%.0f\n", $1 - $2}'
}

HA=$(api "$H"); GA=$(api "$G")
say "host $H" "Android API $HA"; say "guest $G" "Android API $GA"

for d in "$H" "$G"; do
  adb -s "$d" install -r -g "$APK" >/dev/null 2>&1 || adb -s "$d" install -r "$APK" >/dev/null
  adb -s "$d" shell pm clear "$P" >/dev/null 2>&1          # clean start: no songs or settings from an earlier run
  adb -s "$d" shell dumpsys deviceidle whitelist +"$P" >/dev/null 2>&1   # no battery prompt during tests
  for perm in READ_EXTERNAL_STORAGE READ_MEDIA_AUDIO POST_NOTIFICATIONS NEARBY_WIFI_DEVICES ACCESS_FINE_LOCATION \
              BLUETOOTH_SCAN BLUETOOTH_CONNECT BLUETOOTH_ADVERTISE; do
    adb -s "$d" shell pm grant "$P" "android.permission.$perm" >/dev/null 2>&1
  done
  adb -s "$d" shell am force-stop "$P"
  adb -s "$d" logcat -c
done

# Songs on the host only; the guest must get them over the link.
adb -s "$H" shell mkdir -p /sdcard/Music/hdtest
for f in "$SONGS"/*; do adb -s "$H" push "$f" /sdcard/Music/hdtest/ >/dev/null; done
adb -s "$H" shell content call --method scan_volume --uri content://media --arg external_primary >/dev/null 2>&1
for f in "$SONGS"/*; do
  adb -s "$H" shell am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d "file:///sdcard/Music/hdtest/$(basename "$f" | sed 's/ /%20/g')" >/dev/null 2>&1
done
sleep 3

# Silent playback on both, then host starts, guest joins through the laptop.
adb -s "$H" shell am start -n "$P/dev.player.MainActivity" --ez debug_mute true --es debug_name Alex >/dev/null 2>&1
adb -s "$G" shell am start -n "$P/dev.player.MainActivity" --ez debug_mute true --es debug_name Sam >/dev/null 2>&1
sleep 4
adb -s "$H" forward tcp:47901 tcp:47820 >/dev/null
adb -s "$G" forward tcp:47820 tcp:47820 >/dev/null 2>&1   # host -> guest files (offers)
start "$H" --ez huddle_host true; sleep 2
PATHS=$(for f in "$SONGS"/*; do printf '/sdcard/Music/hdtest/%s,' "$(basename "$f")"; done)
start "$H" --es huddle_play_paths "${PATHS%,}"; sleep 2
t0=$(date +%s)
start "$G" --es huddle_join "${JOIN:-10.0.2.2:47901}"
sleep 30

log "$G" > "$OUT/guest-1.log"; log "$H" > "$OUT/host-1.log"
grep -q "FATAL" "$OUT/guest-1.log" "$OUT/host-1.log" && say "no crash" "FAIL (see logs)" || say "no crash" "PASS"
got=$(grep -m1 " got " "$OUT/guest-1.log" | sed 's/.*Huddle *: //')
[ -n "$got" ] && say "first song arrived" "PASS  $got" || say "first song arrived" "FAIL"
errs=$(grep -o "err -\?[0-9]* ms" "$OUT/guest-1.log" | tail -8 | grep -o -- "-\?[0-9]*" | tr '\n' ' ')
worst=$(for e in $errs; do echo ${e#-}; done | sort -n | tail -1)
[ -n "$worst" ] && [ "$worst" -le 40 ] && say "in sync (last 8, ms)" "PASS  $errs" || say "in sync (last 8, ms)" "FAIL  ${errs:-no numbers}"
opus=$(grep -m1 "KB ->" "$OUT/host-1.log" | sed 's/.*HuddleOpus *: //')
[ -n "$opus" ] && say "next song made small (Opus)" "PASS  $opus" || say "next song made small (Opus)" "WAIT (not next yet)"

# Pause, play, jump.
origin=$(timer_origin "$G" PLAYING 1)
start "$H" --ez huddle_pause true; sleep 4
paused=$(timer_origin "$G" PAUSED 0)
if [[ -n $origin && -n $paused ]]; then
  delta=$((paused - origin))
  if (( ${delta#-} <= 100 )); then say "guest Android timer" "PASS  $delta ms"
  else say "guest Android timer" "FAIL  $delta ms"; fi
else
  say "guest Android timer" "FAIL  missing state or wrong speed"
fi
start "$H" --ez huddle_resume true; sleep 6
start "$H" --ei huddle_seek 90000; sleep 12
log "$G" > "$OUT/guest-2.log"
errs=$(grep -o "err -\?[0-9]* ms" "$OUT/guest-2.log" | tail -4 | grep -o -- "-\?[0-9]*" | tr '\n' ' ')
worst=$(for e in $errs; do echo ${e#-}; done | sort -n | tail -1)
[ -n "$worst" ] && [ "$worst" -le 40 ] && say "pause/play/jump in sync" "PASS  $errs" || say "pause/play/jump in sync" "FAIL  ${errs:-no numbers}"

# Next song (should be the small Opus copy if the next one was FLAC).
start "$H" --ez huddle_next true; sleep 25
log "$G" > "$OUT/guest-3.log"
got2=$(grep " got " "$OUT/guest-3.log" | tail -1 | sed 's/.*Huddle *: //')
say "next song arrived" "${got2:+PASS  }${got2:-FAIL}"
errs=$(grep -o "err -\?[0-9]* ms" "$OUT/guest-3.log" | tail -5 | grep -o -- "-\?[0-9]*" | tr '\n' ' ')
worst=$(for e in $errs; do echo ${e#-}; done | sort -n | tail -1)
[ -n "$worst" ] && [ "$worst" -le 40 ] && say "next song in sync" "PASS  $errs" || say "next song in sync" "FAIL  ${errs:-no numbers}"

# Save the shared song on the guest.
# Never delete folders on a real phone. Look only in the folder named after the test phones.
start "$G" --ez huddle_save true; sleep 6
saved=$(adb -s "$G" shell "content query --uri content://media/external/audio/media --projection _display_name:_size --where \"relative_path LIKE 'Music/Huddles/Alex%Sam/'\"" 2>/dev/null | head -2 | tr '\n' ' ')
[[ "$saved" == Row:* ]] && say "save song on guest" "PASS  $saved" || say "save song on guest" "FAIL"

# Link drop on the guest: remove the route for 6 s, then back. The guest must rejoin.
DATA=$(adb -s "$G" shell settings get global mobile_data | tr -d '\r')   # turn data back on only if it was on
adb -s "$H" forward --remove tcp:47901 >/dev/null; adb -s "$G" shell svc wifi disable >/dev/null 2>&1; adb -s "$G" shell svc data disable >/dev/null 2>&1
sleep 2; adb -s "$H" forward tcp:47901 tcp:47820 >/dev/null; sleep 4
adb -s "$G" shell svc wifi enable >/dev/null 2>&1; [ "$DATA" = 1 ] && adb -s "$G" shell svc data enable >/dev/null 2>&1
adb -s "$G" logcat -c; sleep 15
log "$G" > "$OUT/guest-4.log"
grep -q "err " "$OUT/guest-4.log" && say "rejoin after a drop" "PASS" || say "rejoin after a drop" "CHECK (no sync lines after drop)"

# Screens for a look at the layout on this Android version.
adb -s "$H" exec-out screencap -p > "$OUT/host.png" 2>/dev/null
start "$G"; sleep 2; adb -s "$G" exec-out screencap -p > "$OUT/guest.png" 2>/dev/null

start "$G" --ez huddle_leave true; start "$H" --ez huddle_leave true
adb -s "$H" forward --remove tcp:47901 >/dev/null 2>&1; adb -s "$G" forward --remove tcp:47820 >/dev/null 2>&1
echo "logs: $OUT  ($(( $(date +%s) - t0 )) s)"
