#!/usr/bin/env bash
# Tests the app on a running emulator: first inside the app (PhoneTest), then the part that
# matters most and can only be seen from outside: alerts being spoken while the app is closed.
# Every scenario runs even if an earlier one failed; the summary at the end lists the failures.
set -euo pipefail

PKG=org.weathervoice.app.debug
RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
OUT=build/phone; mkdir -p "$OUT"
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
FAILED=()

has() { grep "$@" > /dev/null; } # grep -q would stop reading early, which counts as a failure of the pipe

app_log() { adb logcat -d -s PhoneTest Speaker Voices VoiceService CheckJob Checker Scheduler Weather AudioHardening AndroidRuntime:E | grep -v "beginning of" || true; }

scenario() { # description, function
  echo; echo "=== $1"
  local code
  set +e; (set -e; "$2"); code=$?; set -e
  app_log | grep -vE "^\S+ \S+ +[0-9]+ +[0-9]+ [A-Z] \S+ *: \s+at " | tail -70 || true
  if [ $code -eq 0 ]; then echo "PASS: $1"; else echo "FAIL: $1"; FAILED+=("$1"); fi
}

in_app() { # test names
  local list; list=$(printf ",org.weathervoice.app.PhoneTest#%s" "$@")
  adb shell am instrument -w -e class "${list:1}" "$RUN" > "$OUT/last.txt"
  grep -vE "^\s+at (androidx|android|java|org\.junit|com\.android)|s_gl" "$OUT/last.txt"
  grep -q '^OK (' "$OUT/last.txt"
}

# --- the state of the phone

exact_alarms() { [ "$API" -lt 31 ] || adb shell appops set $PKG SCHEDULE_EXACT_ALARM "$1"; }
notifications() { [ "$API" -lt 33 ] || adb shell pm "$1" $PKG android.permission.POST_NOTIFICATIONS; }
battery_limits() { # on | off
  if [ "$1" = off ]; then adb shell dumpsys deviceidle whitelist +$PKG; else adb shell dumpsys deviceidle whitelist -$PKG; fi > /dev/null
}
deep_sleep() {
  adb shell dumpsys battery unplug
  adb shell dumpsys deviceidle enable > /dev/null
  local answer; answer=$(adb shell dumpsys deviceidle force-idle)
  echo "$answer"
  [[ $answer == *"forced in to deep idle"* ]]
}
wake() { adb shell dumpsys deviceidle unforce > /dev/null; adb shell dumpsys battery reset; adb shell input keyevent KEYCODE_WAKEUP; adb shell wm dismiss-keyguard; }

alarm_planned() { adb shell dumpsys alarm 2>/dev/null | has -F "tag=*walarm*:$PKG/org.weathervoice.app.alerts.AlarmReceiver"; }

start_app() { # with the screen on, or Android would not really open it
  wake
  # Cleared, or Android may only bring back a settings page that an earlier test had opened from the app.
  adb shell am start -W --activity-clear-task -n $PKG/org.weathervoice.app.ui.MainActivity > /dev/null
  for _ in $(seq 1 20); do # it plans its alarm and regular check now; a finished test run had cancelled them
    if alarm_planned; then sleep 2; return 0; fi
    sleep 1
  done
  echo "The app opened, but planned no daily forecast"; return 1
}

close_app() { # home, then until the process is gone, then the screen off
  adb shell input keyevent KEYCODE_HOME
  for _ in $(seq 1 60); do
    adb shell am kill $PKG
    sleep 1
    if ! adb shell pidof $PKG > /dev/null; then
      adb shell input keyevent KEYCODE_SLEEP
      return 0
    fi
  done
  echo "The app would not close"; return 1
}

# A place whose alert is always due, and nothing announced yet, with the app closed.
closed_with_warning_due() {
  network enable # in case the test before this one failed half-way
  in_app seedWarning
  start_app
  close_app
  adb shell "run-as $PKG sed -i '/ledger:/d' shared_prefs/weather_voice.xml"
  adb logcat -c
}

