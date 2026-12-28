#!/usr/bin/env bash
# Installs the app on a running emulator, runs the phone tests, then checks that a daily
# forecast still arrives and is spoken with the app closed, the screen off and the phone asleep.
set -euo pipefail
PKG=org.weathervoice.app.debug
RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
CLASS=org.weathervoice.app.PhoneTest
OUT=build/phone; mkdir -p "$OUT"

adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell appops set $PKG SCHEDULE_EXACT_ALARM allow
adb logcat -c

finish() {
  adb logcat -d > "$OUT/logcat.txt" || true
  adb pull "/sdcard/Android/data/$PKG/files" "$OUT/screens" || true
}
trap finish EXIT

test_run() {
  adb shell am instrument -w -e class "$1" "$RUN" | tee "$OUT/last.txt"
  grep -q '^OK (' "$OUT/last.txt"
}
test_run "$CLASS#screens,$CLASS#alertsOnceInTheChosenLanguage,$CLASS#realServiceAnswers"
test_run "$CLASS#seedForSleepTest"

# Setting the alarm again from an ordinary start, as instrumentation force-stops the app when it ends.
adb shell am start -n $PKG/org.weathervoice.app.ui.MainActivity
sleep 6
adb shell input keyevent KEYCODE_HOME
sleep 2
adb shell am kill $PKG
adb shell input keyevent KEYCODE_SLEEP
adb shell dumpsys battery unplug
adb shell dumpsys deviceidle force-idle
adb logcat -c
echo "Waiting for the forecast with the phone asleep"
for _ in $(seq 1 50); do
  if adb logcat -d -s Speaker:I | grep -q "Spoke 1 of 1"; then
    adb logcat -d -s Speaker:I VoiceService:I
    adb shell dumpsys notification --noredact | grep -q "daily:sleep"
    echo "PASS: notified and spoken while asleep"
    exit 0
  fi
  sleep 5
done
adb logcat -d | grep -E "Speaker|VoiceService|weathervoice|TextToSpeech" | tail -60
echo "FAIL: nothing was spoken"
exit 1
