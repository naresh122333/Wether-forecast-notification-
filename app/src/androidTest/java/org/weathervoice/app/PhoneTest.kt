package org.weathervoice.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.widget.Button
import android.widget.EditText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.Speaker
import org.weathervoice.app.alerts.Utterance
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Condition
import org.weathervoice.app.core.Dangers
import org.weathervoice.app.core.Due
import org.weathervoice.app.core.Event
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.Hour
import org.weathervoice.app.core.Limit
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.Moment
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.RiskState
import org.weathervoice.app.core.RiskStep
import org.weathervoice.app.core.RiskWord
import org.weathervoice.app.core.Rules
import org.weathervoice.app.core.Sky
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Locator
import org.weathervoice.app.data.RawWeather
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import org.weathervoice.app.ui.AlertActivity
import org.weathervoice.app.ui.ListenActivity
import org.weathervoice.app.ui.MainActivity
import org.weathervoice.app.ui.MyAlertsActivity
import org.weathervoice.app.ui.PlaceActivity
import org.weathervoice.app.ui.SettingsActivity
import org.weathervoice.app.ui.Setup
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.util.regex.Pattern

/** Runs on a phone or emulator. tools/emulator-test.sh calls these and adds what needs the app closed. */
@RunWith(AndroidJUnit4::class)
class PhoneTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val realGet = Weather.get
    private val off = Limit(false, 50)
    private val audio = app.getSystemService(AudioManager::class.java)
    /** What a new place has, but with the daily forecast twelve hours away, so that it does not speak in the middle of a test. */
    private val usualRules = Rules(dailyTimes = listOf((LocalTime.now().hour + 12) % 24 * 60))
    /** None of the built-in alerts. */
    private val silentRules = usualRules.copy(rain = off, hot = off, wind = off)
    private val todaysWeather = By.text(Pattern.compile("High\\h.+Low\\h.+")) // with spaces that do not break

    @get:Rule val test = TestName()

    @Before fun clean() {
        app.getSharedPreferences("weather_voice", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("setup", Context.MODE_PRIVATE).edit().clear().commit()
        notifications.cancelAll()
        shell("cmd statusbar collapse") // left open by a test that failed, it would cover the app
        Scheduler.ensure(app) // without a place it cancels alarm and checks, which would say what the test waits for
        Store(app).languageChosen = true
        if (audio.ringerMode != AudioManager.RINGER_MODE_NORMAL) audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
    }

    @After fun restore() { Weather.get = realGet }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }

    private fun find(what: BySelector, name: String): UiObject2 {
        val end = SystemClock.uptimeMillis() + 40_000
        do {
            device.wait(Until.findObject(what), 3_000)?.let { return it }
            // A slow emulator's own programs stop responding now and then, and say so on top of the app.
            assertNull("The app froze", device.findObject(By.text("Weather Voice isn't responding")))
            device.findObject(By.res("android:id/aerr_wait"))?.click()
        } while (SystemClock.uptimeMillis() < end)
        picture("failed-${test.methodName}")
        throw AssertionError("Not on screen: $name")
    }

    private fun click(what: BySelector, name: String) = use(what, name) { it.click() }

    private fun type(text: String, name: String) = use(By.clazz(EditText::class.java), name) { it.text = text }

    private fun use(what: BySelector, name: String, how: (UiObject2) -> Unit) {
        repeat(5) {
            try {
                return how(find(what, name))
            } catch (e: StaleObjectException) { // the screen was redrawn between finding and using it
                Thread.sleep(500)
            }
        }
        throw AssertionError("Never held still: $name")
    }

    /** Dialog buttons are in capitals on some versions. A button further down is looked for, as a person does. */
    private fun tap(text: String) {
        val what = By.text(Pattern.compile(Pattern.quote(text), Pattern.CASE_INSENSITIVE))
        if (device.wait(Until.hasObject(what), 3_000) != true && device.hasObject(page)) scrollTo(text)
        click(what, text)
    }

    /** As a person does: again if nothing has happened, because the app ignores a tap while things are moving. */
    private fun tapFor(text: String, result: BySelector, name: String) {
        repeat(4) {
            tap(text)
            if (device.wait(Until.findObject(result), 6_000) != null) return
        }
        picture("failed-${test.methodName}")
        throw AssertionError("Tapping $text did not lead to: $name")
    }

    /** Answers one of Android's permission questions, which ignore taps at first to prevent accidents. */
    private fun answer(text: String) {
        val button = By.text(text)
        find(button, text)
        repeat(5) {
            Thread.sleep(1000)
            device.findObject(button)?.click()
            if (device.wait(Until.gone(button), 3000)) return
        }
        picture("failed-${test.methodName}")
        throw AssertionError("The question did not go away: $text")
    }

    /** Finds a text that may be further down. The spaces in times are special ones, which look the same. */
    private fun findBelow(text: String, name: String) {
        val what = By.text(Pattern.compile(Pattern.quote(text).replace(" ", "\\E\\h\\Q")))
        repeat(12) { if (!device.hasObject(what) && device.hasObject(page)) scroll().scrollForward() }
        find(what, name)
    }

    private val page = By.pkg(app.packageName).scrollable(true)
    private fun scroll() = UiScrollable(UiSelector().packageName(app.packageName).scrollable(true))

    private fun scrollTo(text: String) {
        scroll().scrollIntoView(UiSelector().text(text))
    }

    /** Half size, which is plenty for looking at. */
    private fun picture(name: String) {
        device.waitForIdle()
        Thread.sleep(800)
        val shot = instrumentation.uiAutomation.takeScreenshot().copy(Bitmap.Config.ARGB_8888, false)
        val small = Bitmap.createScaledBitmap(shot, shot.width / 2, shot.height / 2, true)
        File(app.getExternalFilesDir(null), "$name.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 80, it) }
    }

    private fun open(a: Class<*>, id: String? = null, risk: Boolean = false) = app.startActivity(
        Intent(app, a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(PlaceActivity.ID, id).putExtra(MyAlertsActivity.RISK, risk),
    )

    private fun show(a: Class<*>, id: String?, picture: String, waitFor: String, risk: Boolean = false) {
        open(a, id, risk)
        find(By.textContains(waitFor), waitFor)
        notifications.cancelAll() // or a real alert may cover the picture
        Thread.sleep(500)
        picture(picture)
    }

    /** 43 degrees now, and a thunderstorm in two hours. With [start], cool until then and hot for three hours. */
    private fun fakeWeather(start: Long? = null, storm: Boolean = true) {
        val now = if (start != null) start - 3600 else System.currentTimeMillis() / 1000 / 3600 * 3600
        fake(now, 12, temp = { if (start == null || it in 1..3) 43 else 20 }, chance = { 70 }, code = { if (it == 2 && storm) 95 else 2 })
    }

    /**
     * Seven days from midnight: storms in two hours, through the next night and on the third day, and great heat on
     * the next two afternoons. On the third day a storm goes on from the day before and heat begins later.
     */
    private fun fakeWeek() {
        val hour = (Math.floorMod(System.currentTimeMillis() / 1000 + INDIA, 86400L) / 3600).toInt()
        val stormy = setOf(hour + 2, hour + 3, 47, 48, 49, 50, 48 + 16, 48 + 17)
        fake(
            midnight(System.currentTimeMillis() / 1000), 168, temp = { if (it / 24 in 1..2 && it % 24 in 12..15) 46 else 30 },
            chance = { if (it in stormy) 80 else 10 }, code = { if (it in stormy) 95 else 2 },
        )
    }

    private fun midnight(t: Long) = Math.floorDiv(t + INDIA, 86400L) * 86400 - INDIA

    private fun fake(from: Long, count: Int, temp: (Int) -> Int, chance: (Int) -> Int, code: (Int) -> Int) {
        fun hours(f: (Int) -> Any) = (0 until count).map(f).joinToString(",", "[", "]")
        fun days(f: (Int) -> Any) = (0 until 7).map(f).joinToString(",", "[", "]")
        val forecast = """{"utc_offset_seconds":$INDIA,"hourly":{"time":${hours { from + it * 3600L }},
            "temperature_2m":${hours(temp)},"relative_humidity_2m":${hours { 75 }},"precipitation_probability":${hours(chance)},
            "precipitation":${hours { 1 }},"weather_code":${hours(code)},"wind_gusts_10m":${hours { 20 }},"uv_index":${hours { 5 }}},
            "daily":{"time":${days { midnight(from) + it * 86400L }},"weather_code":${days { if (it == 0) 95 else 61 }},
            "temperature_2m_max":${days { 43 - it }},"temperature_2m_min":${days { 29 }},"precipitation_probability_max":${days { 70 }}}}"""
        Weather.get = { if ("air-quality" in it) """{"hourly":{"time":[],"us_aqi":[]}}""" else forecast }
    }

    /** For tests in which only something else should speak. */
    private fun Store.withoutDangers() = dangers().forEach { saveAlert(it.copy(on = false)) }

    /** The way a person does it, with the real weather service. */
    @Test fun addingAPlaceByHand() {
        Store(app).languageChosen = false
        open(MainActivity::class.java)
        find(By.text("English"), "the language question")
        picture("first-start")
        tap("English")
        tap("Add a place")
        type("Hyderabad", "search field")
        tap("Search")
        val result = By.textContains("Telangana") // the search field itself also says Hyderabad
        find(result, "a result in Telangana")
        picture("search")
        click(result, "a result in Telangana")
        find(todaysWeather, "today's weather")
        picture("home-real")
        click(By.desc("Refresh"), "refresh button")
        find(todaysWeather, "today's weather again")

        tapFor("Hyderabad", By.text("Read the forecast now"), "the place's page")
        find(By.text("Next 7 days"), "the days to come")
        picture("place-real")
        tap("Add a time")
        click(By.desc("9"), "nine on the clock")
        picture("clock")
        tap("OK")
        find(By.text(Pattern.compile("(?i)9:00.am")), "the new time")
        click(By.desc(Pattern.compile("(?i)remove 7:00.am\\?")), "remove button")
        tap("OK")
        assertTrue("7:00 is gone", device.wait(Until.gone(By.text(Pattern.compile("(?i)7:00.am"))), 5000))

        scrollTo("Air quality") // the card below, so that this one is well in view
        tap("Strong sun (UV)")
        click(By.desc("More: UV index above"), "plus button")
        find(By.text("9"), "the new limit")
        picture("place-real-end")
        val rules = Store(app).places().single().rules
        assertEquals(Rules().copy(dailyTimes = listOf(9 * 60), uv = Limit(true, 9)), rules)
    }

    @Test fun alertsOnceInTheChosenLanguage() {
        fakeWeather()
        val store = Store(app)
        store.language = Lang.TELUGU
        store.quietOn = false
        store.withoutDangers()
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = usualRules))

        val first = Checker.run(app, 0).speech
        assertEquals(2, first.size) // storm and heat
        assertTrue("the warning comes first", first[0].severe)
        assertTrue(first[0].text.startsWith("హెచ్చరిక. Guntur"))
        assertTrue(first[0].english.startsWith("Warning. Guntur"))
        assertEquals("nothing is repeated", 0, Checker.run(app, 0).speech.size)

        Thread.sleep(1000)
        assertEquals(2, notifications.activeNotifications.count { it.tag?.endsWith(":p") == true })
        device.openNotification()
        Thread.sleep(1500)
        picture("notifications")
        device.pressBack()
    }

    /** From the first warning, through reminders in a single notification, until it is called off. */
    @Test fun dangerIsRepeatedUntilItIsCalledOff() {
        fakeWeather()
        val store = Store(app)
        store.quietOn = false
        val rules = silentRules.copy(rain = Limit(true, 50), hot = Limit(true, 40, aloud = false))
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = rules))
        val key = Store.riskKey(Dangers.STORM, "p")
        fun shown() = notifications.activeNotifications.filter { it.tag == key }.map { n ->
            n.notification.extras.getCharSequence("android.text").toString() to n.notification.actions.map { it.title.toString() }
        }
        fun twoHoursLater() = store.remember("p") { m -> Unit to m.copy(risks = m.risks.mapValues { it.value.copy(last = it.value.last - 7200) }) }

        // The built-in storm alert would only repeat it, and the heat is to be written only.
        val first = Checker.run(app, 0).speech.single()
        Thread.sleep(1000)
        assertTrue("speaks at any time", first.always)
        assertTrue(first.text, first.text.startsWith("High risk. Guntur, ") && first.text.endsWith(": thunderstorms. Stay indoors."))
        assertEquals(listOf(first.text to listOf("Read aloud", "Stop reminders")), shown())
        assertEquals(setOf(key, "HOT:p"), notifications.activeNotifications.mapNotNull { it.tag }.filter { it.endsWith(":p") }.toSet())
        assertEquals("not yet again", 0, Checker.run(app, 0).speech.size)
        device.openNotification()
        find(By.textStartsWith("High risk. Guntur, "), "the warning among the notifications")
        picture("notification-risk")
        // Android unfolds the topmost, which should be this one, but the order is up to Android.
        Log.i(TAG, "Stop button in sight: ${device.hasObject(By.text(Pattern.compile("(?i)stop reminders")))}")
        device.pressBack()

        twoHoursLater()
        store.dangers().first { it.id == Dangers.STORM }.let { store.saveAlert(it.copy(message = "Bring the goats in")) } // no new danger
        val again = Checker.run(app, 0).speech.single()
        assertFalse("reminders keep to the quiet rules", again.always)
        assertTrue(again.text, again.text.startsWith("High risk. Bring the goats in. Guntur, "))

        fakeWeather(storm = false)
        val gone = Checker.run(app, 0).speech.single()
        Thread.sleep(1000)
        assertEquals("Guntur, no longer expected: Thunderstorm.", gone.text)
        assertEquals("the warning is replaced", listOf(gone.text to listOf("Read aloud")), shown())
        assertEquals("told once", 0, Checker.run(app, 0).speech.size)

        // Comes back, and is stopped from its notification.
        fakeWeather()
        assertTrue(Checker.run(app, 0).speech.single().always)
        Thread.sleep(1000)
        notifications.activeNotifications.single { it.tag == key }.notification.actions[1].actionIntent.send()
        Thread.sleep(2000)
        assertEquals("the notification is gone", 0, shown().size)
        twoHoursLater()
        assertEquals("stopped", 0, Checker.run(app, 0).speech.size)
    }

    /** The high-risk window and the card on the home screen, from the first tap. */
    @Test fun highRiskByHand() {
        fakeWeather()
        val store = Store(app)
        store.quietOn = false
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = silentRules))
        assertNotNull(Weather.refresh(store, store.place("p")!!))
        open(MainActivity::class.java)
        tapFor("High risk", By.textStartsWith("Dangerous weather"), "the explanation")
        picture("risk")
        tapFor("Extreme heat", By.text("Remind me"), "the danger")
        click(By.desc("Less: Temperature (°C) · At least"), "minus button")
        find(By.text("44"), "the new trigger value")
        tap("Every 30 minutes")
        picture("risk-heat")
        device.pressBack()
        find(By.textContains("≥\u00A044"), "the new trigger value in the list")
        val heat = store.dangers().first { it.id == Dangers.HEAT }
        assertEquals(44, heat.conditions.single().value)
        assertEquals(30, heat.everyMinutes)

        scrollTo("Add a danger")
        tapFor("Add a danger", By.text("Add a condition"), "a new danger")
        tap("Add a condition")
        tap("Humidity (%)")
        find(By.textStartsWith("Next in the forecast: "), "when it is expected")
        picture("risk-own")
        device.pressBack()
        find(By.textContains("Humidity (%) ≥"), "the new danger in the list")
        assertEquals(listOf(Condition(Measure.HUMIDITY)), store.dangers().last().conditions)
        assertTrue("not among the other alerts", store.alerts().isEmpty())
        store.removeAlert(store.dangers().last().id)

        Checker.run(app, 0) // unless a background check has announced it already
        open(MainActivity::class.java)
        find(By.textStartsWith("High risk. Guntur, "), "the danger on the home screen")
        notifications.cancelAll()
        picture("home-risk")
        val card = By.textStartsWith("High risk. Guntur, ")
        repeat(3) { if (device.hasObject(card)) { tap("Stop reminders"); device.wait(Until.gone(card), 5000) } }
        assertFalse("the card is gone", device.hasObject(card))
        assertTrue(store.risk(Dangers.STORM, "p")!!.stopped)
    }

    /** Choosing a language rebuilds the page, which must not mix up the choices on it. */
    @Test fun languageInSettings() {
        val store = Store(app)
        open(SettingsActivity::class.java)
        val chosen = listOf(Lang.TELUGU, Lang.ENGLISH, Lang.TAMIL, Lang.HINDI)
        val got = chosen.map { lang ->
            tap(lang.label)
            Thread.sleep(3000)
            Log.i(TAG, "Chose ${lang.label}, got ${store.language.label}, speed ${store.speedPercent}")
            store.language
        }
        assertEquals(chosen, got)
        assertEquals(100, store.speedPercent)
    }

    @Test fun testWithTheAppClosedByHand() {
        if (Build.VERSION.SDK_INT in 31..32) shell("appops set ${app.packageName} SCHEDULE_EXACT_ALARM allow")
        open(SettingsActivity::class.java)
        tapFor("Test with the app closed", By.textStartsWith("Now close the app"), "what to do")
        picture("test-closed")
        tap("OK")
        device.pressHome()
        waitFor("the test, a minute later", 100) { notifications.activeNotifications.any { it.tag == Scheduler.TEST } }
        waitFor("a voice") { Speaker.isSpeaking }
    }

    /** Turning the phone rebuilds the page, too, which once crashed the app and once changed what was chosen. */
    @Test fun turningThePhoneChangesNoAlert() {
        val store = Store(app)
        store.withoutDangers()
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = silentRules))
        store.add(Place("q", "Home village", 17.1, 81.2, rules = silentRules))
        val conditions = listOf(Condition(Measure.GUST, above = false), Condition(Measure.UV))
        val alerts = listOf(
            MyAlert("mine", placeId = "q", conditions = conditions, all = false, message = "Close the windows"),
            store.dangers().first().copy(placeId = "p", everyMinutes = 30),
        )
        alerts.forEach { store.saveAlert(it) }
        fun turn() {
            device.setOrientationLeft()
            Thread.sleep(3000)
            device.setOrientationNatural()
            Thread.sleep(3000)
        }
        try {
            for (a in alerts) {
                open(AlertActivity::class.java, a.id)
                find(By.text("Which weather"), "the alert")
                turn()
                find(By.text("Which weather"), "the alert after turning")
                Log.i(TAG, "After turning the phone: ${store.alert(a.id)}")
            }
            val place = store.place("p")
            open(PlaceActivity::class.java, "p")
            find(By.text("Read the forecast now"), "the place")
            turn()
            find(By.text("Read the forecast now"), "the place after turning")
            assertEquals(place, store.place("p"))
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
        assertEquals(alerts, alerts.map { store.alert(it.id) })
    }

    /** What the user has switched on, with times, for today and for the week: written and read. */
    @Test fun listenToTheComingWeather() {
        fakeWeek()
        val store = Store(app)
        store.quietOn = false
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = usualRules))
        assertNotNull(Weather.refresh(store, store.place("p")!!))
        open(MainActivity::class.java)
        tapFor("Listen to the coming weather", By.text("Next 7 days"), "the choice of days")
        tap("Today")
        waitFor("reading begins") { Speaker.isSpeaking }
        find(By.text("Stop"), "stop button")
        waitFor("reading ends") { !Speaker.isSpeaking }
        assertTrue("the button goes, too", device.wait(Until.gone(By.text("Stop")), 5000))
        tap("Next 7 days")
        find(By.text("Tomorrow"), "tomorrow")
        find(By.text(Pattern.compile("(?i)High risk: Temperature up to 46 degrees, from 12.pm to 4.pm\\.")), "the heat of tomorrow")
        waitFor("reading begins") { Speaker.isSpeaking }
        picture("listen")
        tap("Stop")
        waitFor("reading is stopped") { !Speaker.isSpeaking }
        findBelow("High risk: Thunderstorms, until 3 AM.", "the storm that goes on from the day before")
        findBelow("Nothing.", "days that bring nothing")
        findBelow("Strong wind, very heavy rain: nothing.", "chosen weather that does not come")
        picture("listen-end")
        if (device.hasObject(page)) scroll().scrollToBeginning(5)
        click(By.clazz(Button::class.java).text("Next 7 days"), "the button, not the heading")
        waitFor("reading begins") { Speaker.isSpeaking }
        device.pressBack()
        waitFor("leaving the screen ends it") { !Speaker.isSpeaking }
    }

    private fun waitFor(what: String, seconds: Int = 60, isTrue: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + seconds * 1000
        while (!isTrue()) {
            if (SystemClock.uptimeMillis() >= end) {
                picture("failed-${test.methodName}")
                throw AssertionError("Not in time: $what")
            }
            Thread.sleep(50)
        }
    }

    /** The home screen used to miss weather that arrived while it was being drawn. */
    @Test fun homeShowsWhatABackgroundCheckBrings() {
        Weather.get = { throw IOException("no connection") }
        val store = Store(app)
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = usualRules))
        open(MainActivity::class.java)
        find(By.text("No weather data yet"), "a place without weather")
        Thread.sleep(2000) // the screen's own attempt has failed by now
        fakeWeather()
        assertNotNull(Weather.refresh(store, store.place("p")!!)) // as a background check does
        find(By.textContains("43°"), "the weather, without touching the screen")
        find(By.desc(Pattern.compile("\\d+\\h[AaPp][Mm]: Thunderstorms, 43°, Rain 70%")), "the storm among the next hours")
        find(By.textStartsWith("Next notification: "), "when the next notification comes")
    }

    /** With a limit that the weather already reaches, nobody should have to wait for the next regular check. */
    @Test fun aNewLimitIsToldWithinAMinute() {
        fakeWeather(storm = false)
        val store = Store(app)
        store.quietOn = false
        store.withoutDangers()
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = silentRules.copy(hot = Limit(false, 40))))
        assertNotNull(Weather.refresh(store, store.place("p")!!))
        if (Build.VERSION.SDK_INT in 31..32) shell("appops set ${app.packageName} SCHEDULE_EXACT_ALARM allow")
        open(PlaceActivity::class.java, "p")
        find(By.text("43°"), "the weather")
        tap("Heat")
        waitFor("heat is switched on", 10) { store.place("p")!!.rules.hot.on }
        waitFor("a notification about the heat", 100) { notifications.activeNotifications.any { it.tag == "HOT:p" } }
    }

    /** A background check may bring weather at any moment, also while a name is being typed. */
    @Test fun newWeatherDoesNotDisturbTyping() {
        fakeWeather()
        val store = Store(app)
        store.withoutDangers()
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = silentRules))
        assertNotNull(Weather.refresh(store, store.place("p")!!))
        open(PlaceActivity::class.java, "p")
        find(By.text("43°"), "the weather")
        scroll().scrollIntoView(UiSelector().className(EditText::class.java))
        click(By.clazz(EditText::class.java), "the name")
        type("Grandmother", "the name")
        fake(System.currentTimeMillis() / 1000 / 3600 * 3600, 12, temp = { 21 }, chance = { 10 }, code = { 2 })
        assertNotNull(Weather.refresh(store, store.place("p")!!))
        Thread.sleep(1500)
        val field = find(By.clazz(EditText::class.java), "the name")
        assertEquals("Grandmother", field.text)
        assertTrue("still being typed", field.isFocused)
        assertEquals("Grandmother", store.place("p")!!.name)
        scroll().scrollToBeginning(5)
        find(By.text("21°"), "the new weather above")
    }

    @Test fun screens() {
        fakeWeather()
        val store = Store(app)
        show(MainActivity::class.java, null, "empty", "Which place")
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = usualRules))
        store.add(Place("q", "Home village", 17.1, 81.2, rules = usualRules))
        show(MainActivity::class.java, null, "home", "43")
        show(PlaceActivity::class.java, "p", "place", "Next 7 days")
        scrollTo("Strong wind")
        picture("place-settings")
        show(SettingsActivity::class.java, null, "settings", "Read alerts aloud")
        store.saveAlert(MyAlert(
            "mine", placeId = "p", message = "బట్టలు లోపలికి తీసుకురండి", atStart = true, eveningBefore = true,
            conditions = listOf(Condition(Measure.WEATHER, skies = setOf(Sky.RAIN, Sky.STORM)), Condition(Measure.HUMIDITY)),
        ))
        store.saveAlert(MyAlert("other", conditions = listOf(Condition(Measure.GUST), Condition(Measure.UV)), all = false, on = false))
        fakeWeek()
        for (p in store.places()) Weather.refresh(store, p)
        store.language = Lang.MALAYALAM // its words are the longest
        show(MainActivity::class.java, null, "home-malayalam", "Guntur")
        scrollTo("വരാനിരിക്കുന്ന കാലാവസ്ഥ കേൾക്കുക")
        picture("home-malayalam-buttons")
        store.language = Lang.TELUGU
        show(MyAlertsActivity::class.java, null, "risk-telugu", "ప్రమాదకర వాతావరణం", risk = true)
        show(ListenActivity::class.java, "p", "listen-today-telugu", "రాబోయే 7 రోజులు")
        tap("రాబోయే 7 రోజులు")
        picture("listen-telugu")
        Speaker.stop()
        show(MyAlertsActivity::class.java, null, "alerts-telugu", "కొత్త హెచ్చరిక")
        show(AlertActivity::class.java, "mine", "alert-telugu", "ఏ వాతావరణం")
        show(MainActivity::class.java, null, "home-telugu", "Guntur")
        show(PlaceActivity::class.java, "p", "place-telugu", "రాబోయే 7 రోజులు")
        scrollTo("బలమైన గాలి")
        picture("place-telugu-settings")
        show(SettingsActivity::class.java, null, "settings-telugu", "సెట్టింగ్‌లు")
        if (Build.VERSION.SDK_INT >= 29) {
            store.language = Lang.TAMIL
            shell("cmd uimode night yes")
            shell("settings put system font_scale 1.3")
            try {
                show(PlaceActivity::class.java, "p", "place-tamil-dark-large", "அடுத்த 7 நாட்கள்")
                show(AlertActivity::class.java, "mine", "alert-tamil-dark-large", "எந்த வானிலை")
                show(AlertActivity::class.java, Dangers.HEAT, "risk-tamil-dark-large", "எந்த வானிலை")
                show(MainActivity::class.java, null, "home-tamil-dark-large", "Guntur")
                show(SettingsActivity::class.java, null, "settings-tamil-dark-large", "அமைப்புகள்")
            } finally {
                shell("cmd uimode night no")
                shell("settings put system font_scale 1.0")
            }
        }
    }

    /** From the first tap to hearing it. */
    @Test fun myAlertByHand() {
        fakeWeather()
        val store = Store(app)
        store.quietOn = false
        store.withoutDangers()
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = silentRules))
        store.add(Place("q", "Home village", 17.1, 81.2, rules = silentRules))
        open(MainActivity::class.java)
        tapFor("My alerts", By.textStartsWith("Choose exactly the weather"), "the explanation")
        tap("New alert")
        tap("Add a condition")
        tap("Type of weather")
        tap("Rain")
        tap("Thunderstorms")
        picture("alert-weather")
        tap("OK")
        find(By.textStartsWith("Next in the forecast: "), "when it is expected")
        tap("Add a condition")
        tap("Temperature (°C)")
        click(By.desc("More: Temperature (°C)"), "plus button")
        find(By.text("36"), "the new limit")
        picture("alert-top")
        scrollTo("When to tell me")
        tap("Guntur")
        scrollTo("Hear an example")
        tap("When it starts")
        type("Take the clothes in", "message field")
        tap("Important")
        picture("alert-bottom")
        device.pressBack()
        find(By.text("Take the clothes in"), "the alert in the list")
        picture("alerts")

        val made = store.alerts().single()
        val conditions = listOf(Condition(Measure.WEATHER, skies = setOf(Sky.RAIN, Sky.STORM)), Condition(Measure.TEMPERATURE, value = 36))
        assertEquals(
            MyAlert(made.id, placeId = "p", conditions = conditions, message = "Take the clothes in", atStart = true, important = true), made,
        )
        store.removeAlert(made.id) // forgets what a background check may have announced by now
        store.saveAlert(made)
        val said = Checker.run(app, 0).speech.single()
        Log.i(TAG, "Own alert: ${said.text}")
        assertTrue(said.always)
        assertTrue(said.text, said.text.startsWith("Take the clothes in. Guntur, "))
        assertTrue(said.text, said.text.endsWith(": thunderstorms, temperature up to 43 degrees."))
        assertEquals("nothing is repeated", 0, Checker.run(app, 0).speech.size)

        tapFor("Take the clothes in", By.text("Which weather"), "the alert")
        scrollTo("Delete this alert")
        tap("Delete this alert")
        tap("OK")
        find(By.textStartsWith("Choose exactly the weather"), "an empty list again")
        assertTrue(store.alerts().isEmpty())
    }

    /** Slight rain is only shown. Once it is likely, it comes again: read aloud, and with a sound of its own. */
    @Test fun likelyRainIsReadAloud() {
        val store = Store(app)
        store.quietOn = false
        store.withoutDangers()
        val rain = silentRules.copy(leadHours = 6, rain = Limit(true, 1), rainVoiceAt = 70)
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = rain))
        val hour = System.currentTimeMillis() / 1000 / 3600 * 3600
        fun check(chance: Int): List<String> {
            fake(hour, 12, temp = { 25 }, chance = { if (it in 3..5) chance else 2 }, code = { 3 })
            return Checker.run(app, 0).speech.map { it.text }
        }
        fun shownAs(channel: String) = waitFor("a notification of the kind $channel", 10) {
            notifications.activeNotifications.any { it.tag == "RAIN:p" && it.notification.channelId == channel }
        }
        assertEquals("slight rain is not read aloud", emptyList<String>(), check(30))
        shownAs("alerts")
        val said = check(75).single()
        assertTrue(said, said.matches(Regex("Guntur: it may rain in about [23] hours\\. Chance 75 percent\\.")))
        shownAs(Notifier.LIKELY)
        assertEquals("nothing is repeated", emptyList<String>(), check(80))

        store.update("p") { it.copy(rules = it.rules.copy(shortRain = true)) }
        for (lang in Lang.entries) {
            store.language = lang
            store.forgetTold("p", AlertType.RAIN)
            val brief = check(80).single()
            Log.i(TAG, "Short rain ${lang.code}: $brief")
            assertTrue(brief, "80" in brief && '%' !in brief && "Guntur" !in brief && brief.length < 60)
        }
    }

    /** The rain card of a place, up to Android's page for the sound. */
    @Test fun rainByHand() {
        fakeWeather(storm = false)
        val store = Store(app)
        store.withoutDangers()
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = silentRules.copy(rain = Limit(true, 50))))
        assertNotNull(Weather.refresh(store, store.place("p")!!))
        open(PlaceActivity::class.java, "p")
        find(By.text("43°"), "the weather")
        scrollTo("Short message")
        repeat(5) { click(By.desc("Less: Chance of rain at least (%)"), "minus button") } // 40, 30, 20, 10, 1
        repeat(7) { click(By.desc("More: Read aloud from (%)"), "plus button") } // 10 to 70
        tap("Short message")
        picture("rain-card")
        val rules = store.place("p")!!.rules
        assertEquals(silentRules.copy(rain = Limit(true, 1), rainVoiceAt = 70, shortRain = true), rules)
        tap("Sound: Likely rain")
        waitFor("Android's page for its sound") { // newer versions draw its name themselves, so that it is no text
            fun there() = By.pkg("com.android.settings")
            listOf(there().textContains("Likely rain"), there().descContains("Likely rain"), there().text("Show notifications")).any(device::hasObject)
        }
        picture("rain-sound")
        device.pressBack()
        find(By.text("Short message"), "the app again")
    }

    /** Every sentence in every language, for reading in the log. */
    @Test fun ownAlertSentences() {
        val p = Place("p", "Guntur", 16.3, 80.4)
        val a = MyAlert("a", conditions = Measure.entries.map { Condition(it, skies = Sky.entries.toSet()) } +
            Condition(Measure.TEMPERATURE, above = false) + Condition(Measure.HUMIDITY, above = false), message = "OK")
        val now = 1_749_493_800L
        val hour = Hour(now, 35.0, 60.0, 5.0, 63, 40.0, 8.0, 200.0, 70.0)
        for (lang in Lang.entries) {
            for (m in Moment.entries) {
                val e = Event(now + if (m == Moment.EVENING) 30 * 3600 else 2 * 3600, now + 33 * 3600, listOf(hour), false)
                val said = Messages.mine(app, lang, p, a, Due(m, e), 19800, now)
                Log.i(TAG, "Say ${lang.code} $m: ${said.text}")
                assertTrue(said.text, said.text.startsWith("OK. Guntur, ") && '%' !in said.text && "null" !in said.text)
            }
            val example = Messages.example(app, lang, p, a, now)
            assertTrue(example.text, example.text.startsWith("OK. Guntur, "))
        }
    }

    /** What dangers and the outlook say, in every language, for reading in the log. */
    @Test fun riskAndOutlookSentences() {
        val p = Place("p", "Guntur", 16.3, 80.4)
        val now = 1_749_493_800L + 10 * 3600 // ten in the morning in India
        val hours = List(168) { h ->
            val hot = h / 24 == 3 && h % 24 in 12..15
            Hour(now + (h - 10) * 3600L, if (hot) 46.0 else 30.0, if (h in 13..15) 80.0 else 10.0, 1.0, if (h in 13..15 || h in 47..49) 95 else 2, 20.0, 5.0, 90.0, 60.0)
        }
        val f = Forecast(INDIA.toInt(), hours, emptyList())
        val storm = Dangers.all.first { it.id == Dangers.STORM }
        val own = storm.copy(id = "own", message = "OK!", conditions = listOf(Condition(Measure.RAIN_CHANCE), Condition(Measure.TEMPERATURE, value = 25)))
        val event = Event(now + 3 * 3600, now + 6 * 3600, hours.subList(13, 16), false)
        for (lang in Lang.entries) {
            fun say(name: String, texts: List<Utterance>) = texts.forEach {
                Log.i(TAG, "Say ${lang.code} $name: ${it.text}")
                assertTrue(it.text, '%' !in it.text && "null" !in it.text)
                assertFalse("no weather in: ${it.text}", Regex(": *([.।]|$)").containsMatchIn(it.text))
            }
            for (a in listOf(storm, own)) for (word in RiskWord.entries) {
                val e = event.copy(start = if (word == RiskWord.AGAIN) now - 60 else if (word == RiskWord.LATER) now + 15 * 3600 else event.start)
                say("$word", listOf(Messages.risk(app, lang, p, a, RiskStep(word, e, null), INDIA.toInt(), now)))
            }
            val calm = f.copy(hours = f.hours.map { it.copy(temp = 30.0, rainChance = 5.0, code = 1) })
            say("today", Messages.outlookAloud(app, lang, p, Store(app).switchedOn(p), f, now, 1))
            say("week", Messages.outlookAloud(app, lang, p, Store(app).switchedOn(p), f, now, 7))
            say("calm", Messages.outlookAloud(app, lang, p, Store(app).switchedOn(p) + own, calm, now, 7))
            say("off", Messages.outlookAloud(app, lang, p, emptyList(), f, now, 7))
            Log.i(TAG, "Say ${lang.code} times: " + List(24) { Messages.clock(lang.wrap(app), now + it * 3600L, INDIA.toInt()) } +
                Messages.clock(lang.wrap(app), now + 1800, INDIA.toInt()))
        }
        assertEquals(
            listOf(
                "guntur, today: high risk: thunderstorms, from 1 pm to 4 pm. chance of rain 80 percent, from 1 pm to 4 pm.",
                "tomorrow: high risk: thunderstorms, from 11 pm.",
                "next 7 days: heat, strong wind, very heavy rain: nothing.",
            ),
            Messages.outlookAloud(app, Lang.ENGLISH, p, Store(app).switchedOn(p), f, now, 2).map { it.text.lowercase().replace('\u00A0', ' ') },
        )
    }

    /** Uses the real service, so it also proves the addresses and field names are right. */
    /** The service may be slow for a moment, which is no fault of the app. */
    private fun realWeather(store: Store, p: Place): Forecast {
        repeat(3) {
            Weather.refresh(store, p)?.let { return it }
            Thread.sleep(10_000)
        }
        throw AssertionError("The weather service does not answer")
    }

    @Test fun realServiceAnswers() {
        val hit = Weather.search(app, "Hyderabad", Lang.ENGLISH).first()
        val store = Store(app)
        val p = Place("real", hit.name, hit.lat, hit.lon, rules = Rules(aqi = Limit(true, 200)))
        store.add(p)
        val f = realWeather(store, p)
        val nowSec = System.currentTimeMillis() / 1000
        val hour = f.hourAt(nowSec)!!
        for ((name, v) in listOf("temp" to hour.temp, "chance" to hour.rainChance, "rain" to hour.rainMm, "gust" to hour.gust, "humidity" to hour.humidity, "uv" to hour.uv, "aqi" to hour.aqi)) {
            assertFalse("$name is missing", v.isNaN())
        }
        assertTrue(hour.code >= 0)
        val today = f.days.first { it.epochDay == f.localEpochDay(nowSec) }
        assertFalse(today.high.isNaN() || today.low.isNaN() || today.rainChance.isNaN())
    }

    /** Real forecasts have what made-up ones lack: weather that lasts for days, gaps, and readings that end early. */
    @Test fun outlookOfRealWeather() {
        val store = Store(app)
        store.dangers().forEach { store.saveAlert(it.copy(on = true)) }
        val often = Rules(
            rain = Limit(true, 10), hot = Limit(true, 20), cold = Limit(true, 25), wind = Limit(true, 10), uv = Limit(true, 2), aqi = Limit(true, 50),
        )
        val cities = listOf("Hyderabad" to (17.4 to 78.5), "Chennai" to (13.1 to 80.3), "Mumbai" to (19.1 to 72.9), "Leh" to (34.2 to 77.6), "Singapore" to (1.3 to 103.8))
        for ((name, at) in cities) for ((kind, rules) in listOf("often" to often, "standard" to Rules())) {
            val p = Place("$name-$kind", name, at.first, at.second, rules = rules)
            store.add(p)
            val f = realWeather(store, p)
            val now = System.currentTimeMillis() / 1000
            for (lang in Lang.entries) for (count in listOf(1, 7)) {
                val texts = Messages.outlookAloud(app, lang, p, store.switchedOn(p), f, now, count)
                assertTrue("$name in ${lang.code}", texts.isNotEmpty() && texts.all { it.text.isNotBlank() && '%' !in it.text })
                if (lang == Lang.ENGLISH) texts.forEach { Log.i(TAG, "Real $kind $count: ${it.text}") }
            }
        }
        // And the way a person sees it, all places on one page.
        open(ListenActivity::class.java)
        tap("Next 7 days")
        waitFor("reading begins") { Speaker.isSpeaking }
        find(By.text("Hyderabad"), "the first place")
        picture("listen-real")
        Speaker.stop()
    }

    @Test fun searchInEveryLanguage() {
        for (lang in Lang.entries) {
            val hits = Weather.search(app, "Hyderabad", lang)
            assertTrue(lang.name, hits.isNotEmpty())
            Log.i(TAG, "Search ${lang.code}: ${hits.take(2).map { "${it.name} (${it.region})" }}")
        }
        // Typed in the language's own letters.
        val typed = mapOf(
            Lang.HINDI to listOf("दिल्ली", "हैदराबाद", "लखनऊ"), Lang.TELUGU to listOf("హైదరాబాద్", "హైదరాబాదు", "గుంటూరు", "విజయవాడ"),
            Lang.TAMIL to listOf("சென்னை", "மதுரை"), Lang.KANNADA to listOf("ಬೆಂಗಳೂರು", "ಮೈಸೂರು"),
            Lang.MALAYALAM to listOf("കൊച്ചി"), Lang.MARATHI to listOf("पुणे", "मुंबई"), Lang.BENGALI to listOf("কলকাতা"),
        )
        for ((lang, names) in typed) for (name in names) {
            Log.i(TAG, "Search ${lang.code} $name: ${Weather.search(app, name, lang).take(2).map { "${it.name} (${it.region})" }}")
        }
    }

    @Test fun currentLocation() {
        val store = Store(app)
        store.add(Place("here", "", Double.NaN, Double.NaN, isCurrent = true))
        open(MainActivity::class.java)
        find(By.text("Current location"), "the place")
        val found = Weather.locate(app, store, store.places().single())
        Log.i(TAG, "Current location found: ${found.hasPosition}")
        // Older emulators have no provider that serves approximate location.
        if (Build.VERSION.SDK_INT >= 31) {
            assertTrue(found.hasPosition)
            assertEquals("the place set by emulator-test.sh", 17.4, found.lat, 0.2)
        }
    }

    /** How many texts were spoken, and which kinds of sound were playing meanwhile. */
    private fun speak(u: Utterance, asked: Boolean = false): Pair<Int, Set<Int>> {
        val sounds = HashSet<Int>()
        var spoken = -1
        val t = Thread { spoken = Speaker(app).speak(listOf(u), asked, holdMs = 0) }
        t.start()
        while (t.isAlive) {
            audio.activePlaybackConfigurations.mapTo(sounds) { it.audioAttributes.usage }
            Thread.sleep(50)
        }
        return spoken to sounds
    }

    @Test fun quietRules() {
        val store = Store(app)
        store.quietOn = false
        val normal = Utterance("This is a test of the voice.", "This is a test of the voice.")
        val severe = normal.copy(severe = true)
        val media = AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE
        val alarm = AudioAttributes.USAGE_ALARM

        val (count, sounds) = speak(normal)
        assertEquals(1, count)
        assertTrue("heard as speech: $sounds", media in sounds)

        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        store.quietOn = true
        store.quietFrom = (now + 1440 - 60) % 1440
        store.quietTo = (now + 60) % 1440
        checkQuiet(normal, severe, alarm)
        store.quietOn = false

        if (Build.VERSION.SDK_INT >= 28) { // earlier versions have no command that lets a test silence the phone
            shell("cmd notification allow_dnd ${app.packageName}")
            Thread.sleep(500)
            audio.ringerMode = AudioManager.RINGER_MODE_SILENT
            try {
                Thread.sleep(500)
                checkQuiet(normal, severe, alarm)
                store.respectSilent = false
                assertEquals("allowed on silent", 1, speak(normal).first)
            } finally {
                audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
            }
        }
        store.readAloud = false
        assertEquals("reading aloud is off", 0, speak(severe).first)
    }

    private fun checkQuiet(normal: Utterance, severe: Utterance, alarm: Int) {
        assertEquals("a normal alert stays quiet", 0, speak(normal).first)
        assertEquals("the user asked", 1, speak(normal, asked = true).first)
        val (count, sounds) = speak(severe)
        assertEquals("a severe alert speaks", 1, count)
        assertTrue("as an alarm: $sounds", alarm in sounds)
        val store = Store(app)
        store.severeOverride = false
        assertEquals("unless switched off", 0, speak(severe).first)
        store.severeOverride = true
    }

    /** In its own voice, or in English while that is not on the phone. The Speaker log shows which. */
    @Test fun everyLanguageIsSpoken() {
        val store = Store(app)
        store.quietOn = false
        val missing = Lang.entries.toMutableList()
        if (Build.VERSION.SDK_INT >= 34) { // the engine on older emulators does not know these languages
            val end = SystemClock.uptimeMillis() + 150_000 // it downloads a voice when first asked for it
            while (missing.isNotEmpty() && SystemClock.uptimeMillis() < end) {
                missing.removeAll { Setup.voiceInstalled(app, it) }
                Thread.sleep(2000)
            }
            Log.i(TAG, "Voices still missing: $missing")
        }
        for (lang in Lang.entries) {
            store.language = lang
            val text = lang.wrap(app).getString(R.string.test_message)
            assertEquals(lang.name, 1, speak(Utterance(text, "This is a test.")).first)
        }
        if (Build.VERSION.SDK_INT >= 34) assertTrue("no voice for $missing", missing.isEmpty())
    }

    /** Needs the location permission to be off. See emulator-test.sh. */
    @Test fun currentLocationByHand() {
        open(MainActivity::class.java)
        tap("Add a place")
        tap("Use my current location")
        find(By.textStartsWith("Weather Voice uses your approximate location"), "the explanation")
        picture("location-why")
        tap("Continue")
        answer("While using the app")
        find(By.text("Current location"), "the new place")
        find(todaysWeather, "its weather")
        click(By.desc("Fix: Allow location all the time"), "the second step")
        find(By.textStartsWith("Weather Voice uses your approximate location"), "the explanation")
        picture("location-always-why")
        tap("Continue")
        tap("Allow all the time")
        picture("location-always")
        device.pressBack()
        find(By.text("Current location"), "home")
        assertTrue(Locator.allowedInBackground(app))
        assertEquals("the place set by emulator-test.sh", 17.4, Store(app).places().single().lat, 0.2)
    }

    /** Needs notifications, exact alarms and unlimited battery to be off. See emulator-test.sh. */
    @Test fun setupButtonsLeadToTheRightPlace() {
        fakeWeather()
        val store = Store(app)
        store.language = Lang.TELUGU
        store.add(Place("p", "Guntur", 16.3, 80.4, rules = usualRules))
        val telugu = Lang.TELUGU.wrap(app)
        fun fix(what: Int) = click(By.desc("${telugu.getString(R.string.fix)}: ${telugu.getString(what)}"), "fix button")
        show(MainActivity::class.java, null, "setup", "Guntur")

        if (Build.VERSION.SDK_INT >= 33) {
            fix(R.string.setup_notifications)
            answer("Allow")
            find(By.text("Guntur"), "home")
            assertTrue(notifications.areNotificationsEnabled())
        }
        if (Build.VERSION.SDK_INT in 31..32) { // later versions grant it by themselves
            fix(R.string.setup_alarms)
            click(By.pkg("com.android.settings").textStartsWith("Allow setting alarms"), "Android's alarm switch")
            picture("setup-alarms")
            device.pressBack()
            find(By.text("Guntur"), "home")
        }
        assertTrue(Scheduler.canBeExact(app))
        fix(R.string.setup_battery)
        find(By.res("android:id/button1"), "allow")
        picture("setup-battery")
        click(By.res("android:id/button1"), "allow")
        find(By.text("Guntur"), "home")
        Thread.sleep(1000)
        assertTrue(app.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(app.packageName))
        val voice = device.findObject(By.desc("${telugu.getString(R.string.fix)}: ${telugu.getString(R.string.setup_voice, Lang.TELUGU.label)}"))
        Log.i(TAG, "Telugu voice asked for: ${voice != null}")
        if (voice != null) {
            voice.click()
            Thread.sleep(3000)
            Log.i(TAG, "Voice button opened ${device.currentPackageName}")
            picture("setup-voice")
        }
    }

    /** Leaves the app waiting for a daily forecast one to two minutes away, in Telugu if that voice is there. */
    @Test fun seedDaily() {
        val store = Store(app)
        if (Build.VERSION.SDK_INT >= 34) store.language = Lang.TELUGU
        store.quietOn = false
        val due = LocalTime.now().plusSeconds(119)
        Log.i(TAG, "Due at %02d:%02d".format(due.hour, due.minute))
        seed(Place("daily", "Hyderabad", 17.38, 78.46, rules = Rules(
            dailyTimes = listOf(due.hour * 60 + due.minute), rain = off, hot = off, wind = off,
        )))
    }

    /**
     * Leaves the app with one alert that real weather always sets off: warmer than -50 degrees. Its forecast
     * is two hours old, so the app wants a new one, but has something to go by without a connection.
     */
    @Test fun seedWarning() {
        Store(app).quietOn = false
        seed(Place("warn", "Hyderabad", 17.38, 78.46, rules = Rules(
            dailyTimes = listOf((LocalTime.now().hour + 12) % 24 * 60), rain = off, wind = off, hot = Limit(true, -50),
        )), ageHours = 2)
    }

    /** Leaves the app waiting for rain in three hours and one to two minutes, of which a place warns three hours ahead. */
    @Test fun seedRain() {
        val store = Store(app)
        if (Build.VERSION.SDK_INT >= 34) store.language = Lang.TELUGU
        store.quietOn = false
        store.withoutDangers()
        val due = (System.currentTimeMillis() / 1000 + 119) / 60 * 60
        Log.i(TAG, "Due at " + Instant.ofEpochSecond(due).atZone(ZoneId.systemDefault()).toLocalTime())
        store.add(Place("place", "Hyderabad", 17.38, 78.46, rules = silentRules.copy(rain = Limit(true, 50))))
        fake(due - 3600, 12, temp = { 25 }, chance = { if (it in 4..6) 80 else 0 }, code = { 3 })
        assertNotNull(Weather.refresh(store, store.place("place")!!))
        app.getSharedPreferences("weather_voice", Context.MODE_PRIVATE).edit().commit()
    }

    /** Leaves the app waiting for heat that starts one to two minutes from now, with an own alert for its start. */
    @Test fun seedMyStart() {
        val store = Store(app)
        if (Build.VERSION.SDK_INT >= 34) store.language = Lang.TELUGU
        store.quietOn = false
        val due = (System.currentTimeMillis() / 1000 + 119) / 60 * 60
        Log.i(TAG, "Due at " + Instant.ofEpochSecond(due).atZone(ZoneId.systemDefault()).toLocalTime())
        val hot = listOf(Condition(Measure.TEMPERATURE, value = 40))
        store.saveAlert(MyAlert("mine", conditions = hot, message = "Switch on the fan", hoursBefore = 0, atStart = true))
        seed(Place("place", "Hyderabad", 17.38, 78.46, rules = silentRules), start = due)
    }

    /** Leaves the app waiting for the reminder at the start of a danger, one to two minutes from now. */
    @Test fun seedRisk() {
        val store = Store(app)
        if (Build.VERSION.SDK_INT >= 34) store.language = Lang.TELUGU
        store.quietOn = false
        val due = (System.currentTimeMillis() / 1000 + 119) / 60 * 60
        Log.i(TAG, "Due at " + Instant.ofEpochSecond(due).atZone(ZoneId.systemDefault()).toLocalTime())
        val heat = Dangers.all.first { it.id == Dangers.HEAT }
        seed(
            Place("place", "Hyderabad", 17.38, 78.46, rules = silentRules), start = due,
            danger = heat.copy(conditions = listOf(Condition(Measure.TEMPERATURE, value = 40)), everyMinutes = 30),
        )
        val reminded = RiskState(due, due + 3 * 3600, due - 1800) // half an hour before
        store.remember("place") { Unit to it.copy(risks = mapOf(heat.id to reminded)) }
        app.getSharedPreferences("weather_voice", Context.MODE_PRIVATE).edit().commit()
    }

    /** Leaves the app with an own alert that real weather always sets off, marked important, on a phone that must be quiet. */
    @Test fun seedMyImportant() {
        val store = Store(app)
        val now = LocalTime.now().let { it.hour * 60 + it.minute }
        store.quietFrom = (now + 1440 - 60) % 1440
        store.quietTo = (now + 60) % 1440
        val always = listOf(Condition(Measure.TEMPERATURE, value = -30))
        store.saveAlert(MyAlert("mine", conditions = always, message = "Switch on the fan", hoursBefore = 0, atStart = true, important = true))
        seed(Place("place", "Hyderabad", 17.38, 78.46, rules = silentRules), ageHours = 2)
        shell("cmd notification allow_dnd ${app.packageName}")
        Thread.sleep(500)
        audio.ringerMode = AudioManager.RINGER_MODE_SILENT
    }

    /** Adds a place that already has a forecast, as on a phone in use, so a slow weather service cannot spoil the test. */
    private fun seed(p: Place, ageHours: Int = 0, start: Long? = null, danger: MyAlert? = null) {
        val store = Store(app)
        store.withoutDangers() // the real weather may well be dangerous
        danger?.let { store.saveAlert(it) }
        store.add(p)
        fakeWeather(start)
        Weather.refresh(store, p)
        store.weather(p.id)!!.let { store.saveWeather(p.id, RawWeather(it.fetchedMs - ageHours * 3600_000L, it.forecast, it.air)) }
        app.getSharedPreferences("weather_voice", Context.MODE_PRIVATE).edit().commit() // to disk before the test ends
    }

    /** So that the first text spoken by the closed app does not wait for a download. */
    @Test fun voiceIsReady() {
        val store = Store(app)
        store.quietOn = false
        if (Build.VERSION.SDK_INT >= 34) {
            store.language = Lang.TELUGU
            waitFor("the Telugu voice", 150) { Setup.voiceInstalled(app, Lang.TELUGU) }
        }
        assertEquals(1, speak(Utterance(store.language.wrap(app).getString(R.string.test_message), "This is a test.")).first)
    }

    private companion object {
        const val TAG = "PhoneTest"
        const val INDIA = 19800L // seconds ahead of UTC
    }
}
