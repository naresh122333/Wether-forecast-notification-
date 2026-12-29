package org.weathervoice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*
import org.json.JSONObject
import java.time.ZoneId
import java.time.ZonedDateTime

class CoreTest {
    private val now = 1_750_000_000L / 3600 * 3600
    private fun forecast(vararg h: Hour) = Forecast(19800, h.toList(), emptyList())
    private fun hour(inHours: Int, temp: Double = 30.0, chance: Double = 0.0, mm: Double = 0.0, code: Int = 1, gust: Double = 5.0) =
        Hour(now + inHours * 3600L, temp, chance, mm, code, gust)

    @Test fun calmWeatherIsSilent() = assertTrue(AlertRules.evaluate(forecast(hour(0), hour(1)), Rules(), now).isEmpty())

    @Test fun rainOnlyInsideTheWarningWindow() {
        val a = AlertRules.evaluate(forecast(hour(0), hour(2, chance = 60.0), hour(3, chance = 90.0)), Rules(), now).single()
        assertEquals(Alert(AlertType.RAIN, 90.0, now + 7200, false), a)
        assertTrue(AlertRules.evaluate(forecast(hour(4, chance = 90.0)), Rules(), now).isEmpty())
    }

    @Test fun stormReplacesRainAndIsSevere() {
        val a = AlertRules.evaluate(forecast(hour(1, chance = 90.0), hour(2, code = 95)), Rules(), now).single()
        assertEquals(AlertType.STORM, a.type)
        assertTrue(a.severe)
    }

    @Test fun veryHeavyRainIsSevere() =
        assertTrue(AlertRules.evaluate(forecast(hour(1, mm = 25.0)), Rules(), now).single().severe)

    @Test fun limitsReportThePeakAndWhenItStarts() {
        val a = AlertRules.evaluate(forecast(hour(0), hour(1, temp = 41.0), hour(2, temp = 44.0)), Rules(), now).single()
        assertEquals(Alert(AlertType.HOT, 44.0, now + 3600, false), a)
    }

    @Test fun coldUsesTheLowest() {
        val a = AlertRules.evaluate(forecast(hour(0, temp = 9.0), hour(1, temp = 4.0)), Rules(cold = Limit(true, 10)), now).single()
        assertEquals(4.0, a.value, 0.0)
    }

    @Test fun missingReadingsNeverAlert() {
        val all = Rules(cold = Limit(true, 10), uv = Limit(true, 1), aqi = Limit(true, 50))
        assertTrue(AlertRules.evaluate(forecast(Hour(now)), all, now).isEmpty())
    }

    @Test fun switchedOffAlertsStayOff() {
        val off = Rules(rain = Limit(false, 10), hot = Limit(false, 10), wind = Limit(false, 10))
        assertTrue(AlertRules.evaluate(forecast(hour(0, 50.0, 100.0, 50.0, 99, 120.0)), off, now).isEmpty())
    }

    @Test fun ledgerStopsRepeatsButLetsWorseningThrough() {
        val l = Ledger()
        val rain = Alert(AlertType.RAIN, 60.0, now, false)
        assertTrue(l.shouldSend(rain, now))
        l.record(rain, now)
        val saved = Ledger.decode(l.encode())
        assertFalse(saved.shouldSend(rain, now + 1800))
        assertTrue(saved.shouldSend(rain.copy(severe = true), now + 1800))
        assertTrue(saved.shouldSend(rain, now + 7 * 3600))
    }

    @Test fun rainAfterAnAnnouncedStormIsNotNews() {
        val l = Ledger()
        l.record(Alert(AlertType.STORM, 80.0, now, true), now)
        assertFalse(l.shouldSend(Alert(AlertType.RAIN, 80.0, now, false), now + 3600))
    }

    @Test fun damagedLedgerIsIgnored() = assertEquals("", Ledger.decode("x;RAIN,a,b;;HOT").encode())

    private val india = ZoneId.of("Asia/Kolkata")
    private fun ms(day: Int, h: Int, m: Int = 0) = ZonedDateTime.of(2025, 6, day, h, m, 0, 0, india).toInstant().toEpochMilli()

    @Test fun nextDailyTime() {
        assertEquals(ms(10, 19), DailySchedule.next(listOf(420, 1140), ms(10, 7), india))
        assertEquals(ms(11, 7), DailySchedule.next(listOf(420, 1140), ms(10, 20), india))
        assertNull(DailySchedule.next(emptyList(), ms(10, 7), india))
    }

