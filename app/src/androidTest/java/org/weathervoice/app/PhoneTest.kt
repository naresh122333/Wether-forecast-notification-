package org.weathervoice.app

import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.core.Limit
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.Rules
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import org.weathervoice.app.ui.MainActivity
import org.weathervoice.app.ui.PlaceActivity
import org.weathervoice.app.ui.SearchActivity
import org.weathervoice.app.ui.SettingsActivity
import java.io.File
import java.time.LocalTime

@RunWith(AndroidJUnit4::class)
class PhoneTest {
    private val app: Context = InstrumentationRegistry.getInstrumentation().targetContext
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val realGet = Weather.get

    @Before fun clean() {
        app.getSharedPreferences("weather_voice", Context.MODE_PRIVATE).edit().clear().commit()
        notifications.cancelAll()
        Store(app).languageChosen = true
    }

    @After fun restore() { Weather.get = realGet }

    /** 43 degrees now, and a thunderstorm in two hours. */
    private fun fakeWeather() {
        val now = System.currentTimeMillis() / 1000 / 3600 * 3600
        val offset = 19800
        val midnight = Math.floorDiv(now + offset, 86400L) * 86400 - offset
        fun hours(f: (Int) -> Any) = (0 until 12).map(f).joinToString(",", "[", "]")
        val forecast = """{"utc_offset_seconds":$offset,"hourly":{"time":${hours { now + it * 3600L }},
            "temperature_2m":${hours { 43 }},"precipitation_probability":${hours { 70 }},"precipitation":${hours { 1 }},
            "weather_code":${hours { if (it == 2) 95 else 2 }},"wind_gusts_10m":${hours { 20 }},"uv_index":${hours { 5 }}},
            "daily":{"time":[$midnight,${midnight + 86400}],"weather_code":[95,61],"temperature_2m_max":[43,38],
            "temperature_2m_min":[29,27],"precipitation_probability_max":[70,60]}}"""
        Weather.get = { if ("air-quality" in it) """{"hourly":{"time":[],"us_aqi":[]}}""" else forecast }
    }

    private fun open(a: Class<*>, extra: String? = null, picture: String, waitFor: String) {
        app.startActivity(Intent(app, a).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK).putExtra(PlaceActivity.ID, extra))
        assertNotNull("$picture shows $waitFor", device.wait(Until.findObject(By.textContains(waitFor)), 15_000))
        device.waitForIdle()
        Thread.sleep(800)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "$picture.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    @Test fun alertsOnceInTheChosenLanguage() {
        fakeWeather()
        val store = Store(app)
        store.language = Lang.TELUGU
        store.add(Place("p", "Guntur", 16.3, 80.4))

        val first = Checker.run(app).speech
        assertEquals(2, first.size) // storm and heat
        assertTrue("the warning comes first", first[0].severe)
        assertTrue(first[0].text.startsWith("హెచ్చరిక. Guntur"))
        assertTrue(first[0].english.startsWith("Warning. Guntur"))
        assertEquals("nothing is repeated", 0, Checker.run(app).speech.size)

        Thread.sleep(1000)
        assertEquals(2, notifications.activeNotifications.count { it.tag?.endsWith(":p") == true })
        device.openNotification()
        Thread.sleep(2000)
        val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(app.getExternalFilesDir(null), "5-notifications.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 90, it) }
        device.pressBack()
    }

    @Test fun screens() {
        fakeWeather()
        val store = Store(app)
        open(MainActivity::class.java, picture = "0-empty", waitFor = "Which place")
        store.add(Place("p", "Guntur", 16.3, 80.4))
        store.add(Place("q", "Home village", 17.1, 81.2))
        open(MainActivity::class.java, picture = "1-home", waitFor = "43")
        open(PlaceActivity::class.java, "p", "2-place", "Daily forecast")
        open(SettingsActivity::class.java, picture = "3-settings", waitFor = "Read alerts aloud")
        store.language = Lang.HINDI
        open(MainActivity::class.java, picture = "4-home-hindi", waitFor = "जगह जोड़ें")
        open(PlaceActivity::class.java, "p", "4-place-hindi", "रोज़ का पूर्वानुमान")
    }

    /** Uses the real service, so it also proves the addresses and field names are right. */
    @Test fun realServiceAnswers() {
        val hit = Weather.search("Hyderabad").first()
        val store = Store(app)
        val p = Place("real", hit.name, hit.lat, hit.lon)
        store.add(p)
        val f = Weather.refresh(store, p)
        assertNotNull(f)
        val nowSec = System.currentTimeMillis() / 1000
        assertTrue(!f!!.hourAt(nowSec)!!.temp.isNaN())
        assertTrue(f.hours.any { !it.aqi.isNaN() })
        assertNotNull(f.days.firstOrNull { it.epochDay == f.localEpochDay(nowSec) })
        open(SearchActivity::class.java, picture = "6-search", waitFor = "Search")
    }

    /** Leaves the app waiting for a daily forecast about two minutes away. See emulator-test.sh. */
    @Test fun seedForSleepTest() {
        val store = Store(app)
        store.quietOn = false
        val due = LocalTime.now().plusMinutes(3)
        val off = Limit(false, 50)
        store.add(Place("sleep", "Hyderabad", 17.38, 78.46, rules = Rules(
            dailyTimes = listOf(due.hour * 60 + due.minute), rain = off, hot = off, wind = off,
        )))
        Scheduler.ensure(app)
        app.getSharedPreferences("weather_voice", Context.MODE_PRIVATE).edit().commit()
    }
}
