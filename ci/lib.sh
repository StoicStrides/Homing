# Shared by the stress scripts: APP, TEST, APKS, MAP and P are set by them.
A="adb shell"; adb root >/dev/null 2>&1; sleep 3; adb wait-for-device
run() { timeout ${LIMIT:-150} $A am instrument -w -e class "app.homing.stress.$1" $P.test/androidx.test.runner.AndroidJUnitRunner 2>&1 | tr -d '\r' > $OUT/full.txt; grep -vE "^$|Time:" $OUT/full.txt | tail -8 > $OUT/last.txt; }
why() { grep -m2 -E "Exception|Error|Process crashed" $OUT/full.txt | cut -c1-260 | tr '\n' ' '; }
fatals() { adb logcat -b crash -d | grep -c "FATAL EXCEPTION"; }
said() { adb logcat -d -s STRESS:I | grep -o "STRESS *: .*" | sed 's/STRESS *: //' | tail -${1:-1}; }
crashes() { adb logcat -b crash -d | grep -E "FATAL EXCEPTION|Process: $P|^.*E AndroidRuntime: (java|android|kotlin|net|org)[^ ]*(Exception|Error)" | grep -v "at " | sed 's/.*AndroidRuntime: //' | tail -4 | tr '\n' ' '; }
frozen() { adb logcat -d -b all 2>/dev/null | grep -A4 "ANR in $P" | grep -oE "ANR in .*|Reason: .*|Load: .*" | cut -c1-200 | tr '\r\n' '  '; }
clearlog() { frozen >> $OUT/frozen.txt; adb logcat -c; adb logcat -b crash -c; }
report() { echo "## $1 => $2"; echo "$1 => $2" >> $OUT/results.txt; }
fresh() { $A pm clear $P >/dev/null; clearlog; }
loc() { for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do $A pm $1 $P android.permission.$p; done 2>/dev/null; }
bg() { $A pm $1 $P android.permission.ACCESS_BACKGROUND_LOCATION 2>/dev/null; }
service() { $A dumpsys activity services $P | grep -q "LocationService" && echo running || echo "NOT running"; }
map() { $A mkdir -p /data/data/$P/files/maps; adb push -q "$MAP" /data/local/tmp/m >/dev/null; $A "cp /data/local/tmp/m /data/data/$P/files/maps/map.pmtiles; chown -R \$(stat -c %u:%g /data/data/$P) /data/data/$P/files; restorecon -R /data/data/$P/files"; }
booted() { adb wait-for-device; for i in $(seq 1 90); do [ "$($A getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done; adb root >/dev/null 2>&1; sleep 3; adb wait-for-device; }
SDK=$($A getprop ro.build.version.sdk | tr -d '\r'); echo "Android API $SDK"
adb install -r "$APP" >/dev/null && adb install -r "$TEST" >/dev/null || { echo "install failed"; exit 1; }
