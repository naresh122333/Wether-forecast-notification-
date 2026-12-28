# Weather Voice

An Android app that watches the weather in the places you choose and reads alerts aloud in your
language, even when the app is closed.

- **Places:** several saved places, plus the phone's current location.
- **Alerts, set per place:** daily forecast at any times, rain and storms, heat, cold, wind, UV, air quality.
- **Languages:** English, Hindi, Telugu, Tamil, Kannada, Malayalam, Marathi, Bengali.
- **Quiet rules:** quiet hours, silent and Do Not Disturb, never during calls. Severe alerts can override the first two.
- **Private:** no account and no server. Settings stay on the phone; only approximate coordinates and
  searched place names go to the weather service.

Alerts come from forecasts. They are not official warnings.

## Install

1. On GitHub, open **Actions**, pick the newest green **Android** run, and download **WeatherVoice-apk**.
2. Unzip it, copy `app-debug.apk` to the phone and open it. Android asks you to allow installing from that app.
3. Open Weather Voice, choose a language, add a place, and tap **Fix** on each item in the yellow setup card.
   It disappears when nothing is missing.
4. In **Settings**, tap **Test the voice**.

Android 8.0 or newer. Xiaomi, Oppo, Vivo and some others also need "auto-start" allowed in the app's settings.

## How it works

| Part | What it does |
| --- | --- |
| `core/` | Plain Kotlin: alert rules, repeat protection, daily times, quiet rules, reading the service's answers |
| `data/` | Settings, download, location, languages |
| `alerts/` | `Scheduler` (alarm for daily forecasts, half-hourly check), `Checker`, `Notifier`, `VoiceService`, `Speaker` |
| `ui/` | The four screens |

Severe means a thunderstorm, 20 mm of rain in an hour, gusts from 75 km/h, or 45 °C, for alerts that are switched on.
Severe alerts use the alarm volume, so they are heard on silent. "Total silence" still mutes them.
The same alert is repeated after 6 hours (rain, storm, wind) or 12 hours (others), or sooner if it becomes severe.

The app uses no third-party libraries. `./gradlew testDebugUnitTest lintDebug assembleDebug` checks and builds it;
`tools/emulator-test.sh` tests it on an emulator.

## Before publishing on the Play Store

- Create a private signing key. `app/debug.keystore` is a public test key.
- Open-Meteo's free service is only for apps without ads or subscriptions, up to 10,000 requests a day;
  otherwise it needs a paid plan. Its data licence (CC BY 4.0) requires the credit on the home screen.
- Write a privacy policy, and declare background location, the media playback service and exact alarms.
- Google restricts the "ignore battery optimisation" request; justify it or link to the settings list instead.
- Have a native speaker check each translation.
