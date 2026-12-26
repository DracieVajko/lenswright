#!/usr/bin/env bash
# emulator_smoke.sh <apk folder> <screenshot folder>
# Installs the app in the running emulator, opens every screen in both themes,
# starts the server and fails on any crash.
set -euo pipefail
APKS="$1"; OUT="$2"; PKG=eu.odysseus.diffusion; MAIN=eu.dracievajko.lenswright.MainActivity
mkdir -p "$OUT"
adb install -r "$(find "$APKS" -name app-debug.apk)"
adb install -r "$(find "$APKS" -name app-debug-androidTest.apk)"
# Otherwise the permission question covers the app and the test cannot reach it.
adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS
adb logcat -c

adb shell am instrument -w "$PKG.test/androidx.test.runner.AndroidJUnitRunner" | tee "$OUT/instrument.txt"
grep -q "^OK (" "$OUT/instrument.txt"

for theme in no yes; do
  adb shell cmd uimode night "$theme"
  for screen in 0 1 2 3 4 5 6 7 8 9 10 11 12; do
    adb shell am start -W -n "$PKG/$MAIN" --ei screen "$screen" > /dev/null
    sleep 1
    adb exec-out screencap -p > "$OUT/night-$theme-$screen.png"
  done
  # Every screen must really open: 13 different pictures.
  test "$(md5sum "$OUT"/night-"$theme"-*.png | cut -d' ' -f1 | sort -u | wc -l)" -eq 13
done

# start_server is accepted by debug builds only.
adb shell am start -W -n "$PKG/$MAIN" --ei screen 0 --ez start_server true > /dev/null
adb forward tcp:18101 tcp:8101
for _ in $(seq 30); do
  if curl -fsS http://127.0.0.1:18101/health -o "$OUT/health.json"; then break; fi
  sleep 1
done
cat "$OUT/health.json"
# A web page that points its own name at the phone must be refused.
test "$(curl -s -o /dev/null -w '%{http_code}' -H 'Host: evil.example' http://127.0.0.1:18101/v1/models)" = 403
sleep 1
adb exec-out screencap -p > "$OUT/server-running.png"

adb logcat -d -b crash > "$OUT/crash.txt"
if grep -q "$PKG\|lenswright" "$OUT/crash.txt"; then cat "$OUT/crash.txt"; exit 1; fi
