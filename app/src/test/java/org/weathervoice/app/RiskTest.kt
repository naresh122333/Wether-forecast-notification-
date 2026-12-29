package org.weathervoice.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*

class RiskTest {
    private val offset = 19800
    private val midnight = 1_749_493_800L
    private fun t(hour: Double) = midnight + (hour * 3600).toLong()
    private fun t(hour: Int) = t(hour.toDouble())
    private val storm = Dangers.all.first { it.id == Dangers.STORM } // three hours before, every hour

    /** Seven days with thunderstorms at the given hours. */
    private fun forecast(vararg stormy: Int) =
        Forecast(offset, List(168) { Hour(t(it), temp = 30.0, code = if (it in stormy) 95 else 1, gust = 5.0, rainMm = 0.0) }, emptyList())

    /** Checks every [step] hours and notes what is said when. */
    private fun run(a: MyAlert, from: Double, to: Double, step: Double, forecast: (Double) -> Forecast, stopAt: Double? = null): List<Pair<Double, RiskWord>> {
        var state: RiskState? = null
        val said = ArrayList<Pair<Double, RiskWord>>()
        var h = from
        while (h <= to + 1e-6) {
            if (stopAt != null && h >= stopAt) state = state?.copy(stopped = true)
            val r = RiskRules.step(a, forecast(h), state, t(h))
            r.word?.let { said += h to it }
            state = r.state
            h += step
        }
        return said
    }

    @Test fun remindsEveryHourFromThreeHoursBeforeUntilItIsOver() {
        assertEquals(
            listOf(
                13.0 to RiskWord.FIRST, 14.0 to RiskWord.AGAIN, 15.0 to RiskWord.AGAIN, 16.0 to RiskWord.AGAIN,
                17.0 to RiskWord.AGAIN, 18.0 to RiskWord.OVER,
            ),
            run(storm, 8.0, 24.0, 0.25, { forecast(16, 17) }),
        )
    }

    @Test fun everyHalfHour() {
        val said = run(storm.copy(everyMinutes = 30, hoursBefore = 1), 8.0, 24.0, 0.25, { forecast(16) })
        assertEquals(listOf(15.0, 15.5, 16.0, 16.5, 17.0), said.map { it.first })
        assertEquals(RiskWord.OVER, said.last().second)
    }

    @Test fun aLateFirstWarningIsNotFollowedAtOnce() {
        // The storm turns up in the forecast at 13:45, for 16:00. 14:00 would be too soon, and 14:30 is no full step.
        val said = run(storm, 13.0, 16.0, 0.25, { h -> if (h < 13.75) forecast() else forecast(16) })
        assertEquals(listOf(13.75 to RiskWord.FIRST, 15.0 to RiskWord.AGAIN, 16.0 to RiskWord.AGAIN), said)
    }

    @Test fun aMissedReminderIsMadeUpFor() {
        val s = RiskState(t(16), t(17), t(13))
        assertEquals("checked at 14:20 instead of 14:00", RiskWord.AGAIN, RiskRules.step(storm, forecast(16), s, t(14.34)).word)
    }

    @Test fun tellsOnceWhenTheDangerIsNoLongerExpected() {
        val said = run(storm, 13.0, 24.0, 0.5, { h -> if (h < 14.5) forecast(16) else forecast() })
        assertEquals(listOf(13.0 to RiskWord.FIRST, 14.0 to RiskWord.AGAIN, 14.5 to RiskWord.GONE), said)
    }

    @Test fun tellsWhenItComesLaterAndWarnsAgainThen() {
        val said = run(storm, 13.0, 22.0, 0.5, { h -> if (h < 14.5) forecast(16) else forecast(21) })
        assertEquals(
            listOf(
                13.0 to RiskWord.FIRST, 14.0 to RiskWord.AGAIN, 14.5 to RiskWord.LATER,
                18.0 to RiskWord.FIRST, 19.0 to RiskWord.AGAIN, 20.0 to RiskWord.AGAIN, 21.0 to RiskWord.AGAIN, 22.0 to RiskWord.OVER,
            ),
            said,
        )
    }

