# Weather Voice

An Android app that watches the weather in the places you choose and reads alerts aloud in your
language, even when the app is closed.

- **Places:** several saved places, plus the phone's current location.
- **Alerts, set per place:** daily forecast at any times, rain and storms, heat, cold, strong wind, UV, air quality.
- **Rain as you like it:** shown from any chance on, even 1 percent, and read aloud only from a higher one, for example 70.
  Likely rain then has a sound of its own. Rain and storms can also be told in a few words.
- **My alerts:** alerts the user makes from any mix of conditions (type of weather, temperature, humidity, chance and
  amount of rain, wind, UV, air quality), all at the same time or any one of them. Each can speak before the weather
  starts, when it starts, when it will end and the evening before, with the user's own message.
- **High risk:** a list of dangers (thunderstorm, very heavy rain, extreme heat, very strong wind and others, plus the
  user's own) with trigger values to set. From a chosen number of hours before, the app reminds every 30 or 60 minutes
  until the danger is over, or says once that it is no longer expected. A button stops the reminders.
- **Listen:** says at what times today or in the next 7 days the weather that is switched on is expected, and which of it
  is not.
- **Read aloud:** every notification is read aloud by itself. That can be switched off for each alert or for all.
- **Languages:** English, Hindi, Telugu, Tamil, Kannada, Malayalam, Marathi, Bengali, for both text and voice.
- **Quiet rules:** quiet hours (10 pm to 6 am unless changed), silent and Do Not Disturb, and never during a call.
  Severe alerts can override the first two.
- **On time:** every alert wakes the closed app exactly as long before as set, and each place shows when its next
  notification comes. If a phone stops the closed app, the setup card says so and leads to the right page.
- **At a glance:** each place shows its weather on a picture of the sky, with the next hours and the next 7 days. Light and
  dark, with room for text at double size.
- **Private:** no account and no server. Settings stay on the phone.

Alerts come from forecasts. They are not official warnings.

## Install

1. On GitHub, open **Actions**, pick the newest green **Android** run, and download **WeatherVoice-apk** at the bottom.
2. Unzip it, copy `app-debug.apk` to the phone and open it. Android asks you to allow installing from that app.
3. Open Weather Voice, choose a language, add a place, and tap **Fix** on each item in the yellow setup card.
   The card disappears when nothing is missing.
4. In **Settings**, tap **Test the voice**, then **Test with the app closed**: close the app, and it speaks after a minute.
   If it stays silent, the phone stops closed apps and needs "auto-start" allowed in the app's settings.

Android 8.0 or newer.

## How it works

| Part | What it does |
| --- | --- |
| `core/` | Plain Kotlin: built-in alert rules, the user's own alerts, dangers and their reminders, the 7-day outlook, repeat protection, daily times, quiet rules, reading the service's answers |
| `data/` | Settings, download, place search, location, languages |
| `alerts/` | `Planner` (when something is next due), `Scheduler` (alarm for that moment, check every 30 minutes), `Checker`, `Notifier`, `VoiceService`, `Speaker`, `Voices` |
| `ui/` | The screens and the setup steps. `Look` holds the parts that all screens are made of, `WeatherLook` the pictures, icons and skies |

- **Severe** means a thunderstorm, 20 mm of rain in an hour, gusts from 75 km/h, or 45 °C, for alerts that are
  switched on. Severe alerts use the alarm volume, so they are heard on silent. "Total silence" still mutes them.
- **Repeats:** weather that goes on is told again after 6 hours (rain, storm, wind) or 12 hours (others), or sooner if
  it becomes severe or if slight rain becomes likely. Another shower, after two dry hours or more, is told in any case.
- **Slight and likely rain:** if rain is read aloud from a higher chance than it is shown, the higher one makes it
  *likely*: a second alert, read aloud, in Android's channel "Likely rain", whose sound the button in the rain card
  leads to. It keeps to quiet hours and silent. Thunderstorms and very heavy rain are always read aloud and stay severe.
- **Time and chance fit together:** the time of an alert is that of the first hour with at least half of the highest
  chance ahead, so 5 percent in an hour and 75 in five hours is told as five hours. Limits from 50 percent on count as
  they are. The Listen page does the same for each day.
- **Short messages** leave out the time, and the place if there is only one, but never the danger.
- **Own alerts:** the forecast is hourly, so they start and end on the hour. A pause of one hour does not end an event,
  and an event that shifts by an hour is not announced again. "When it will end" speaks in the last hour. One marked
  important speaks in quiet hours and on silent, whatever the setting for severe weather.
- **High risk:** reminders count from the start of the danger, so one comes right when it starts. The first warning
  speaks at any time, at alarm volume; the ones after it keep to quiet hours and silent. A shift of up to an hour is
  the same danger. Stopped reminders stay stopped until the danger is over. If the same danger is to come back within
  the hours ahead, that is announced as soon as the first one is over.
- **One notification:** while a danger is going on, or when an own alert speaks, the built-in alert for the same
  weather is left out. Reminders replace each other instead of piling up.
- **Exact moments:** daily forecasts, alerts of a place, own alerts and reminders each set an alarm for the moment they
  are due if the forecast stays as it is; the regular checks only serve to notice that it has changed. What is due
  already when a limit is set or a new forecast comes is told within a minute. Only on Android 12 can the user forbid
  exact alarms; alerts may then be up to an hour late.
- **Next notification:** `Lookout` decides what is told about a place and when. The check, the alarm and the line "Next
  notification" on the screen all ask it, so the screen promises nothing that the check would leave out.
- **Regular check:** every half hour, but phones hold it back while they lie unused. If there was none for an hour, an
  alarm takes its place. The home screen tells when the last check was.
- **Phones that stop closed apps:** Xiaomi, Oppo, Realme, OnePlus, Vivo, Huawei, Tecno and others need "auto-start". No app
  can see whether it is allowed, so the setup card asks for it once on these phones, and on any phone without battery
  limits that let no check through for three hours although it was on.
- **On time:** daily forecasts are read from the last check if it is under 45 minutes old, so they do not wait for the
  network. Downloads are given 30 seconds.
- **No connection:** forecasts and warnings then come from the last forecast if it is under 12 hours old, and a new one
  is fetched once there is a connection. Without one, a daily forecast waits up to 3 hours.
- **Deep sleep:** the alarms wake the phone. Without battery limits, which the setup card asks for, the regular check runs
  as well, so a change in the forecast is noticed after half an hour instead of an hour.
- **No voice for the language:** alerts are read in English until the voice is on the phone.
- **What leaves the phone:** coordinates rounded to about 1 km and searched place names go to Open-Meteo. Names it
  does not know are looked up with the phone's own place finder, which is Google's on most phones.

## Build and test

The app uses no third-party libraries. `./gradlew testDebugUnitTest lintDebug assembleDebug` checks and builds it.
`tools/emulator-test.sh` tests it on an emulator: every screen, the setup steps, and alerts being spoken with the app
closed, in deep sleep, around a phone call and after a restart. `open` or `closed` as its argument runs one half, `only`
followed by names just those tests of `PhoneTest`.

GitHub does all of this on every push: on Android 9 and 17 for other branches, and on Android 14 and 16 for `main`,
so a merged pull request has been through all four. Two emulators share the work for each version, so a run takes
about 20 minutes. Started by hand, it runs on all versions or on those you name. Changes to Markdown files alone do not
start it. A push takes about 70 of the account's GitHub Actions minutes.

## Credits

Weather data by [Open-Meteo.com](https://open-meteo.com/) (CC BY 4.0). Icons by [Lucide](https://lucide.dev/) (ISC licence, in
`app/src/main/assets/licenses/lucide.txt`); the coloured weather pictures are the app's own.

## Before publishing on the Play Store

- Create a private signing key. `app/debug.keystore` is a public test key.
- Open-Meteo's free service is only for apps without ads or subscriptions, up to 10,000 requests a day;
  otherwise it needs a paid plan. Its data licence (CC BY 4.0) requires the credit on the home screen.
- Write a privacy policy, and declare background location and the media playback service.
- Google Play accepts `USE_EXACT_ALARM` only from alarm and calendar apps. For any other app, remove it and let
  `SCHEDULE_EXACT_ALARM` count for all versions: the setup card then asks for it from Android 14 on.
- Google restricts the "ignore battery optimisation" request; justify it or link to the settings list instead.
- Have a native speaker check each translation.
- Stay on target API 36 for now. Apps that target 37 may only play sound in the background if it is an alarm sound
  and exact alarms are allowed, so ordinary alerts would have to change.
