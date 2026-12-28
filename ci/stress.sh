#!/usr/bin/env bash
# Stress tests on an emulator: kills, reboots, lost keys, revoked permissions, full storage, bad APKs.
# Each scenario prints PASS or FAIL with what happened. Fails if any did.
# usage: ci/stress.sh <app.apk> <test.apk> <folder of apk variants> <map.pmtiles>
APP=$1; TEST=$2; APKS=$3; MAP=$4; P=app.homing; OUT=stress-out; mkdir -p $OUT; : > $OUT/results.txt; : > $OUT/frozen.txt
. "$(dirname "$0")/lib.sh"
# What's on screen, and which apps have stopped responding (a frozen Homing is a failure, a slow emulator isn't).
front() { echo "| in front: $($A dumpsys window 2>/dev/null | grep -m1 mCurrentFocus | grep -oE '[^ ]+}' | tr -d '}\r') | not responding: $($A logcat -d -b all 2>/dev/null | grep -oE 'ANR in [A-Za-z0-9._]+' | sort | uniq -c | tr -s ' \r\n' ' ')"; }
# expect <scenario> <what must match> <what happened>
expect() { if echo "$3" | grep -qE -- "$2"; then r=PASS; else r=FAIL; fi; [ $r = FAIL ] && set -- "$1" "$2" "$3 $(front)"; echo "$r $1 => $3" | tee -a $OUT/results.txt; }
notes() { $A pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null; }
ready() { fresh; loc grant; bg grant; notes; run Device#prepare; clearlog; }
openapp() { $A am start -n $P/.ui.MainActivity >/dev/null 2>&1; }
share() { $A am start-foreground-service -n $P/.location.LocationService >/dev/null 2>&1; sleep 8; }
killit() { $A kill -9 $($A pidof $P | tr -d '\r'); }
told() { $A dumpsys notification --noredact | grep -q "Location sharing stopped" && echo yes || echo no; }
opens() { clearlog; for i in 1 2 3; do openapp; sleep 6; done; echo "crashes: $(fatals)"; }
scale() { for x in animator_duration_scale transition_animation_scale window_animation_scale; do $A settings put global $x $1; done; }
notes

# --- What it looks like, solid and glass. ONLY=looks does just this, and prints the pictures as text.
looks() {
  for l in glass solid; do
    ready; map; LIMIT=420 run Looks#$l; got="$(said 6 | tr "\n" ";")"; expect "Looks: $l" "$l at rest: [0-9]+ frames.*crashes: 0" "$got crashes: $(fatals) $(crashes)"
    [ $l = glass ] && expect "Glass only where Android can draw it" "glass on=$([ "$SDK" -ge 33 ] && echo true || echo false)" "$got"
    [ $l = glass ] && [ "$SDK" -ge 33 ] && { expect "Glass comes to rest" "glass at rest: [0-5] frames" "$got"; expect "Glass over the map is live" "glass moved map=[0-9]{1,3}\.[0-9] button=([1-9][0-9]*\.[0-9]|0\.[5-9])" "$got"; }
    [ "$ONLY" = looks ] && for f in $($A ls /data/data/$P/files/looks | tr -d '\r'); do $A "base64 -w 3000 /data/data/$P/files/looks/$f" | tr -d '\r' | sed "s/^/SHOT $SDK-$f /"; done
  done
}
[ "$ONLY" = looks ] && { looks; echo "==== $(grep -c ^PASS $OUT/results.txt) passed, $(grep -c ^FAIL $OUT/results.txt) failed (API $SDK)"; exit $(($(grep -c ^FAIL $OUT/results.txt) > 0)); }
[ "${REPEAT:-0}" -gt 0 ] || looks

[ "${REPEAT:-0}" -gt 0 ] || {
run MigrationStress; expect "Data from every older version" "OK \(1 test\)" "$(tail -1 $OUT/last.txt) $(why)"

# --- SOS
ready; run Device#sos; expect "SOS" "sos active=true serviceRunning=true.*crashes: 0" "$(said) crashes: $(fatals) $(crashes)"
fresh; loc grant; notes; run Device#prepare; loc revoke; bg revoke; clearlog; run Device#sos; expect "2 SOS with location not allowed" "sos active=true serviceRunning=true.*crashes: 0" "$(said) crashes: $(fatals) $(crashes) $(why)"
expect "2 Opening Homing after that" "crashes: 0" "$(opens)"
ready; run Screens#sosTap; expect "7 One tap on SOS" "started an SOS: false" "$(said) $(why)"
ready; run Screens#sosHoldTimes; expect "7 Holding SOS" "1.0 s: false, 1.7 s: false, 2.6 s: true" "$(said) $(why)"
scale 0; ready; run Screens#sosTap; expect "7 One tap on SOS, animations removed" "started an SOS: false" "$(said) $(why)"
ready; run Screens#sosHoldTimes; expect "7 Holding SOS, animations removed" "1.0 s: false, 1.7 s: false, 2.6 s: true" "$(said) $(why)"
scale 10; ready; run Screens#sosHoldTimes; expect "7 Holding SOS, animations slowed" "1.0 s: false, 1.7 s: false, 2.6 s: true" "$(said) $(why)"; scale 1
ready; run Screens#sosByScreenReader; expect "22 SOS with a screen reader" "asked=true sentBeforeConfirming=false confirmed=true active=true" "$(said) $(why)"
ready; run Device#sos; share; killit; sleep 5; a=$(service); sleep 40; expect "Killed during an SOS" "^running, running" "$a, $(service)"; run Device#state; expect "SOS still on after being killed" "sos=true" "$(said)"
ready; share; $A input keyevent HOME; killit; sleep 5; a=$(service); sleep 40; expect "Killed while sharing" "^running, running" "$a, $(service)"
ready; run Device#silentWhilePaused; l=$(said 2 | sed 's/^[a-z]*: //' | sort -u | wc -l); expect "Silent SOS while paused shows nothing new" "^1 .*paused" "$l different: $(said)"
if [ "$SDK" -ge 33 ]; then
  ready; $A pm revoke $P android.permission.POST_NOTIFICATIONS; run Device#partnerSos; run Device#outbox; expect "6 Partner's SOS with notifications off is reported back" "sos_muted" "$(said)"
fi
ready; run Device#partnerSos; run Device#outbox; expect "Partner's SOS with notifications on" "outbox \[.*\]" "$(said)"; expect "6 No false report with notifications on" "0" "$(said | grep -c sos_muted)"

# --- Full storage (as another app would fill it)
ready; share; $A "am force-stop $P; mkdir -p /data/local/tmp/f; chown shell /data/local/tmp/f"
$A 'su shell sh -c "i=0; while fallocate -l 200000000 /data/local/tmp/f/\$i 2>/dev/null; do i=\$((i+1)); done; for s in 20000000 2000000 200000 20000 4096; do while fallocate -l \$s /data/local/tmp/f/\$i 2>/dev/null; do i=\$((i+1)); done; done"' >/dev/null 2>&1
free=$($A df /data | tail -1 | tr -s ' ' | cut -d' ' -f4 | tr -d '\r'); spare=$($A ls -la /data/data/$P/files/spare | tr -s ' ' | cut -d' ' -f5 | tr -d '\r')
uid=$($A stat -c %u /data/data/$P | tr -d '\r'); room=$($A "su $uid dd if=/dev/zero of=/data/data/$P/cache/x bs=4096 count=2048 2>&1; rm -f /data/data/$P/cache/x" | tr -d '\r' | grep -oE 'No space left|[0-9]+ bytes' | head -1)
clearlog; run Device#sos; s="$(said) $(why)"; $A rm -rf /data/local/tmp/f; expect "5 SOS with storage full" "sos active=true serviceRunning=true" "$s crashes: $(fatals) (app writing 8 MB first: $room; spare $spare)"

# --- Sharing stopping
ready; share; $A pm revoke $P android.permission.ACCESS_FINE_LOCATION; $A pm revoke $P android.permission.ACCESS_COARSE_LOCATION; sleep 40; expect "3 Location permission taken away" "running, told: yes" "$(service), told: $(told) $(crashes)"
ready; share; $A settings put secure location_mode 0; sleep 25; expect "3 Location switched off for the phone" "running, told: yes, crashes: 0" "$(service), told: $(told), crashes: $(fatals) $(crashes)"
$A settings put secure location_mode 3; sleep 8; expect "3 Location switched back on" "running, told: no" "$(service), told: $(told)"
ready; openapp; sleep 20; $A sync; adb reboot; sleep 20; booted; sleep 90; expect "Restart, location all the time" "running, told: no" "$(service), told: $(told)"
bg revoke; openapp; sleep 20; $A sync; adb reboot; sleep 20; booted; sleep 90; expect "3 Restart, location while using the app" "running, told: yes" "$(service), told: $(told) $(crashes)"
ready; share; $A date -s @$(($($A date +%s | tr -d '\r') + 86400)) >/dev/null 2>&1; sleep 15; expect "Clock jumps a day while sharing" "running, crashes: 0" "$(service), crashes: $(fatals)"; $A date -s @$(date +%s) >/dev/null 2>&1

}

# --- The SOS alarm on silent, and screens (REPEAT=n does only these, n times over)
for i in $(seq 1 $((${REPEAT:-0} > 0 ? REPEAT : 1))); do
ready; $A cmd notification allow_dnd $P >/dev/null 2>&1; [ "$SDK" -ge 37 ] && $A cmd audio set-enable-hardening throw
run Device#partnerSosOnSilent; expect "Partner's SOS on silent" "silent=true rings=true full=true muted=false channel=partner_sos_ringing afterwards rings=false volumeBack=true" "$(said) $(why)"
ready; map; run Screens#mapOpens; expect "Map opens" "map open=true crashes: 0" "$(said) crashes: $(fatals)"
run Screens#rotateOnTheMap; expect "Rotating on the map" "open=true locked=false crashes: 0" "$(said) crashes: $(fatals)"
run Screens#draftSurvivesSwitchingApps; expect "26 Half-made place after switching apps" "opened=true keptAfterSwitching=true" "$(said)"
run Device#badPosition; clearlog; for i in 1 2 3; do run Screens#mapOpens; done; expect "23 Impossible position" "map open=true crashes: 0" "$(said) crashes: $(fatals)"
$A settings put system font_scale 2.0; run Screens#lockScreen; expect "PIN screen, double-size text" "enterVisible=true zeroVisible=true" "$(said)"
fresh; run Screens#setupAtLargeText; expect "Setup, double-size text" "reachedPin=true nextShown=Rect" "$(said)"; $A settings put system font_scale 1.0
fresh; run Screens#setupInterrupted; expect "Setup, interrupted" "atPin=true afterRotating=true afterSwitchingApps=true" "$(said)"
frozen >> $OUT/frozen.txt; expect "Never froze" "^so far: $" "so far: $(cat $OUT/frozen.txt)"
done
[ "${REPEAT:-0}" -gt 0 ] || {

# --- Data that can't be read
ready; run Device#loseKey; $A am force-stop $P; expect "15 Key lost" "crashes: 0" "$(opens)"; run Screens#startAgain; expect "15 Key lost, start again" "offered=true reachedSetup=true" "$(said) $(why)"
ready; run Device#damageDatabase; $A am force-stop $P; expect "15 Damaged database" "crashes: 0" "$(opens)"; share; expect "15 Damaged database, sharing started" "crashes: 0" "crashes: $(fatals) $(crashes)"; run Screens#startAgain; expect "15 Damaged database, start again" "offered=true reachedSetup=true" "$(said) $(why)"
ready; map; run Device#halfErase; $A am force-stop $P; clearlog; run Screens#whatShows; expect "15 Erase cut off half way finishes" "Get started" "$(said) crashes: $(fatals)"
run Device#files; expect "15 The map is kept" "map.pmtiles" "$(said | grep -o 'maps/map.pmtiles:[0-9]*')"
ready; run Device#erase; run Device#files; expect "Erase leaves nothing of yours" "^0 " "$(said | grep -oE 'homing.db|homing_keys|tor/' | wc -l) left"

# --- APKs and installing
ready; $A mkdir -p /data/data/$P/files/apks; for f in $APKS/*; do adb push -q $f /data/local/tmp/a >/dev/null; $A cp /data/local/tmp/a /data/data/$P/files/apks/$(basename $f); done
$A "chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/files; restorecon -R /data/data/$P/files"; clearlog; run Device#checkApks; got=$(said 12 | tr '\n' ' ')
expect "Homing's check: newer" "newer-[0-9]*.apk -> ACCEPTED" "$got"
expect "Homing's check: half and older" "half-[0-9]*.apk -> Not a working.*older-[0-9]*.apk -> Already up to date" "$got"
[ "$SDK" -ge 34 ] && expect "Homing's check: tampered and wrongly signed" "tampered-[0-9]*.apk -> Not a working.*wrongkey-[0-9]*.apk -> Signed with a different key" "$got"
for f in $APKS/*; do case $f in *newer*) ;; *) expect "Android refuses $(basename $f)" "INSTALL_" "$(adb install -r $f 2>&1 | tr -d '\r' | grep -oE 'Success|INSTALL[A-Z_]*' | head -1)";; esac; done
ready; share; N=$(ls $APKS/newer*); S=$($A pm install-create -r | grep -o "[0-9]*" | head -1); head -c 5000000 $N > /tmp/half; adb push -q /tmp/half /data/local/tmp/h >/dev/null; $A pm install-write -S $(stat -c %s $N) $S base /data/local/tmp/h >/dev/null 2>&1; r=$($A pm install-commit $S 2>&1 | tr -d '\r' | head -1 | cut -c1-60); run Device#state
expect "Install cut off half way" "Failure.*paired=true" "$r | $(said)"
share; adb install -r $N >/dev/null; sleep 25; expect "Real update while sharing" "running" "$(service), $($A dumpsys package $P | grep -o 'versionCode=[0-9]*' | head -1)"

}

echo "==== $(grep -c ^PASS $OUT/results.txt) passed, $(grep -c ^FAIL $OUT/results.txt) failed (API $SDK)"; ! grep ^FAIL $OUT/results.txt