regular_check() { adb shell cmd jobscheduler run $PKG 1; }

spoken() { adb logcat -d -s Speaker:I | has "Spoke 1 of 1"; }

expect_speech() { # seconds
  local now player="" end=$((SECONDS + $1))
  while [ $SECONDS -lt $end ]; do
    now=$(adb shell dumpsys audio | grep "state:started" | grep -E "CONTENT_TYPE_SPEECH|content=1 " | tail -1 || true)
    player=${now:-$player}
    if spoken; then
      [ -n "$player" ] || { echo "It says it spoke, but no sound was playing"; return 1; }
      echo "sound: $(echo "$player" | xargs)"
      # From Android 16 the system reports whether it muted the sound. "Would be muted" in the log
      # is only a preview of stricter rules for apps that target Android 17.
      if [[ $player == *mutedState:* && $player != *mutedState:none* ]] ||
        adb logcat -d | grep "AudioHardening background playback" | grep -v "would be"; then
        echo "Android muted it"; return 1
      fi
      return 0
    fi
    sleep 0.5
  done
  echo "Nothing was spoken"; return 1
}

# --- what is tested

setup_steps() { notifications revoke; exact_alarms deny; battery_limits on; in_app setupButtonsLeadToTheRightPlace; }

inside() {
  in_app addingAPlaceByHand screens alertsOnceInTheChosenLanguage realServiceAnswers searchInEveryLanguage \
    currentLocation quietRules
}

voices() { in_app everyLanguageIsSpoken; }

location_steps() {
  adb shell pm revoke $PKG android.permission.ACCESS_BACKGROUND_LOCATION
  adb shell pm revoke $PKG android.permission.ACCESS_COARSE_LOCATION
  in_app currentLocationByHand
}

network() { adb shell svc wifi "$1"; adb shell svc data "$1"; }

daily_asleep() {
  battery_limits on; exact_alarms allow
  in_app seedDaily
  local due; due=$(adb logcat -d -s PhoneTest:I | sed -nE 's/.*Due at ([0-9:]{5}).*/\1/p' | tail -1)
  start_app
  close_app
  network disable
  deep_sleep
  adb logcat -c
  expect_speech 180
  network enable
  adb logcat -d -s Speaker:I | has -E " $due:[0-3][0-9]\..*Spoke 1 of 1" || { echo "Not within 40 seconds of $due"; return 1; }
  adb shell dumpsys notification --noredact | has "daily:daily"
  [ "$API" -lt 34 ] || adb logcat -d -s Speaker:I | has "Spoke 1 of 1 in te"
}

warning_asleep() {
  battery_limits off; exact_alarms deny
  closed_with_warning_due
  deep_sleep
  regular_check
  expect_speech 60
}

warning_by_alarm() {
  battery_limits on; exact_alarms allow
  closed_with_warning_due
  regular_check
  expect_speech 60
}

warning_without_permissions() {
  battery_limits on; exact_alarms deny
  closed_with_warning_due
  regular_check
  expect_speech 60
}

incoming_call() {
  battery_limits off; exact_alarms allow
  closed_with_warning_due
  adb emu gsm call 5551234
  sleep 4
  regular_check
  sleep 12
  if spoken; then echo "It spoke while the phone was ringing"; return 1; fi
  adb emu gsm cancel 5551234
  expect_speech 40
}