    @Test fun anHourLaterIsTheSameDanger() {
        val said = run(storm, 13.0, 19.0, 0.5, { h -> if (h < 14.5) forecast(16) else forecast(17) })
        assertEquals(1, said.count { it.second == RiskWord.FIRST })
        assertEquals(18.0 to RiskWord.OVER, said.last())
    }

    @Test fun aSmallShiftOutOfReachIsTheSameDangerToo() {
        // At 13:30 the start moves from 16:00 to 17:00, which is more than three hours ahead again.
        val said = run(storm, 13.0, 18.0, 0.5, { h -> if (h < 13.5) forecast(16) else forecast(17) })
        assertEquals(
            listOf(
                13.0 to RiskWord.FIRST, 14.0 to RiskWord.AGAIN, 15.0 to RiskWord.AGAIN, 16.0 to RiskWord.AGAIN,
                17.0 to RiskWord.AGAIN, 18.0 to RiskWord.OVER,
            ),
            said,
        )
    }

    @Test fun activeUntilStoppedOrOver() {
        val s = RiskState(t(16), t(18), t(13))
        assertEquals(t(16), RiskRules.active(storm, forecast(16, 17), s, t(14))!!.start)
        assertNull(RiskRules.active(storm, forecast(16, 17), s.copy(stopped = true), t(14)))
        assertNull(RiskRules.active(storm, forecast(16, 17), null, t(14)))
        assertNull(RiskRules.active(storm, forecast(16, 17), s, t(18)))
    }

    @Test fun stoppedMeansSilentUntilTheNextDanger() {
        val said = run(storm, 13.0, 41.0, 0.5, { forecast(16, 17, 40) }, stopAt = 14.5)
            .takeWhile { it.first < 36 } // the helper keeps stopping, a person stops one event
        assertEquals(listOf(13.0 to RiskWord.FIRST, 14.0 to RiskWord.AGAIN), said)
        assertNull("nothing is left of it afterwards", RiskRules.step(storm, forecast(16, 40), RiskState(t(16), t(17), t(14), true), t(18)).state)
    }

    @Test fun plansTheNextMoment() {
        val f = forecast(16, 17)
        assertEquals(t(13), RiskRules.next(storm, f, null, t(9)))
        assertEquals(t(14), RiskRules.next(storm, f, RiskState(t(16), t(18), t(13)), t(13)))
        assertEquals("too soon after the first", t(15), RiskRules.next(storm, f, RiskState(t(16), t(18), t(13.75)), t(13.75)))
        assertEquals("its end", t(18), RiskRules.next(storm, f, RiskState(t(16), t(18), t(17)), t(17)))
        assertEquals("stopped: only its end", t(18), RiskRules.next(storm, f, RiskState(t(16), t(18), t(13), true), t(13)))
        assertNull(RiskRules.next(storm, forecast(), null, t(9)))
        assertEquals("found by the open app within the three hours", t(14) + 60, RiskRules.next(storm, f, null, t(14)))
    }

    @Test fun alarmsAloneBringEveryReminder() { // on a phone in deep sleep there may be no regular check
        for (every in listOf(30, 60)) {
            val a = storm.copy(everyMinutes = every)
            var state: RiskState? = null
            var now = t(8)
            val said = ArrayList<Pair<Long, RiskWord>>()
            while (true) {
                now = RiskRules.next(a, forecast(16, 17, 40), state, now) ?: break
                val r = RiskRules.step(a, forecast(16, 17, 40), state, now)
                r.word?.let { said += now to it }
                state = r.state
            }
            val first = (t(13)..t(18) step every * 60L).toList()
            val second = (t(37)..t(41) step every * 60L).toList()
            assertEquals(first + second, said.map { it.first })
            assertEquals(2, said.count { it.second == RiskWord.FIRST })
            assertEquals(listOf(t(18), t(41)), said.filter { it.second == RiskWord.OVER }.map { it.first })
        }
    }

