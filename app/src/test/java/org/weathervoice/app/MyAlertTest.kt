package org.weathervoice.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*

class MyAlertTest {
    private val offset = 19800
    /** Midnight in India. Hours count from here. */
    private val midnight = 1_749_493_800L
    private fun t(hour: Double) = midnight + (hour * 3600).toLong()
    private fun t(hour: Int) = t(hour.toDouble())

    private val rain = Condition(Measure.WEATHER, skies = setOf(Sky.RAIN))
    private val windy = Condition(Measure.GUST, value = 40)

    /** Three days, dry and calm except for the given hours. */
    private fun forecast(rainy: Set<Int> = emptySet(), windy: Set<Int> = emptySet()) = Forecast(
        offset,
        List(72) { Hour(t(it), temp = 20.0 + it % 24, code = if (it in rainy) 63 else 1, gust = if (it in windy) 55.0 else 5.0) },
        emptyList(),
    )

    private fun alert(vararg c: Condition) = MyAlert("a", conditions = c.toList(), hoursBefore = 0)

    @Test fun allMeansTheSameHourAndAnyMeansEither() {
        val f = forecast(rainy = setOf(10, 11), windy = setOf(11, 20))
        assertEquals(listOf(t(11)), MyAlertRules.events(alert(rain, windy), f, t(0)).map { it.start })
        assertEquals(listOf(t(10), t(20)), MyAlertRules.events(alert(rain, windy).copy(all = false), f, t(0)).map { it.start })
    }

    @Test fun twoLimitsMakeARange() {
        val a = alert(Condition(Measure.TEMPERATURE, true, 25), Condition(Measure.TEMPERATURE, false, 28))
        val e = MyAlertRules.events(a, forecast(), t(0)).first()
        assertEquals(t(5) to t(9), e.start to e.end)
    }

    @Test fun typesOfWeather() {
        assertTrue("a thunderstorm brings rain", Sky.RAIN.covers(95))
        assertFalse(Sky.STORM.covers(63))
        assertFalse("drizzle is its own type", Sky.RAIN.covers(53))
        for (s in Sky.entries) assertTrue("$s", s.covers(s.code))
        assertTrue("unknown weather is no type", Sky.entries.none { it.covers(-1) })
    }

    @Test fun missingReadingsNeverMatch() {
        val nothing = Hour(t(0))
        for (m in Measure.entries) for (above in listOf(true, false)) {
            assertFalse("$m $above", Condition(m, above, 0, Sky.entries.toSet()).holds(nothing))
        }
        assertFalse("nor does an alert without conditions", alert().matches(nothing))
    }

    @Test fun aSingleDryHourIsAPauseAndTwoAreAnEnd() {
        val events = MyAlertRules.events(alert(rain), forecast(rainy = setOf(10, 12, 15)), t(0))
        assertEquals(listOf(t(10) to t(13), t(15) to t(16)), events.map { it.start to it.end })
        assertEquals("the first is over", 1, MyAlertRules.events(alert(rain), forecast(rainy = setOf(10, 12, 15)), t(13)).size)
    }

    private fun due(a: MyAlert, f: Forecast, told: Told, hour: Double) = MyAlertRules.due(a, f, told, t(hour), (hour * 60).toInt() % 1440)

    @Test fun beforeItStartsOnceAndAgainOnlyForAnotherEvent() {
        val a = alert(rain).copy(hoursBefore = 2)
        val f = forecast(rainy = setOf(10, 11, 16))
        assertNull(due(a, f, Told(), 7.9))
        val d = due(a, f, Told(), 8.0)!!
        assertEquals(Moment.BEFORE to t(10), d.moment to d.event.start)
        val told = Told().after(d, 0)
        assertNull(due(a, f, told, 8.5))
        assertNull("an hour later is the same rain", due(a, forecast(rainy = setOf(11, 12)), told, 9.0))
        assertNull("it has started", due(a, f, told, 10.0))
        assertEquals("the evening rain is new", t(16), due(a, f, told, 14.0)!!.event.start)
    }