boot_id() { adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r' || true; }

restart() {
  in_app seedWarning
  start_app
  close_app
  local before now; before=$(boot_id)
  adb reboot
  for _ in $(seq 1 240); do
    sleep 1
    now=$(boot_id) # without this the old system, still shutting down, would pass for the new one
    if [ -n "$now" ] && [ "$now" != "$before" ] && alarm_planned; then
      adb shell dumpsys jobscheduler | has "$PKG/org.weathervoice.app.alerts.CheckJob"
      return
    fi
  done
  echo "No daily alarm after the restart"; return 1
}

save_results() { # once, before the restart wipes the log
  [ ! -e "$OUT/logcat.txt" ] || return 0
  adb logcat -d > "$OUT/logcat.txt" || true
  adb pull "/sdcard/Android/data/$PKG/files" "$OUT/screens" > /dev/null || true
}
trap save_results EXIT

echo "Android API $API"
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -G 8M; adb logcat -c
adb emu geo fix 78.46 17.38
# A slow emulator's own launcher may stop responding and cover the app with a message about it.
adb shell settings put global hide_error_dialogs 1
[ "$API" -lt 29 ] || { adb shell cmd uimode night yes; adb shell cmd uimode night no; } > /dev/null # only then it is noticed
# It is far too busy right after starting, mostly with Google's own apps.
for app in googlequicksearchbox youtube apps.youtube.music gm apps.photos apps.maps apps.messaging apps.wellbeing calendar apps.docs; do
  adb shell pm disable-user --user 0 com.google.android.$app > /dev/null 2>&1 || true
done
for _ in $(seq 1 48); do
  load=$(adb shell uptime | sed -nE 's/.*load average: ([0-9]+).*/\1/p')
  [ "${load:-0}" -lt 6 ] && break
  sleep 5
done
echo "Load: $(adb shell uptime)"

# --- diagnosis (temporary): do regular checks really run in deep sleep?
net() { adb shell dumpsys connectivity 2>/dev/null | grep -E "Active default network|NetworkAgentInfo ?\{" | cut -c1-170 | head -4; }
try() { # name, battery limits, seconds awake with the network back, seconds asleep before the check
  echo; echo "=== TRY $1"
  battery_limits "$2"; exact_alarms deny
  network disable; sleep 5
  closed_with_warning_due > /dev/null
  sleep "$3"; echo "[awake]"; net
  deep_sleep; sleep "$4"; echo "[asleep $(adb shell dumpsys deviceidle get deep)]"; net
  adb logcat -c
  regular_check; echo "check: exit $?"
  if expect_speech 45; then echo "RESULT $1: spoken"; else echo "RESULT $1: silent"; fi
  app_log | cut -c1-200 | head -8
  echo "[job]"; adb shell dumpsys jobscheduler $PKG 2>/dev/null | grep -E "onstraints|Ready|ready|bucket|Doze|doze|Restricted|[Aa]ctive|[Pp]ending:" | sort | uniq -c | cut -c1-200 | head -24
  echo "[history]"; adb shell dumpsys jobscheduler 2>/dev/null | sed -n '/Job history/,/^$/p' | grep -F weathervoice | tail -8 | cut -c1-220
  echo "[system]"; adb logcat -d | grep -E "JobServiceContext|JobScheduler|JobConcurrency|ActivityManager.*weathervoice" | tail -10 | cut -c1-220
}
if [ -n "${DIAGNOSE:-}" ]; then
  set +e
  for n in 1 2 3; do try "falling asleep, network just back, no limits ($n)" off 0 0; done
  for n in 1 2 3; do try "asleep for 15 s, network settled, no limits ($n)" off 20 15; done
  try "asleep for 15 s, network settled, WITH limits (must be silent)" on 20 15
  exit 0
fi

scenario "every language is spoken" voices
scenario "everything inside the app" inside
scenario "the setup buttons work" setup_steps
notifications grant
[ "$API" -lt 31 ] || scenario "current location can be switched on by hand" location_steps
scenario "daily forecast is spoken on time with the app closed, in deep sleep, without a connection" daily_asleep
scenario "warning is spoken with the app closed, in deep sleep, without battery limits" warning_asleep
scenario "warning is spoken with the app closed, with battery limits but exact alarms allowed" warning_by_alarm
scenario "warning is spoken with the app closed and neither permission" warning_without_permissions
scenario "quiet while the phone rings, spoken after the call" incoming_call
save_results
scenario "alarm and regular check are back after a restart, without opening the app" restart

echo
if [ ${#FAILED[@]} -gt 0 ]; then printf 'FAILED: %s\n' "${FAILED[@]}"; exit 1; fi
echo "ALL PASSED on API $API"
