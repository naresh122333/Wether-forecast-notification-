package org.weathervoice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*
import kotlin.random.Random

/** What the Listen page says, up to the words. */
class OutlookTest {
    private val offset = 19800
    private val midnight = 1_749_493_800L
    private fun t(hour: Int) = midnight + hour * 3600L
    private val standard = Outlook.builtIn(Rules()) + Dangers.all.filter { it.on }

    private fun forecast(hour: (Int) -> Hour) = Forecast(offset, List(168) { hour(it) }, emptyList())
    private fun calm(h: Int) = Hour(t(h), temp = 28.0, rainChance = 4.0, rainMm = 0.0, code = 1, gust = 10.0, uv = 5.0, humidity = 60.0)
    private fun ids(alerts: List<MyAlert>) = alerts.map { it.id }

    /** Version 1.4 crashed on such a day, and the app with it. */
    @Test fun rainFromTheNightBeforeAndHeatAtNoon() {
        val f = forecast { h ->
            calm(h).copy(rainChance = if (h in 22..28) 90.0 else 4.0, temp = if (h in 36..39) 42.0 else 28.0)
        }
        val day = Outlook.stretches(Outlook.days(standard, f, t(10), 7)[1])
        assertEquals(
            listOf(
                Stretch(null, t(29), false, listOf(Fact(Measure.RAIN_CHANCE, true, 90))),
                Stretch(t(36), t(40), false, listOf(Fact(Measure.TEMPERATURE, true, 42))),
            ),
            day,
        )
    }

    @Test fun dangersFirstAndNothingTwice() {
        val f = forecast { h -> calm(h).copy(code = if (h in 16..17) 95 else 1, rainChance = if (h in 16..17) 80.0 else 4.0) }
        assertEquals(
            listOf(
                Stretch(t(16), t(18), true, listOf(Fact(Measure.WEATHER, true, 95))),
                Stretch(t(16), t(18), false, listOf(Fact(Measure.RAIN_CHANCE, true, 80))),
            ),
            Outlook.stretches(Outlook.days(standard, f, t(10), 1)[0]),
        )
    }

    private fun missing(alerts: List<MyAlert>, f: Forecast, count: Int) = Outlook.missing(alerts, Outlook.days(alerts, f, t(10), count), f, t(10))

    @Test fun whatDoesNotComeIsNamed() {
        // Calm all week. "Thunderstorm" and the like go without saying if there is no rain at all.
        assertEquals(listOf("RAIN", "HOT", "WIND"), ids(missing(standard, forecast(::calm), 7).none))
        // Rain is likely, but no storm and not much of it.
        val rainy = forecast { calm(it).copy(rainChance = 98.0) }
        assertEquals(listOf("HOT", "WIND", Dangers.STORM, Dangers.RAIN), ids(missing(standard, rainy, 1).none))
        // Heat on the third day counts for the week, not for today.
        val hot = forecast { h -> calm(h).copy(temp = if (h in 60..63) 42.0 else 28.0) }
        assertEquals(listOf("RAIN", "HOT", "WIND"), ids(missing(standard, hot, 1).none))
        assertEquals(listOf("RAIN", "WIND", Dangers.HEAT), ids(missing(standard, hot, 7).none))
        // An alert the user made is always named.
        val own = MyAlert("own", conditions = listOf(Condition(Measure.TEMPERATURE, value = 41), Condition(Measure.GUST)))
        assertEquals(listOf("HOT", "own"), ids(missing(Outlook.builtIn(Rules(rain = Limit(false, 50), wind = Limit(false, 50))) + own, forecast(::calm), 7).none))
    }

    @Test fun noReadingsIsNotNothing() {
        val alerts = Outlook.builtIn(Rules(aqi = Limit(true, 200)))
        val m = missing(alerts, forecast(::calm), 7)
        assertEquals(listOf("RAIN", "HOT", "WIND"), ids(m.none))
        assertEquals("air quality was not downloaded", listOf("AQI"), ids(m.unknown))
        assertEquals("nothing at all is known", ids(alerts), ids(missing(alerts, forecast(::calm).copy(hours = emptyList()), 7).unknown))
        // Readings for the first days only, as for air quality: known for today.
        val some = forecast { h -> calm(h).copy(aqi = if (h < 48) 50.0 else Double.NaN) }
        assertTrue(missing(alerts, some, 1).unknown.isEmpty())
    }

