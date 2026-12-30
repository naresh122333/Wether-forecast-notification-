#!/usr/bin/env bash
# Tests the app on a running emulator: first inside the app (PhoneTest), then the part that
# matters most and can only be seen from outside: alerts being spoken while the app is closed.
# Every scenario runs even if an earlier one failed; the summary at the end lists the failures.
# With "open" or "closed" it runs only that half, so that two emulators can share the work, and with
# "only" just the tests of PhoneTest that are named after it.
set -euo pipefail

PART=${1:-all}

PKG=org.weathervoice.app.debug
RUN="$PKG.test/androidx.test.runner.AndroidJUnitRunner"
OUT=build/phone; mkdir -p "$OUT"
API=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
FAILED=()

has() { grep "$@" > /dev/null; } # grep -q would stop reading early, which counts as a failure of the pipe

# Only what was logged after the last mark counts. Clearing the log is not enough: Android 9 keeps its last
# line, which could be an older "Spoke 1 of 1".
mark() {
  local id="mark-$RANDOM$RANDOM"
  echo "$id" > "$OUT/mark"
  adb logcat -c || true
  adb shell log -t PhoneTest "$id"
}
log_since_mark() { adb logcat -d "$@" | sed "0,/$(cat "$OUT/mark")/d"; } # filters must let PhoneTest through

app_log() { log_since_mark -s PhoneTest Speaker Voices VoiceService CheckJob Checker Scheduler Weather AudioHardening AndroidRuntime:E; }

scenario() { # description, function and its arguments
  local code title="$1"; shift
  echo; echo "=== $title"
  mark
  set +e; (set -e; "$@"); code=$?; set -e
  app_log | grep -vE "^\S+ \S+ +[0-9]+ +[0-9]+ [A-Z] \S+ *: \s+at " | tail -700 || true
  if [ $code -eq 0 ]; then echo "PASS: $title"; else echo "FAIL: $title"; FAILED+=("$title"); fi
}

in_app() { # test names
  local list; list=$(printf ",org.weathervoice.app.PhoneTest#%s" "$@")
  adb shell am instrument -w -e class "${list:1}" "$RUN" > "$OUT/last.txt"
  grep -vE "^\s+at (androidx|android|java|org\.junit|com\.android)|s_gl" "$OUT/last.txt"
  grep -q '^OK (' "$OUT/last.txt"
}

# --- the state of the phone

# Only on Android 12 can the user forbid them: earlier they need no permission, and later the app has one for good.
can_forbid_alarms() { [ "$API" -eq 31 ] || [ "$API" -eq 32 ]; }
exact_alarms() { ! can_forbid_alarms || adb shell appops set $PKG SCHEDULE_EXACT_ALARM "$1"; }
notifications() { [ "$API" -lt 33 ] || adb shell pm "$1" $PKG android.permission.POST_NOTIFICATIONS; }
battery_limits() { # on | off
  if [ "$1" = off ]; then adb shell dumpsys deviceidle whitelist +$PKG; else adb shell dumpsys deviceidle whitelist -$PKG; fi > /dev/null
}
deep_sleep() {
  adb shell dumpsys battery unplug
  adb shell dumpsys deviceidle enable > /dev/null
  adb shell dumpsys deviceidle force-idle
  sleep 10 # or a check could slip in before the whole system is asleep, and prove nothing
  [ "$(adb shell dumpsys deviceidle get deep | tr -d '\r')" = IDLE ] || { echo "The phone is not in deep sleep"; return 1; }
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
  if [ "$API" -lt 28 ]; then # its emulator ignores the key
    adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.HOME > /dev/null
  else
    adb shell input keyevent KEYCODE_HOME
  fi
  for _ in $(seq 1 60); do
    if [ "$API" -lt 28 ]; then # am kill has no effect there; this is what the phone does when it needs the memory
      adb shell "kill -9 \$(pidof $PKG)" || true
    else
      adb shell am kill $PKG
    fi
    sleep 1
    if ! adb shell pidof $PKG > /dev/null; then
      adb shell input keyevent KEYCODE_SLEEP
      return 0
    fi
  done
  echo "The app would not close"
  adb shell dumpsys activity activities | grep -E "ResumedActivity|FocusedActivity" | head -3 || true
  adb shell dumpsys activity processes $PKG | grep -E "ProcessRecord|adj|State|Services" | head -12 || true
  return 1
}

# A place whose alert is always due, and nothing announced yet, with the app closed.
closed_with_warning_due() { # network: enable | disable, test that prepares it
  network "$1"
  in_app "${2:-seedWarning}"
  start_app
  # Android runs the first check by itself soon after the app opens, or else the app's alarm does after a minute. Let it
  # finish, so that the only check from here on is the one that the test starts.
  for _ in $(seq 1 90); do if spoken; then break; fi; sleep 1; done
  close_app
  adb shell "run-as $PKG sed -i '/ledger:/d;/told:/d' shared_prefs/weather_voice.xml"
  mark
}

regular_check() { adb shell cmd jobscheduler run $PKG 3; }

# What the system did with the checks, for when nothing was spoken.
check_history() {
  adb shell dumpsys jobscheduler 2>/dev/null | sed -n '/Job history/,/^$/p' | grep -F "$PKG" | tail -6 || true
  log_since_mark | grep -E "JobScheduler|JobServiceContext|ActivityManager.*$PKG" | cut -c1-220 | tail -12 || true
}

spoken() { log_since_mark -s PhoneTest Speaker | has "Spoke 1 of 1"; }

