#!/usr/bin/env bash
# Tests the app on a running emulator: first inside the app (PhoneTest), then the part that
# matters most and can only be seen from outside: alerts being spoken while the app is closed.
set -euo pipefail

PKG=org.weathervoice.app.debug
RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
OUT=build/phone; mkdir -p "$OUT"
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
CHECK_JOB=1

finish() {
  local code=$?
  set +e
  [ $code -eq 0 ] || { echo "--- last log lines"; adb logcat -d | grep -E "PhoneTest|Speaker|Voices|VoiceService|CheckJob|Scheduler|Weather |weathervoice|AudioHardening|AndroidRuntime" | tail -80; }
  adb logcat -d > "$OUT/logcat.txt"
  adb pull "/sdcard/Android/data/$PKG/files" "$OUT/screens"
}
trap finish EXIT

in_app() { # test names
  local list; list=$(printf ",org.weathervoice.app.PhoneTest#%s" "$@")
  adb shell am instrument -w -e class "${list:1}" "$RUN" | tee "$OUT/last.txt"
  grep -q '^OK (' "$OUT/last.txt"
}

exact_alarms() { [ "$API" -lt 31 ] || adb shell appops set $PKG SCHEDULE_EXACT_ALARM "$1"; }
battery_limits() { # on | off
  if [ "$1" = off ]; then adb shell dumpsys deviceidle whitelist +$PKG; else adb shell dumpsys deviceidle whitelist -$PKG; fi > /dev/null
}

start_app() { # with the screen on, or Android would not really open it
  adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard
  adb shell am start -W -n $PKG/org.weathervoice.app.ui.MainActivity > /dev/null
}

close_app() { # Home, then the process is gone, then the screen is off
  adb shell input keyevent KEYCODE_HOME
  for _ in $(seq 1 60); do
    adb shell am kill $PKG
    sleep 1
    if ! adb shell pidof $PKG > /dev/null; then
      adb shell input keyevent KEYCODE_SLEEP
      return
    fi
  done
  echo "FAIL: the app would not close"; exit 1
}

forget_alerts() { adb shell "run-as $PKG sed -i '/ledger:/d' shared_prefs/weather_voice.xml"; } # only while closed

spoken() { adb logcat -d -s Speaker:I | grep -q "Spoke 1 of 1"; }

expect_speech() { # seconds, description
  local player="" end=$((SECONDS + $1))
  while [ $SECONDS -lt $end ]; do
    [ -n "$player" ] || player=$(adb shell dumpsys audio | grep "state:started" | grep -m1 -E "CONTENT_TYPE_SPEECH|content=1 " || true)
    if spoken; then
      adb logcat -d -s Speaker:I VoiceService:I | grep -v "beginning of"
      [ -n "$player" ] || { echo "FAIL: $2: no sound was playing"; exit 1; }
      echo "    sound: $(echo "$player" | xargs)"
      if adb logcat -d | grep "AudioHardening" | grep "$PKG\|tts"; then echo "FAIL: $2: Android muted it"; exit 1; fi
      echo "PASS: $2"
      return
    fi
    sleep 0.5
  done
  echo "FAIL: $2"; exit 1
}

check_now() { adb logcat -c; adb shell cmd jobscheduler run $PKG $CHECK_JOB; }

echo "=== Android API $API"
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -G 8M; adb logcat -c
adb emu geo fix 78.46 17.38

echo "=== In the app"
[ "$API" -lt 33 ] || adb shell pm revoke $PKG android.permission.POST_NOTIFICATIONS
exact_alarms deny
in_app setupButtonsLeadToTheRightPlace
[ "$API" -lt 33 ] || adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS
in_app addingAPlaceByHand screens alertsOnceInTheChosenLanguage realServiceAnswers searchInEveryLanguage currentLocation quietRules everyLanguageSaysSomething
adb logcat -d -s PhoneTest:I Speaker:I | grep -v "beginning of" || true

echo "=== Daily forecast, app closed, phone in deep sleep"
battery_limits on
exact_alarms allow
in_app seedDaily
start_app; sleep 3 # the app plans its alarm when it opens; a finished test run cancels them
close_app
adb shell dumpsys battery unplug
adb shell dumpsys deviceidle force-idle
adb logcat -c
expect_speech 180 "daily forecast spoken while asleep"
adb shell dumpsys notification --noredact | grep -q "daily:daily" || { echo "FAIL: no notification"; exit 1; }

echo "=== Weather warning from the regular check, app closed"
in_app seedWarning
start_app; sleep 3
close_app; forget_alerts
adb shell dumpsys deviceidle force-idle
battery_limits off
check_now
expect_speech 60 "warning spoken while asleep, no battery limits"

adb shell dumpsys deviceidle unforce; adb shell dumpsys battery reset
battery_limits on
close_app; forget_alerts
check_now
expect_speech 60 "warning spoken with battery limits, exact alarms allowed"

if [ "$API" -ge 31 ] && [ "$API" -le 36 ]; then
  exact_alarms deny; sleep 1
  close_app; forget_alerts
  check_now
  expect_speech 60 "warning spoken with neither permission (up to Android 16)"
  exact_alarms allow; sleep 1
fi

echo "=== Incoming call"
battery_limits off
close_app; forget_alerts
adb emu gsm call 5551234; sleep 4
check_now; sleep 12
if spoken; then echo "FAIL: it spoke during the call"; exit 1; fi
echo "PASS: quiet while the phone rings"
adb emu gsm cancel 5551234
expect_speech 40 "spoken after the call"

echo "=== Restart"
close_app
boot_id() { adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r' || true; }
before=$(boot_id)
adb reboot
restarted=""
for _ in $(seq 1 180); do
  now=$(boot_id) # without this the old system, still shutting down, would pass for the new one
  if [ -n "$now" ] && [ "$now" != "$before" ] && [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then restarted=yes; break; fi
  sleep 1
done
[ -n "$restarted" ] || { echo "FAIL: the emulator did not come back"; exit 1; }
planned=""
for _ in $(seq 1 90); do
  if adb shell dumpsys alarm 2>/dev/null | grep -q "$PKG/org.weathervoice.app.alerts.AlarmReceiver"; then planned=yes; break; fi
  sleep 1
done
[ -n "$planned" ] || { echo "FAIL: no daily alarm after a restart"; exit 1; }
adb shell dumpsys jobscheduler | grep -q "$PKG/org.weathervoice.app.alerts.CheckJob" || { echo "FAIL: no regular check after a restart"; exit 1; }
echo "PASS: alarm and regular check are back after a restart, app not opened"