    @Test fun quietDaysInARow() {
        val f = forecast { h -> calm(h).copy(temp = if (h / 24 in listOf(0, 3) && h % 24 == 12) 42.0 else 28.0) }
        assertEquals(listOf(1, 2, 1, 3), Outlook.inRows(Outlook.days(standard, f, t(10), 7)).map { it.size })
    }

    /** Weather of every kind that lasts for hours or days, with gaps in the readings, looked at at any time. */
    @Test fun anyForecast() {
        val everything = Outlook.builtIn(Rules(cold = Limit(true, 22), uv = Limit(true, 6), aqi = Limit(true, 100))) + Dangers.all +
            MyAlert("a", conditions = listOf(Condition(Measure.HUMIDITY), Condition(Measure.RAIN_CHANCE)), all = false) +
            MyAlert("b", conditions = listOf(Condition(Measure.WEATHER, skies = setOf(Sky.RAIN, Sky.CLEAR)), Condition(Measure.TEMPERATURE, above = false, value = 25)))
        var mixedDays = 0
        for (seed in 1..1500) {
            val r = Random(seed)
            fun series(low: Double, high: Double): List<Double> {
                val out = ArrayList<Double>()
                while (out.size < 168) { val v = if (r.nextInt(12) == 0) Double.NaN else r.nextDouble(low, high); repeat(r.nextInt(1, 30)) { out += v } }
                return out
            }
            val temp = series(0.0, 50.0); val chance = series(0.0, 100.0); val mm = series(0.0, 30.0); val gust = series(0.0, 100.0)
            val uv = series(0.0, 13.0); val aqi = series(0.0, 400.0); val humidity = series(20.0, 100.0); val code = series(-1.0, 99.0)
            val f = forecast { h -> Hour(t(h), temp[h], chance[h], mm[h], code[h].takeUnless { it.isNaN() }?.toInt() ?: -1, gust[h], uv[h], aqi[h], humidity[h]) }
            val now = t(r.nextInt(0, 100)) + r.nextInt(3600)
            val alerts = everything.filter { r.nextInt(3) > 0 }
            for (count in listOf(1, 7)) {
                val days = Outlook.days(alerts, f, now, count)
                val coming = days.flatMap { d -> d.spans.map { it.alert } }.toSet()
                for (d in days) {
                    val stretches = Outlook.stretches(d)
                    val begin = d.epochDay * 86400 - offset
                    assertEquals("seed $seed", d.spans.isEmpty(), stretches.isEmpty())
                    assertEquals("seed $seed: in order", stretches.map { it.from ?: 0L }.sorted(), stretches.map { it.from ?: 0L })
                    for (s in stretches) {
                        assertTrue("seed $seed: something to say", s.facts.isNotEmpty())
                        assertTrue("seed $seed: within the day", (s.from ?: begin) in begin..begin + 86400 && (s.to ?: begin) in begin..begin + 86400)
                        assertTrue("seed $seed: forwards", s.from == null || s.to == null || s.from!! < s.to!!)
                        assertTrue("seed $seed: not over yet", s.to == null || s.to!! > now)
                    }
                    if (stretches.any { it.from == null } && stretches.any { it.from != null }) mixedDays++
                }
                val m = Outlook.missing(alerts, days, f, now)
                assertTrue("seed $seed: not both", (m.none + m.unknown).none { it in coming } && m.none.none { it in m.unknown })
                val left = alerts - coming - m.none.toSet() - m.unknown.toSet()
                assertTrue("seed $seed: only ready-made dangers may go without saying: ${ids(left)}", left.all { Dangers.isReadyMade(it.id) })
                assertEquals("seed $seed: every day once", days, Outlook.inRows(days).flatten())
            }
        }
        assertTrue("the days that crashed version 1.4 are among them: $mixedDays", mixedDays > 1000)
    }
}