expect_speech() { # seconds, kind of sound if it matters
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
        log_since_mark | grep "AudioHardening background playback" | grep -v "would be"; then
        echo "Android muted it"; return 1
      fi
      [[ $player == *"${2:-}"* ]] || { echo "It should have been played as $2"; return 1; }
      return 0
    fi
    sleep 0.5
  done
  echo "Nothing was spoken"; check_history; return 1
}

# --- what is tested

setup_steps() { notifications revoke; exact_alarms deny; battery_limits on; in_app setupButtonsLeadToTheRightPlace; }

inside() {
  in_app addingAPlaceByHand homeShowsWhatABackgroundCheckBrings myAlertByHand highRiskByHand listenToTheComingWeather \
    languageInSettings turningThePhoneChangesNoAlert newWeatherDoesNotDisturbTyping likelyRainIsReadAloud rainByHand \
    aNewLimitIsToldWithinAMinute testWithTheAppClosedByHand \
    dangerIsRepeatedUntilItIsCalledOff alertsOnceInTheChosenLanguage ownAlertSentences riskAndOutlookSentences screens \
    realServiceAnswers outlookOfRealWeather searchInEveryLanguage currentLocation quietRules
}

voices() { in_app everyLanguageIsSpoken; }
one_voice() { in_app voiceIsReady; }

location_steps() {
  adb shell pm revoke $PKG android.permission.ACCESS_BACKGROUND_LOCATION
  adb shell pm revoke $PKG android.permission.ACCESS_COARSE_LOCATION
  in_app currentLocationByHand
}

network() { adb shell svc wifi "$1"; adb shell svc data "$1"; }

spoken_on_time() { # test that plans it for a set minute, start of the notification's tag
  battery_limits on; exact_alarms allow
  in_app "$1"
  local due; due=$(log_since_mark -s PhoneTest | sed -nE 's/.*Due at ([0-9:]{5}).*/\1/p' | tail -1)
  start_app
  close_app
  network disable
  deep_sleep
  mark
  expect_speech 180
  network enable
  log_since_mark -s PhoneTest Speaker | has -E " $due:[0-3][0-9]\..*Spoke 1 of 1" || { echo "Not within 40 seconds of $due"; return 1; }
  adb shell dumpsys notification --noredact | has "$2"
  [ "$API" -lt 34 ] || log_since_mark -s PhoneTest Speaker | has "Spoke 1 of 1 in te"
}

warning_asleep() {
  battery_limits off; exact_alarms deny
  closed_with_warning_due enable
  deep_sleep
  regular_check
  expect_speech 60
}

warning_offline() {
  battery_limits off; exact_alarms allow
  closed_with_warning_due disable
  deep_sleep
  regular_check
  expect_speech 60
}

important_on_silent() {
  battery_limits off; exact_alarms allow
  closed_with_warning_due enable seedMyImportant
  deep_sleep
  regular_check
  expect_speech 60 USAGE_ALARM
}

warning_by_alarm() {
  battery_limits on; exact_alarms allow
  closed_with_warning_due enable
  regular_check
  expect_speech 60
}

warning_without_permissions() {
  battery_limits on; exact_alarms deny
  closed_with_warning_due enable
  regular_check
  expect_speech 60
}

incoming_call() {
  battery_limits off; exact_alarms allow
  closed_with_warning_due enable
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

echo "Android API $API, part: $PART"
if [ "$API" -lt 28 ]; then # there only root may switch the network
  adb root; sleep 3; adb wait-for-device
fi
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
adb install -r -g app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -G 8M; adb logcat -c || true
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

closed_part() { # what the app does while it is closed
  scenario "the voice is ready" one_voice
  scenario "daily forecast is spoken on time with the app closed, in deep sleep, without a connection" spoken_on_time seedDaily daily:daily
  scenario "rain is announced three hours before, with the app closed, in deep sleep, without a connection" spoken_on_time seedRain RAIN:place
  scenario "own alert is spoken when its weather starts, with the app closed, in deep sleep, without a connection" spoken_on_time seedMyStart mine:mine
  scenario "reminder of a danger is spoken when it starts, with the app closed, in deep sleep, without a connection" spoken_on_time seedRisk risk:danger-heat
  # Android 8 has no command that lets a test silence the phone.
  [ "$API" -lt 28 ] || scenario "own important alert is spoken in quiet hours on a silent phone, with the app closed" important_on_silent
  scenario "warning is spoken with the app closed, in deep sleep, without battery limits" warning_asleep
  scenario "warning is spoken with the app closed, in deep sleep, without a connection" warning_offline
  scenario "warning is spoken with the app closed, with battery limits but exact alarms allowed" warning_by_alarm
  ! can_forbid_alarms || scenario "warning is spoken with the app closed and neither permission" warning_without_permissions
}

open_part() { # the screens, and what needs a call or a restart
  scenario "every language is spoken" voices
  scenario "everything inside the app" inside
  scenario "the setup buttons work" setup_steps
  notifications grant
  [ "$API" -lt 31 ] || scenario "current location can be switched on by hand" location_steps
  scenario "quiet while the phone rings, spoken after the call" incoming_call
  save_results
  scenario "alarm and regular check are back after a restart, without opening the app" restart
}

case "$PART" in
  open) open_part ;;
  closed) closed_part ;;
  only) scenario "only ${*:2}" in_app "${@:2}" ;;
  *) closed_part; open_part ;;
esac

echo
if [ ${#FAILED[@]} -gt 0 ]; then printf 'FAILED: %s\n' "${FAILED[@]}"; exit 1; fi
echo "ALL PASSED on API $API, part: $PART"
