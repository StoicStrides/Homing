#!/usr/bin/env bash
# Third set: not opened for months, silent SOS while paused, clock changes while sharing. Usage as ci/stress.sh.
APP=$1; TEST=$2; APKS=$3; MAP=$4; P=app.homing; OUT=stress-out; mkdir -p $OUT
. "$(dirname "$0")/lib.sh"
ready() { fresh; loc grant; bg grant; $A pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null; run Device#prepare; clearlog; }
share() { $A am start-foreground-service -n $P/.location.LocationService >/dev/null 2>&1; sleep 8; }
openapp() { $A am start -n $P/.ui.MainActivity >/dev/null 2>&1; }
granted() { $A dumpsys package $P | grep "ACCESS_FINE_LOCATION: granted" | head -1 | grep -o "granted=[a-z]*"; }

ready; run Screens#sosTap; report "One tap on the SOS button" "$(said) $(why)"
ready; run Screens#sosHoldTimes; report "Holding the SOS button" "$(said) $(why)"
$A settings put global animator_duration_scale 0; $A settings put global transition_animation_scale 0; $A settings put global window_animation_scale 0
ready; run Screens#sosTap; report "One tap on the SOS button with Remove animations on" "$(said) $(why)"
$A settings put global animator_duration_scale 10; ready; run Screens#sosHoldTimes; report "Holding the SOS button with animations slowed (10x)" "$(said) $(why)"
for x in animator_duration_scale transition_animation_scale window_animation_scale; do $A settings put global $x 1; done

ready; run Device#sos; share; report "SOS on, sharing running" "service $(service)"
killit() { $A kill -9 $($A pidof $P | tr -d '\r'); }
killit; sleep 5; a=$(service); sleep 25; b=$(service); sleep 40; report "Killed during an SOS" "service after 5 s: $a, 30 s: $b, 70 s: $(service)"
run Device#state; report "SOS after being killed" "$(said)"
ready; share; $A input keyevent HOME; killit; sleep 5; a=$(service); sleep 25; b=$(service); sleep 40; report "Killed while sharing" "service after 5 s: $a, 30 s: $b, 70 s: $(service)"
ready; $A am force-stop $P; openapp; sleep 15; report "Homing opened but not unlocked" "service $(service)"
ready; share; $A date -s @$(($($A date +%s | tr -d '\r') + 86400)) >/dev/null 2>&1; sleep 15; report "Clock jumps a day forward while sharing" "service $(service) | crash: $(crashes)"; $A date -s @$(date +%s) >/dev/null 2>&1

ready; run Device#silentWhilePaused; report "Silent SOS while paused" "$(said 2 | tr '\n' ' ') $(why)"

if [ "$SDK" -ge 30 ]; then
  C=$($A pm list packages | grep -o "[a-z.]*permissioncontroller" | head -1); echo "$C"; $A cmd jobscheduler list-jobs 2>/dev/null | head -2; $A dumpsys jobscheduler | grep -oE "JOB #[^ ]* [^ ]* $C[^ ]*" | sort -u | head
  months() { $A device_config put permissions auto_revoke_unused_threshold_millis2 1000; $A device_config put permissions auto_revoke_check_frequency_millis 1000; $A device_config put app_hibernation app_hibernation_enabled true
    for j in 1 2 3 5; do $A cmd jobscheduler run -u 0 -f $C $j 2>&1 | tr -d '\r' | cut -c1-90; sleep 15; done; }
  ready; share; $A input keyevent HOME; sleep 5; before="$(service), $(granted)"; months; report "A3 not opened for months, sharing running" "before: $before; after: service $(service), $(granted)"
  ready; share; $A input keyevent HOME; sleep 3; $A am stopservice $P/.location.LocationService >/dev/null; $A kill -9 $($A pidof $P | tr -d '\r'); sleep 2; $A am stopservice $P/.location.LocationService >/dev/null; before="$(service), $(granted)"; months; report "A3 not opened for months, sharing stopped by Android" "before: $before; after: service $(service), $(granted)"
fi

ready; share; $A pm revoke $P android.permission.ACCESS_FINE_LOCATION; $A pm revoke $P android.permission.ACCESS_COARSE_LOCATION; sleep 25
report "Location permission taken away while sharing" "service $(service), told: $($A dumpsys notification --noredact | grep -A25 "pkg=$P" | grep -oE 'android.title=String \([^)]*\)' | sort -u | tr '\n' ' ') | crash: $(crashes)"
openapp; sleep 8; report "Homing opened after that" "alive: $($A pidof $P >/dev/null && echo yes || echo no) | crash: $(crashes)"
