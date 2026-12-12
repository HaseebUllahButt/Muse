#!/usr/bin/env bash
# Huddle failure tests on two Android devices (emulators). Run pair-test.sh style setup, then break things.
# Usage: tools/huddle/fail-test.sh <host-serial> <guest-serial> <apk> <songs-dir> [package]
# Needs /tmp/hcore (compiled core + HuddleTest) for the laptop as a third phone.
set -uo pipefail
H=$1 G=$2 APK=$3 SONGS=$4 P=${5:-dev.player.hdtest}
OUT=/tmp/hd-fail-$H-$G; rm -rf "$OUT"; mkdir -p "$OUT"
A="dev.player.huddle.HuddleActivity"
say() { printf '%-40s %s\n' "$1" "$2" | tee -a "$OUT/summary.txt"; }
start() { adb -s "$1" shell "am start -n $P/$A $(printf '%q ' "${@:2}")" >/dev/null 2>&1; }
log() { adb -s "$1" logcat -d -s Huddle AndroidRuntime 2>/dev/null; }
# Waits up to $3 s for a Huddle state line on $1 that matches $2. Prints the seconds taken, or nothing.
waitstate() {
  local t0=$(date +%s.%N)
  for _ in $(seq 1 $(( $3 * 2 ))); do
    if adb -s "$1" logcat -d -s Huddle 2>/dev/null | grep "state " | grep -qE "$2"; then
      awk -v a="$t0" -v b="$(date +%s.%N)" "BEGIN{printf \"%.1f\", b-a}"; return 0; fi
    sleep 0.5
  done
  return 1
}
# Worst of the last $2 sync errors on the guest (ms), with the list.
sync() {
  local errs worst
  errs=$(log "$1" | grep -o "err -\?[0-9]* ms" | tail -"$2" | grep -o -- "-\?[0-9]*" | tr '\n' ' ')
  worst=$(for e in $errs; do echo ${e#-}; done | sort -n | tail -1)
  echo "${worst:-999}|$errs"
}
check_sync() {   # name, max ms
  local r; r=$(sync "$G" 5); local w=${r%%|*}
  [ "$w" -le "$2" ] && say "$1" "PASS  ${r#*|}" || say "$1" "FAIL  ${r#*|}"
}
crash() { log "$1" | grep -q "FATAL EXCEPTION" ; }
pid() { adb -s "$1" shell pidof "$P" | tr -d '\r'; }
join() { adb -s "$G" logcat -c; start "$G" --es huddle_join 10.0.2.2:47901; }

# ---- setup (same as pair-test.sh) ----
adb -s "$H" root >/dev/null 2>&1; sleep 3; adb -s "$H" wait-for-device   # freeze tests need admin on the host (emulators allow it)
for d in "$H" "$G"; do
  adb -s "$d" install -r -g "$APK" >/dev/null 2>&1 || adb -s "$d" install -r "$APK" >/dev/null
  adb -s "$d" shell pm clear "$P" >/dev/null 2>&1
  adb -s "$d" shell rm -rf /sdcard/Music/Huddle >/dev/null 2>&1
  adb -s "$d" shell dumpsys deviceidle whitelist +"$P" >/dev/null 2>&1
  for perm in READ_EXTERNAL_STORAGE READ_MEDIA_AUDIO POST_NOTIFICATIONS NEARBY_WIFI_DEVICES ACCESS_FINE_LOCATION \
              BLUETOOTH_SCAN BLUETOOTH_CONNECT BLUETOOTH_ADVERTISE; do
    adb -s "$d" shell pm grant "$P" "android.permission.$perm" >/dev/null 2>&1
  done
  adb -s "$d" shell am force-stop "$P"; adb -s "$d" logcat -c
  adb -s "$d" emu network delay none >/dev/null 2>&1
done
adb -s "$H" shell mkdir -p /sdcard/Music/hdtest
for f in "$SONGS"/*; do adb -s "$H" push "$f" /sdcard/Music/hdtest/ >/dev/null; done
PATHS=$(for f in "$SONGS"/*; do printf '/sdcard/Music/hdtest/%s,' "$(basename "$f")"; done); PATHS=${PATHS%,}
host_up() {   # start the app muted, host, play the test songs
  adb -s "$H" shell am start -n "$P/dev.player.MainActivity" --ez debug_mute true --es debug_name Alex >/dev/null 2>&1; sleep 3
  adb -s "$H" forward tcp:47901 tcp:47820 >/dev/null
  start "$H" --ez huddle_host true; sleep 2
  start "$H" --es huddle_play_paths "$PATHS"; sleep 2
}
adb -s "$G" shell am start -n "$P/dev.player.MainActivity" --ez debug_mute true --es debug_name Sam >/dev/null 2>&1
adb -s "$G" forward tcp:47820 tcp:47820 >/dev/null 2>&1
host_up
join
s=$(waitstate "$G" "JOINED" 20) && say "1. guest joins" "PASS  ${s} s" || say "1. guest joins" "FAIL"
sleep 25; check_sync "   in sync" 40

# ---- 2. host app frozen for 6 s (a hiccup): guest must not drop ----
adb -s "$G" logcat -c
HP=$(pid "$H"); adb -s "$H" shell kill -STOP "$HP"; sleep 6; adb -s "$H" shell kill -CONT "$HP"; sleep 15
log "$G" | grep "state " | grep -q "JOINING" && say "2. 6 s host freeze: guest stays" "FAIL  guest dropped" || say "2. 6 s host freeze: guest stays" "PASS"
check_sync "   in sync after the freeze" 40

# ---- 3. host frozen for good (phone walked away): guest notices, retries, then gives up ----
adb -s "$G" logcat -c
HP=$(pid "$H"); adb -s "$H" shell kill -STOP "$HP"
s=$(waitstate "$G" "JOINING.*Reconnecting" 25) && say "3. silent host: guest notices" "PASS  ${s} s" || say "3. silent host: guest notices" "FAIL (still joined after 25 s)"
s=$(waitstate "$G" "IDLE" 50) && say "   gives up with a message" "PASS  $(log "$G" | grep "state IDLE" | tail -1 | sed 's/.*state //')" || say "   gives up with a message" "FAIL"
adb -s "$H" shell kill -CONT "$HP"; sleep 3
crash "$H" && say "   host survives the freeze" "FAIL" || say "   host survives the freeze" "PASS"

# ---- 4. host app killed, comes back within 30 s: guest rejoins by itself ----
join; waitstate "$G" "JOINED" 20 >/dev/null; sleep 8; adb -s "$G" logcat -c
adb -s "$H" shell am force-stop "$P"
s=$(waitstate "$G" "Reconnecting" 10) && say "4. host killed: guest tries to rejoin" "PASS  ${s} s" || say "4. host killed: guest tries to rejoin" "FAIL"
sleep 4; host_up
s=$(waitstate "$G" "JOINED" 30) && say "   rejoins when host is back" "PASS  ${s} s" || say "   rejoins when host is back" "FAIL"
sleep 20; check_sync "   in sync after rejoin" 40

# ---- 5. host ends the Huddle ----
adb -s "$G" logcat -c; start "$H" --ez huddle_leave true
s=$(waitstate "$G" "IDLE.*ended" 10) && say "5. host ends: guest told" "PASS  ${s} s" || say "5. host ends: guest told" "FAIL  $(log "$G" | grep 'state ' | tail -1)"
start "$H" --ez huddle_host true; sleep 2; start "$H" --es huddle_play_paths "$PATHS"; sleep 2

# ---- 6. guest killed, then back ----
join; waitstate "$G" "JOINED" 20 >/dev/null; sleep 5
adb -s "$H" logcat -c; adb -s "$G" shell am force-stop "$P"; sleep 3
adb -s "$G" shell am start -n "$P/dev.player.MainActivity" --ez debug_mute true --es debug_name Sam >/dev/null 2>&1; sleep 3
join
s=$(waitstate "$G" "JOINED" 20) && say "6. guest killed and back: rejoins" "PASS  ${s} s" || say "6. guest killed and back: rejoins" "FAIL"
sleep 20; check_sync "   in sync" 40
crash "$H" && say "   host no crash" "FAIL" || say "   host no crash" "PASS"

# ---- 7. slow, jittery network on the guest (35-200 ms each way) ----
adb -s "$G" emu network delay umts >/dev/null; adb -s "$G" logcat -c; sleep 30
check_sync "7. jittery network: in sync" 40
start "$H" --ei huddle_seek 60000; sleep 15
check_sync "   jump on jittery network" 40
adb -s "$G" emu network delay none >/dev/null

# ---- 8. button spam on the host: 8 skips and 8 jumps in 4 s, guest ends on the same song ----
adb -s "$G" logcat -c; adb -s "$H" logcat -c
for i in 1 2 3 4 5 6 7 8; do start "$H" --ez huddle_next true; start "$H" --ei huddle_seek $(( i * 15000 )); done
sleep 40
crash "$H" || crash "$G" && say "8. button spam: no crash" "FAIL" || say "8. button spam: no crash" "PASS"
check_sync "   ends in sync" 40

# ---- 9. a third phone (the laptop) joins at the same time ----
adb -s "$G" logcat -c
timeout 50 java -cp /tmp/hcore HuddleTest guest 127.0.0.1:47901 40 > "$OUT/laptop-guest.log" 2>&1
lj=$(grep -c "^joined" "$OUT/laptop-guest.log"); ld=$(grep -m1 "^download .*: true" "$OUT/laptop-guest.log")
[ "$lj" -ge 1 ] && [ -n "$ld" ] && say "9. third phone (laptop) joins, gets song" "PASS  ${ld#download }" || say "9. third phone (laptop) joins, gets song" "FAIL  $(tail -2 "$OUT/laptop-guest.log" | tr '\n' ' ')"
check_sync "   emulator guest still in sync" 40

# ---- 10. ask first: turned away, then let in and removed ----
start "$G" --ez huddle_leave true; sleep 2
start "$H" --ez huddle_ask_first true; sleep 1
join; waitstate "$G" "JOINING" 10 >/dev/null; sleep 3
start "$H" --ez huddle_deny_all true
s=$(waitstate "$G" "IDLE.*not let you in" 10) && say "10. ask first: guest turned away" "PASS  ${s} s" || say "10. ask first: guest turned away" "FAIL  $(log "$G" | grep 'state ' | tail -1)"
join; sleep 4; start "$H" --ez huddle_allow_all true
s=$(waitstate "$G" "JOINED" 10) && say "    let in after asking" "PASS  ${s} s" || say "    let in after asking" "FAIL"
sleep 5; adb -s "$G" logcat -c; start "$H" --ez huddle_kick_all true
s=$(waitstate "$G" "IDLE.*removed" 10) && say "    removed by the host" "PASS  ${s} s" || say "    removed by the host" "FAIL  $(log "$G" | grep 'state ' | tail -1)"
start "$H" --ez huddle_ask_first false

# ---- end ----
log "$H" > "$OUT/host.log"; log "$G" > "$OUT/guest.log"
grep -q "FATAL EXCEPTION" "$OUT/host.log" "$OUT/guest.log" && say "no crash in the whole run" "FAIL (see logs)" || say "no crash in the whole run" "PASS"
start "$G" --ez huddle_leave true; start "$H" --ez huddle_leave true
adb -s "$H" forward --remove tcp:47901 >/dev/null 2>&1; adb -s "$G" forward --remove tcp:47820 >/dev/null 2>&1
echo "logs: $OUT"