    @Test fun oneNotificationForTheSameWeather() {
        val heat = Dangers.all.first { it.id == Dangers.HEAT }
        assertTrue(storm.covers(AlertType.STORM) && storm.covers(AlertType.RAIN))
        assertFalse(storm.covers(AlertType.HOT))
        assertTrue(heat.covers(AlertType.HOT))
        assertFalse(heat.covers(AlertType.COLD))
        assertTrue(Dangers.all.first { it.id == Dangers.COLD }.covers(AlertType.COLD))
        for (t in AlertType.entries) assertTrue("$t", Dangers.all.any { it.covers(t) })
    }

    @Test fun aDifferentSoundIsNotANewAlert() {
        assertTrue(storm.copy(aloud = false, message = "Come in", everyMinutes = 30, important = true).onlySoundsDifferent(storm))
        assertFalse(storm.copy(hoursBefore = 5).onlySoundsDifferent(storm))
        assertFalse(storm.copy(on = false).onlySoundsDifferent(storm))
        assertFalse(storm.copy(placeId = "p").onlySoundsDifferent(storm))
    }

    @Test fun survivesSaving() {
        val a = storm.copy(everyMinutes = 30, aloud = false)
        assertEquals(a, MyAlert.from(JSONObject(a.toJson().toString())))
        val s = RiskState(1, 2, 3, true)
        assertEquals(s, RiskState.decode(s.encode()))
        assertNull(RiskState.decode("damaged"))
        assertNull(RiskState.decode(null))
        val old = Rules.from(JSONObject("""{"rain":{"on":true,"value":30}}"""))
        assertTrue("alerts from before this version are read aloud", old.rain.aloud && old.dailyAloud)
        assertFalse(MyAlert.from(JSONObject("""{"id":"x"}""")).highRisk)
    }

    // --- the outlook

    private fun spans(day: OutlookDay) = day.spans.map { it.from to it.to }

    @Test fun timesDayByDay() {
        val f = forecast(16, 17, 23, 24, 25, 50)
        val days = Outlook.days(listOf(storm), f, t(10), 7)
        assertEquals(7, days.size)
        assertEquals("a range, and one into the night", listOf(t(16) to t(18), t(23) to null), spans(days[0]))
        assertEquals("until two in the morning", listOf(null to t(26)), spans(days[1]))
        assertEquals(listOf(t(50) to t(51)), spans(days[2]))
        assertTrue(days.drop(3).all { it.spans.isEmpty() })
        assertEquals("under way", listOf(null to t(18), t(23) to null), spans(Outlook.days(listOf(storm), f, t(16.5), 1)[0]))
    }

    @Test fun upToMidnightAndNoFurtherThanTheForecast() {
        val f = forecast(22, 23)
        assertEquals(listOf(t(22) to t(24)), spans(Outlook.days(listOf(storm), f, t(10), 2)[0]))
        assertTrue(Outlook.days(listOf(storm), f, t(10), 2)[1].spans.isEmpty())
        assertEquals("three days of forecast", 3, Outlook.days(listOf(storm), f.copy(hours = f.hours.take(72)), t(10), 7).size)
        assertTrue(Outlook.days(listOf(storm), f.copy(hours = emptyList()), t(10), 7).isEmpty())
    }

    @Test fun onlyTheHoursOfTheDayCount() {
        val span = Outlook.days(listOf(storm), forecast(23, 24, 25), t(10), 2)[1].spans.single()
        assertEquals(listOf(t(24), t(25)), span.hours.map { it.time })
    }

    @Test fun allDay() {
        val always = MyAlert("a", conditions = listOf(Condition(Measure.TEMPERATURE, value = 20)))
        assertEquals(listOf<Pair<Long?, Long?>>(null to null), spans(Outlook.days(listOf(always), forecast(), t(10), 2)[1]))
    }

    @Test fun builtInAlertsAreIncludedIfSwitchedOn() {
        val on = Outlook.builtIn(Rules()).map { it.id }
        assertEquals(listOf("RAIN", "HOT", "WIND"), on)
        val rain = Outlook.builtIn(Rules()).first()
        assertTrue("a storm without much rain counts", rain.matches(Hour(0, rainChance = 5.0, code = 95)))
        assertTrue(rain.matches(Hour(0, rainChance = 50.0)))
        assertFalse(rain.matches(Hour(0, rainChance = 49.0, rainMm = 5.0, code = 61)))
    }
}
