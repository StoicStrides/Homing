#!/usr/bin/env bash
# Stress tests on an emulator: kills, reboots, lost keys, revoked permissions, bad APKs. Prints one line per scenario.
# usage: ci/stress.sh <app.apk> <test.apk> <folder of apk variants> <map.pmtiles>
APP=$1; TEST=$2; APKS=$3; MAP=$4; P=app.homing; OUT=stress-out; mkdir -p $OUT
A="adb shell"; adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
run() { timeout 150 $A am instrument -w -e class "app.homing.stress.$1" $P.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tr -d '\r' | grep -vE "^$|Time:" | tail -8 > $OUT/last.txt; }
said() { adb logcat -d -s STRESS:I | grep -o "STRESS *: .*" | sed 's/STRESS *: //' | tail -${1:-1}; }
crashes() { adb logcat -b crash -d | grep -E "FATAL EXCEPTION|Process: $P|^.*E AndroidRuntime: (java|android|kotlin|net|org)[^ ]*(Exception|Error)" | grep -v "at " | sed 's/.*AndroidRuntime: //' | tail -4 | tr '\n' ' '; }
clearlog() { adb logcat -c; adb logcat -b crash -c; }
report() { echo "## $1 => $2"; echo "$1 => $2" >> $OUT/results.txt; }
fresh() { $A pm clear $P >/dev/null; clearlog; }
loc() { for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do $A pm $1 $P android.permission.$p; done 2>/dev/null; }
bg() { $A pm $1 $P android.permission.ACCESS_BACKGROUND_LOCATION 2>/dev/null; }
service() { $A dumpsys activity services $P | grep -q "LocationService" && echo running || echo "NOT running"; }
map() { $A mkdir -p /data/data/$P/files/maps; adb push -q "$MAP" /data/local/tmp/m >/dev/null; $A "cp /data/local/tmp/m /data/data/$P/files/maps/map.pmtiles; chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/files; restorecon -R /data/data/$P/files"; }
booted() { adb wait-for-device; for i in $(seq 1 90); do [ "$($A getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done; adb root >/dev/null 2>&1; sleep 3; adb wait-for-device; }
SDK=$($A getprop ro.build.version.sdk | tr -d '\r'); echo "Android API $SDK"
adb install -r "$APP" >/dev/null && adb install -r "$TEST" >/dev/null || { echo "install failed"; exit 1; }
$A pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null

run MigrationStress; report "migrations 1-11 to 12" "$(tail -1 $OUT/last.txt)"

fresh; loc grant; bg grant; run Device#prepare; loc revoke; bg revoke; clearlog
run Device#sos; report "A2 SOS with location permission off" "$(said) | crash: $(crashes)"
run Device#state; report "A2 after that" "$(said)"

fresh; loc grant; bg grant; run Device#prepare; clearlog; run Device#sos; report "SOS with permission (control)" "$(said) | crash: $(crashes)"

fresh; loc grant; bg grant; run Device#prepare; clearlog
$A am start -n $P/.ui.SosActivity >/dev/null; sleep 3; run Screens#sosButtonForScreenReaders; report "B14 SOS button for screen readers" "$(said)"
$A am force-stop $P; $A am start -n $P/.ui.SosActivity >/dev/null; sleep 3; run Screens#sosHold; report "SOS hold" "$(said 2 | tr '\n' ' ')| crash: $(crashes)"
pid=$($A pidof $P | tr -d '\r'); $A kill -9 $pid; sleep 20; report "Homing killed during an SOS, 20 s later" "service $(service)"; run Device#state; report "SOS after being killed" "$(said)"

$A pm revoke $P android.permission.POST_NOTIFICATIONS 2>/dev/null; clearlog; run Device#partnerSos
report "A7 partner SOS with notifications off" "shown: $($A dumpsys notification --noredact | grep -c "sent an SOS") | $(tail -1 $OUT/last.txt)"
$A pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null; run Device#partnerSos
report "Partner SOS with notifications on (control)" "shown: $($A dumpsys notification --noredact | grep -c "sent an SOS")"

fresh; loc grant; bg grant; run Device#prepare; map; clearlog
run Screens#mapOpens; report "Map opens (control)" "$(said) | crash: $(crashes)"
run Screens#rotateOnTheMap; report "Rotating 8 times on the map" "$(said) | crash: $(crashes)"
run Screens#draftSurvivesSwitchingApps; report "B15 half-made place after switching apps" "$(said) | crash: $(crashes)"
adb pull -q /data/data/$P/cache/shots $OUT/normal >/dev/null 2>&1
$A settings put system font_scale 2.0; run Screens#lockScreen; report "PIN screen at double text size" "$(said)"; run Screens#mapOpens
$A am start -n $P/.ui.SosActivity >/dev/null; sleep 2; run Screens#sosButtonForScreenReaders; adb pull -q /data/data/$P/cache/shots $OUT/large >/dev/null 2>&1; $A settings put system font_scale 1.0
clearlog; run Device#badPosition; for i in 1 2 3; do run Screens#mapOpens; done; report "B11 impossible position, map opened 3 times" "$(said) | crash: $(crashes)"

fresh; loc grant; bg grant; run Device#prepare; run Device#loseKey; $A am force-stop $P; clearlog
for i in 1 2 3; do $A am start -n $P/.ui.MainActivity >/dev/null 2>&1; sleep 6; done; report "B12 phone loses Homing's key, opened 3 times" "alive: $($A pidof $P >/dev/null && echo yes || echo no) | crash: $(crashes)"
fresh; run Device#prepare; run Device#halfErase; $A am force-stop $P; clearlog
for i in 1 2 3; do $A am start -n $P/.ui.MainActivity >/dev/null 2>&1; sleep 6; done; report "B12b erase cut off after its first step" "alive: $($A pidof $P >/dev/null && echo yes || echo no) | crash: $(crashes)"
fresh; run Device#prepare; run Device#damageDatabase; $A am force-stop $P; clearlog
for i in 1 2; do $A am start -n $P/.ui.MainActivity >/dev/null 2>&1; sleep 6; done; report "B12c damaged database" "alive: $($A pidof $P >/dev/null && echo yes || echo no) | crash: $(crashes)"; run Device#state; report "B12c what's left" "$(said)"
fresh; run Device#prepare; run Device#erase; run Device#files; report "Full erase leaves" "$(said)"

fresh; loc grant; bg revoke; run Device#prepare; $A am start -n $P/.ui.MainActivity >/dev/null; sleep 3; clearlog; adb reboot; sleep 20; booted; sleep 60
report "B13 restart with location 'while using' only" "service $(service), told: $($A dumpsys notification --noredact | grep -c "Location sharing stopped")"
bg grant; adb reboot; sleep 20; booted; sleep 60; report "Restart with location 'all the time' (control)" "service $(service)"

# Android takes permissions back from apps nobody opens. Homing's sharing is running the whole time.
if [ "$SDK" -ge 30 ]; then
  C=$($A pm list packages | grep -o "[a-z.]*permissioncontroller" | head -1); $A input keyevent HOME
  $A device_config put permissions auto_revoke_unused_threshold_millis2 1000; $A device_config put permissions auto_revoke_check_frequency_millis 1000; $A device_config put app_hibernation app_hibernation_enabled true
  sleep 5; before=$(service)
  for j in 2 5; do $A cmd jobscheduler run -u 0 -f $C $j >/dev/null 2>&1; sleep 15; done
  g=$($A dumpsys package $P | grep "ACCESS_FINE_LOCATION: granted" | head -1 | tr -d '\r '); report "A3 not opened for months" "service before: $before, after: $(service), $g"
  bg grant; loc grant; $A cmd deviceidle whitelist +$P >/dev/null; $A monkey -p $P 1 >/dev/null 2>&1; sleep 4; $A input keyevent HOME; sleep 6
  for j in 2 5; do $A cmd jobscheduler run -u 0 -f $C $j >/dev/null 2>&1; sleep 15; done
  g=$($A dumpsys package $P | grep "ACCESS_FINE_LOCATION: granted" | head -1 | tr -d '\r '); report "A3 same, battery optimisation off" "service: $(service), $g"
fi

# A silent SOS must not change what this phone shows, even if sharing was paused.
fresh; loc grant; bg grant; run Device#prepare; run Device#silentWhilePaused; report "Silent SOS while paused" "$(said 2 | tr '\n' ' ')"

fresh; $A settings put system font_scale 2.0; run Screens#setupAtLargeText; report "Setup at double text size" "$(said 2 | tr "\n" " ")"; $A settings put system font_scale 1.0
fresh; run Screens#setupInterrupted; report "Setup, switching apps and rotating half way" "$(said)"

fresh; loc grant; bg grant; run Device#prepare; $A am start -n $P/.ui.MainActivity >/dev/null; sleep 5; $A am force-stop $P; sleep 30; report "Force stopped, 30 s later" "service $(service)"

fresh; loc grant; bg grant; run Device#prepare; clearlog
$A 'i=0; while fallocate -l 200000000 /data/local/tmp/fill$i 2>/dev/null; do i=$((i+1)); done; dd if=/dev/zero of=/data/local/tmp/fillz bs=4096 2>/dev/null'; free=$($A df /data | tail -1 | tr -s ' ' | cut -d' ' -f4 | tr -d '\r')
run Device#sos; $A 'rm -f /data/local/tmp/fill*'; report "A8 SOS with storage really full (free: $free kB)" "$(said) | $(tail -1 $OUT/last.txt) | crash: $(crashes)"

$A mkdir -p /data/data/$P/files/apks; for f in $APKS/*; do adb push -q $f /data/local/tmp/a >/dev/null; $A cp /data/local/tmp/a /data/data/$P/files/apks/$(basename $f); done
$A "chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/files; restorecon -R /data/data/$P/files"; clearlog; run Device#checkApks; said 12 | while read -r l; do report "Homing's check" "$l"; done
for f in $APKS/*; do case $f in *newer*) ;; *) report "Android's own check: $(basename $f)" "$(adb install -r $f 2>&1 | tr -d '\r' | grep -oE 'Success|INSTALL[A-Z_]*' | head -1)";; esac; done

# An install cut off half way, then done properly while sharing is running.
fresh; loc grant; bg grant; run Device#prepare; $A am start -n $P/.ui.MainActivity >/dev/null; sleep 5
N=$(ls $APKS/newer*); S=$($A pm install-create -r | grep -o "[0-9]*" | head -1); head -c 5000000 $N > /tmp/half; adb push -q /tmp/half /data/local/tmp/h >/dev/null; $A pm install-write -S $(stat -c %s $N) $S base /data/local/tmp/h >/dev/null 2>&1; r=$($A pm install-commit $S 2>&1 | tr -d '\r' | head -1); run Device#state
report "Install cut off half way" "$r | $(said)"
adb install -r $N >/dev/null; sleep 25; report "After a real update, untouched for 25 s" "service $(service), version $($A dumpsys package $P | grep -o 'versionCode=[0-9]*' | head -1)"
