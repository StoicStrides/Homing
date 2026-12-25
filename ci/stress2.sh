#!/usr/bin/env bash
# Second set of stress tests: SOS screen, being killed, restarts, full storage, lost keys. Usage as ci/stress.sh.
APP=$1; TEST=$2; APKS=$3; MAP=$4; P=app.homing; OUT=stress-out; mkdir -p $OUT
. "$(dirname "$0")/lib.sh"
$A pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null
ready() { fresh; loc grant; bg grant; $A pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null; run Device#prepare; clearlog; }
openapp() { $A am start -n $P/.ui.MainActivity >/dev/null 2>&1; }

ready; run Screens#sosButtonForScreenReaders; report "B14 SOS button for screen readers" "$(said) $(why)"
ready; run Screens#sosHold; report "SOS hold" "$(said 3 | tr '\n' ' ') $(why)| crash: $(crashes)"

fresh; loc grant; run Device#prepare; loc revoke; bg revoke; clearlog; run Device#sos; report "A2 SOS with location off: how far it got" "$(said) | $(why)"
clearlog; for i in 1 2 3; do openapp; sleep 6; done; report "A2 opening Homing 3 times afterwards" "crashes: $(fatals) | $(crashes)"

ready; run Device#sos; openapp; sleep 10; report "SOS on, Homing open" "service $(service)"
$A input keyevent HOME; sleep 2; $A kill -9 $($A pidof $P | tr -d '\r'); for t in 5 15 30 60; do sleep $((t==5?5:t/2)); report "Killed during an SOS, about $t s later" "service $(service)"; done

ready; map; $A am force-stop $P; for i in 1 2 3; do openapp; sleep 6; done; report "Opening 3 times (control)" "crashes: $(fatals)"
run Device#loseKey; $A am force-stop $P; clearlog; for i in 1 2 3; do openapp; sleep 6; done; report "B12 key lost, opened 3 times" "crashes: $(fatals) $(crashes)"
ready; run Device#halfErase; $A am force-stop $P; clearlog; for i in 1 2 3; do openapp; sleep 6; done; report "B12b half erased, opened 3 times" "crashes: $(fatals)"
ready; run Device#damageDatabase; $A am force-stop $P; clearlog; for i in 1 2 3; do openapp; sleep 6; done; report "B12c damaged database, opened 3 times" "crashes: $(fatals), database still there: $($A ls /data/data/$P/databases | grep -c '^homing.db')"

ready; map; run Screens#draftSurvivesSwitchingApps; report "B15 half-made place" "$(said 3 | tr '\n' ' ')"
run Device#badPosition; clearlog; for i in 1 2 3; do run Screens#mapOpens; done; report "B11 impossible position, unlocked 3 times" "crashes: $(fatals) $(crashes)"

ready; openapp; sleep 20; $A sync; report "Before restarting" "stopped flag: $($A dumpsys package $P | grep -o 'stopped=[a-z]*' | head -1), service $(service)"
adb reboot; sleep 20; booted; sleep 90; report "Restart, location all the time (control)" "service $(service)"
bg revoke; openapp; sleep 20; $A sync; clearlog; adb reboot; sleep 20; booted; sleep 90
report "B13 restart, location while using only" "service $(service), told: $($A dumpsys notification --noredact | grep -A25 "pkg=$P" | grep -oE 'android.title=String \([^)]*\)' | sort -u | tr '\n' ' ') | crash: $(crashes)"

ready; $A 'i=0; while fallocate -l 200000000 /data/local/tmp/fill$i 2>/dev/null; do i=$((i+1)); done; dd if=/dev/zero of=/data/local/tmp/fillz bs=4096 2>/dev/null; dd if=/dev/zero of=/data/local/tmp/fillx bs=512 2>/dev/null'
free=$($A df /data | tail -1 | tr -s ' ' | cut -d' ' -f4 | tr -d '\r'); run Device#sos; $A 'rm -f /data/local/tmp/fill*'; report "A8 SOS with storage really full (free: $free kB)" "$(said) | $(why) | crash: $(crashes)"