    @Test fun startAndThenEnd() {
        val a = alert(rain).copy(atStart = true, atEnd = true)
        val f = forecast(rainy = setOf(10, 11, 12))
        assertNull(due(a, f, Told(), 9.9))
        var told = Told()
        due(a, f, told, 10.0)!!.let { assertEquals(Moment.START, it.moment); told = told.after(it, 0) }
        assertNull(due(a, f, told, 11.5))
        due(a, f, told, 12.0)!!.let { assertEquals(Moment.END, it.moment); told = told.after(it, 0) }
        assertNull(due(a, f, told, 12.5))
        assertEquals("it lasts two hours longer after all", Moment.END, due(a, forecast(rainy = (10..14).toSet()), told, 14.0)!!.moment)
    }

    @Test fun noEndIsAnnouncedBeyondTheForecast() {
        val a = alert(rain).copy(atEnd = true)
        assertNull(due(a, forecast(rainy = (60..71).toSet()), Told(), 71.5))
    }

    @Test fun theEveningBefore() {
        val a = alert(rain).copy(eveningBefore = true, eveningAt = 20 * 60)
        val f = forecast(rainy = setOf(22, 30))
        assertNull(due(a, f, Told(), 19.9))
        val d = due(a, f, Told(), 20.0)!!
        assertEquals("tomorrow's rain, not tonight's", Moment.EVENING to t(30), d.moment to d.event.start)
        val told = Told().after(d, f.localEpochDay(t(20)))
        assertNull(due(a, f, told, 21.0))
        assertNull("nothing tomorrow", due(a, f, told, 44.0))
        assertEquals("but the next evening counts anew", t(50), due(a, forecast(rainy = setOf(50)), told, 44.0)!!.event.start)
    }

    @Test fun plansTheNextMoment() {
        val f = forecast(rainy = setOf(10, 11, 12))
        val a = alert(rain).copy(hoursBefore = 3, atStart = true, atEnd = true)
        var told = Told()
        fun next(h: Int) = MyAlertRules.next(a, f, told, t(h), h * 60)
        fun tell(h: Int, m: Moment) = due(a, f, told, h.toDouble())!!.let { assertEquals(m, it.moment); told = told.after(it, 0) }
        assertEquals(t(7), next(0))
        assertEquals("due now", t(7) + 60, next(7))
        tell(7, Moment.BEFORE)
        assertEquals(t(10), next(7))
        tell(10, Moment.START)
        assertEquals(t(12), next(10))
        tell(12, Moment.END)
        assertNull(next(12))
        assertNull(MyAlertRules.next(alert(rain), f, Told(), t(0), 0))
    }

    /** Made when the rain is near or already falling: not to wait for the next rain. */
    @Test fun whatIsFoundLateIsToldAtOnce() {
        val f = forecast(rainy = setOf(10, 11, 12))
        val a = alert(rain).copy(hoursBefore = 3)
        assertEquals("an hour before instead of three", t(9) + 60, MyAlertRules.next(a, f, Told(), t(9), 9 * 60))
        assertEquals(Moment.BEFORE, due(a, f, Told(), 9.0)!!.moment)
        val late = due(a, f, Told(), 11.0)!!
        assertEquals(Moment.START, late.moment)
        assertNull("only once", due(a, f, Told().after(late, 0), 11.5))
        assertNull("only the end was asked for", due(alert(rain).copy(atEnd = true), f, Told(), 11.0))
    }

    @Test fun survivesSaving() {
        val a = MyAlert(
            "x", false, "place", listOf(rain, Condition(Measure.HUMIDITY, false, 45)), false, "Take \"it\" in, కపడం",
            5, true, true, true, 1111, true,
        )
        assertEquals(a, MyAlert.from(JSONObject(a.toJson().toString())))
        assertNull(MyAlert.from(JSONObject(MyAlert("y").toJson().toString())).placeId)
        val told = Told(1, 2, 3, 4)
        assertEquals(told, Told.decode(told.encode()))
        assertEquals(Told(), Told.decode("damaged"))
        assertNull("a measure this version does not know", Condition.from(JSONObject("""{"measure":"POLLEN"}""")))
    }
}