    @Test fun dailyIsDueOnceAndNotWhenVeryLate() {
        val t = listOf(420)
        assertTrue(DailySchedule.isDue(t, ms(10, 6, 40), ms(10, 7), india))
        assertFalse(DailySchedule.isDue(t, ms(10, 7), ms(10, 7, 30), india))
        assertTrue(DailySchedule.isDue(t, ms(9, 8), ms(10, 9), india))
        assertFalse(DailySchedule.isDue(t, ms(9, 8), ms(10, 11), india))
        assertTrue("clock set back a day", DailySchedule.isDue(t, ms(11, 6), ms(10, 7) + 900, india))
        assertFalse("clock set back a day", DailySchedule.isDue(t, ms(11, 6), ms(10, 8), india))
        assertTrue("just after midnight", DailySchedule.isDue(listOf(1439), ms(9, 23), ms(10, 0, 5), india))
    }

    @Test fun quietHoursAcrossMidnight() {
        assertTrue(QuietHours.contains(1320, 360, 1380))
        assertTrue(QuietHours.contains(1320, 360, 0))
        assertFalse(QuietHours.contains(1320, 360, 360))
        assertTrue(QuietHours.contains(60, 120, 60))
        assertFalse(QuietHours.contains(60, 60, 60))
    }

    @Test fun speechRules() {
        fun gate(severe: Boolean = false, call: Boolean = false, quiet: Boolean = false, silent: Boolean = false, respect: Boolean = true, override: Boolean = true) =
            SpeechGate.decide(severe, call, quiet, silent, respect, override)
        assertEquals(Gate.SPEAK, gate())
        assertEquals(Gate.MUTE, gate(quiet = true))
        assertEquals(Gate.MUTE, gate(silent = true))
        assertEquals(Gate.SPEAK, gate(silent = true, respect = false))
        assertEquals(Gate.SPEAK_LOUD, gate(severe = true, quiet = true, silent = true))
        assertEquals(Gate.MUTE, gate(severe = true, quiet = true, override = false))
        assertEquals("a call beats a severe alert", Gate.HOLD, gate(severe = true, call = true))
    }

    @Test fun parsesForecastWithGapsAndAirQuality() {
        // 2025-06-10 00:00 in India, as the service sends it.
        val midnight = 1749493800L
        val f = OpenMeteo.parseForecast(
            """{"utc_offset_seconds":19800,"hourly":{"time":[$midnight,${midnight + 3600}],"temperature_2m":[27.4,null],
            "precipitation_probability":[10,20],"precipitation":[0,1.5],"weather_code":[3,61],"wind_gusts_10m":[12,14],"uv_index":[0,0]},
            "daily":{"time":[$midnight],"weather_code":[61],"temperature_2m_max":[36.1],"temperature_2m_min":[26.2],"precipitation_probability_max":[80]}}""",
            """{"hourly":{"time":[$midnight],"us_aqi":[152]}}""",
        )
        assertEquals(27.4, f.hours[0].temp, 0.0)
        assertTrue(f.hours[1].temp.isNaN())
        assertEquals(152.0, f.hours[0].aqi, 0.0)
        assertTrue(f.hours[1].aqi.isNaN())
        assertEquals(java.time.LocalDate.of(2025, 6, 10).toEpochDay(), f.days[0].epochDay)
        assertEquals(f.days[0].epochDay, f.localEpochDay(midnight + 100))
        assertEquals(1, f.localHour(midnight + 3700))
    }

    @Test fun nextHoursInSteps() {
        val gap = Double.NaN
        val f = forecast(
            hour(0, code = 95), hour(1, temp = 31.0, chance = 10.0), hour(2, code = 63, chance = 80.0), hour(3, chance = gap),
            hour(4, temp = gap), hour(5, temp = 28.0, chance = gap),
        )
        val first = Step(now + 3600, 31.0, 63, 80.0) // begins with the next full hour and has the worst of three
        assertEquals(listOf(first, Step(now + 5 * 3600, 28.0, 1, gap)), f.steps(now + 60, 5, 3))
        assertEquals(listOf(first), f.steps(now + 60, 1, 3))
        assertTrue(f.steps(now + 6 * 3600, 5, 3).isEmpty())
    }

    @Test fun parsesSearch() {
        assertTrue(OpenMeteo.parseSearch("""{"generationtime_ms":0.5}""").isEmpty())
        val r = OpenMeteo.parseSearch("""{"results":[{"name":"Guntur","admin1":"Andhra Pradesh","country":"India","latitude":16.3,"longitude":80.4}]}""")
        assertEquals("Andhra Pradesh, India", r.single().region)
        assertTrue(OpenMeteo.searchUrl(" New Delhi&x=1", "te").endsWith("&language=te&name=New+Delhi%26x%3D1"))
    }

    @Test fun placeSurvivesSaving() {
        val p = Place("a", "Home", 17.4, 78.5, rules = Rules(dailyTimes = listOf(1, 2), aqi = Limit(true, 300)))
        assertEquals(p, Place.from(JSONObject(p.toJson().toString())))
        assertFalse(Place.from(JSONObject(Place("b", "", Double.NaN, Double.NaN, true).toJson().toString())).hasPosition)
    }
}
