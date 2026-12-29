# Weather Voice

An Android app that watches the weather in the places you choose and reads alerts aloud in your
language, even when the app is closed.

- **Places:** several saved places, plus the phone's current location.
- **Alerts, set per place:** daily forecast at any times, rain and storms, heat, cold, strong wind, UV, air quality.
- **My alerts:** alerts the user makes from any mix of conditions (type of weather, temperature, humidity, chance and
  amount of rain, wind, UV, air quality), all at the same time or any one of them. Each can speak before the weather
  starts, when it starts, when it will end and the evening before, with the user's own message.
- **Languages:** English, Hindi, Telugu, Tamil, Kannada, Malayalam, Marathi, Bengali, for both text and voice.
- **Quiet rules:** quiet hours (10 pm to 6 am unless changed), silent and Do Not Disturb, and never during a call.
  Severe alerts can override the first two.
- **Private:** no account and no server. Settings stay on the phone.

Alerts come from forecasts. They are not official warnings.

## Install

1. On GitHub, open **Actions**, pick the newest green **Android** run, and download **WeatherVoice-apk** at the bottom.
2. Unzip it, copy `app-debug.apk` to the phone and open it. Android asks you to allow installing from that app.
3. Open Weather Voice, choose a language, add a place, and tap **Fix** on each item in the yellow setup card.
   The card disappears when nothing is missing.
4. In **Settings**, tap **Test the voice**.

Android 8.0 or newer. Xiaomi, Oppo, Vivo and some others also need "auto-start" allowed in the app's settings.

## How it works

| Part | What it does |
| --- | --- |
| `core/` | Plain Kotlin: built-in alert rules, the user's own alerts, repeat protection, daily times, quiet rules, reading the service's answers |
| `data/` | Settings, download, place search, location, languages |
| `alerts/` | `Scheduler` (alarm for daily forecasts and own alerts, check every 30 minutes), `Checker`, `Notifier`, `VoiceService`, `Speaker`, `Voices` |
| `ui/` | The six screens and the setup steps |

- **Severe** means a thunderstorm, 20 mm of rain in an hour, gusts from 75 km/h, or 45 °C, for alerts that are
  switched on. Severe alerts use the alarm volume, so they are heard on silent. "Total silence" still mutes them.
- **Repeats:** the same alert comes again after 6 hours (rain, storm, wind) or 12 hours (others), or sooner if it
  becomes severe.
- **Own alerts:** the forecast is hourly, so they start and end on the hour. A pause of one hour does not end an event,
  and an event that shifts by an hour is not announced again. "When it will end" speaks in the last hour. One marked
  important speaks in quiet hours and on silent, whatever the setting for severe weather.
- **On time:** daily forecasts are read from the last check if it is under 45 minutes old, so they do not wait for the
  network. Downloads are given 30 seconds.
- **No connection:** forecasts and warnings then come from the last forecast if it is under 12 hours old, and a new one
  is fetched once there is a connection. Without one, a daily forecast waits up to 3 hours.
- **Deep sleep:** warnings need the app to run without battery limits, which the setup card asks for. With limits,
  Android lets it check only now and then while the phone lies unused, so a warning at night can come late.
- **No voice for the language:** alerts are read in English until the voice is on the phone.
- **What leaves the phone:** coordinates rounded to about 1 km and searched place names go to Open-Meteo. Names it
  does not know are looked up with the phone's own place finder, which is Google's on most phones.

## Build and test

The app uses no third-party libraries. `./gradlew testDebugUnitTest lintDebug assembleDebug` checks and builds it.
`tools/emulator-test.sh` tests it on an emulator: every screen, the setup steps, and alerts being spoken with the app
closed, in deep sleep, around a phone call and after a restart.

GitHub does all of this on every push: on Android 9 and 17 for other branches, and on Android 14 and 16 for `main`,
so a merged pull request has been through all four. Started by hand, it runs on all of them or on those you name.
Changes to Markdown files alone do not start it. A push takes about 45 of the account's GitHub Actions minutes.

## Before publishing on the Play Store

- Create a private signing key. `app/debug.keystore` is a public test key.
- Open-Meteo's free service is only for apps without ads or subscriptions, up to 10,000 requests a day;
  otherwise it needs a paid plan. Its data licence (CC BY 4.0) requires the credit on the home screen.
- Write a privacy policy, and declare background location, the media playback service and exact alarms.
- Google restricts the "ignore battery optimisation" request; justify it or link to the settings list instead.
- Have a native speaker check each translation.
- Stay on target API 36 for now. Apps that target 37 may only play sound in the background if it is an alarm sound
  and exact alarms are allowed, so ordinary alerts would have to change.
