package org.weathervoice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*
import kotlin.random.Random

/**
 * A closed app on a phone that lets no regular check through, so that only the planned moments wake it: every alert must still
 * come as many hours before as the user has set.
 */
class OnTimeTest {
    private val midnight = 1_749_493_800L
    private fun t(hour: Int) = midnight + hour * 3600L
    private fun calm(h: Int) = Hour(t(h), temp = 28.0, rainChance = 4.0, rainMm = 0.0, code = 1, gust = 10.0, uv = 5.0, aqi = 60.0)
    private fun forecast(hours: Int = 168, hour: (Int) -> Hour) = Forecast(19800, List(hours) { hour(it) }, emptyList())

    /** What is told, and when, until the end of the forecast. */
    private fun live(f: Forecast, r: Rules, from: Long): List<Pair<Long, Found>> {
        val out = ArrayList<Pair<Long, Found>>()
        var told = Ledger()
        var now = from
        var wakeUps = 0
        while (true) {
            for (x in AlertRules.find(f, r, now)) if (told.isNew(x, now)) { told = told.after(x, now); out += now to x }
            now = AlertRules.next(f, r, Ledger.decode(told.encode()), now)?.also { assertTrue("forwards", it > now) } ?: return out
            assertTrue("does not keep the phone awake", ++wakeUps < 300)
        }
    }

    private fun hoursAndTypes(told: List<Pair<Long, Found>>) = told.map { (at, x) -> (at - midnight) / 3600.0 to x.alert.type }

    @Test fun threeHoursBefore() {
        val rain = forecast { h -> calm(h).copy(rainChance = if (h in 15..17) 80.0 else 4.0) }
        assertEquals(listOf(12.0 to AlertType.RAIN), hoursAndTypes(live(rain, Rules(), t(6))))
        assertEquals("and once more, because it still rains after six hours", listOf(10.0, 16.0).map { it to AlertType.RAIN }, hoursAndTypes(live(rain, Rules(leadHours = 5), t(6))))
        val heat = forecast { h -> calm(h).copy(temp = if (h % 24 in 12..16) 42.0 else 30.0) }
        assertEquals("every day", List(7) { 9.0 + 24 * it to AlertType.HOT }, hoursAndTypes(live(heat, Rules(), t(0))))
    }

    @Test fun nearerWeatherIsToldAtOnce() {
        val rain = forecast { h -> calm(h).copy(rainChance = if (h in 15..17) 80.0 else 4.0) }
        assertEquals("two hours before", t(13) + 60, AlertRules.next(rain, Rules(), Ledger(), t(13)))
        assertEquals("while it rains", t(16) + 60, AlertRules.next(rain, Rules(), Ledger(), t(16)))
        assertNull("over", AlertRules.next(rain, Rules(), Ledger(), t(18)))
    }

    @Test fun everyShowerIsTold() {
        val showers = forecast { h -> calm(h).copy(rainChance = if (h in listOf(10, 14, 15, 19)) 80.0 else 4.0) }
        assertEquals(listOf(7.0, 11.0, 16.0).map { it to AlertType.RAIN }, hoursAndTypes(live(showers, Rules(), t(0))))
        // Two of them within the hours ahead are still two.
        assertEquals(listOf(2.0, 6.0, 8.0, 11.0, 12.0, 17.0).map { it to AlertType.RAIN }, hoursAndTypes(live(showers, Rules(leadHours = 8), t(0))))
        // A dry hour in between is no other shower.
        val pauses = forecast { h -> calm(h).copy(rainChance = if (h in listOf(10, 12)) 80.0 else 4.0) }
        assertEquals(listOf(7.0 to AlertType.RAIN), hoursAndTypes(live(pauses, Rules(), t(0))))
        // Rain that goes on is told again after six hours.
        val long = forecast { h -> calm(h).copy(rainChance = if (h in 10..23) 80.0 else 4.0) }
        assertEquals(listOf(7.0, 13.0, 19.0).map { it to AlertType.RAIN }, hoursAndTypes(live(long, Rules(), t(0))))
    }

    @Test fun likelyRainAndStormsAreToldBeforeTheyStart() {
        val rules = Rules(rain = Limit(true, 1), rainVoiceAt = 70)
        // Slight all day, likely at 14 and at 19.
        val f = forecast(24) { h -> calm(h).copy(rainChance = if (h == 14 || h == 19) 80.0 else 10.0) }
        val likely = live(f, rules, t(6)).filter { it.second.level == Level.LIKELY }
        assertEquals(listOf(11.0, 16.0).map { it to AlertType.RAIN }, hoursAndTypes(likely))
        // Rain from 12 on with a storm at 16: first the rain, then the storm, and nothing about the rain that is left.
        val storm = forecast(24) { h -> calm(h).copy(rainChance = if (h in 12..18) 60.0 else 4.0, code = if (h == 16) 95 else 1) }
        assertEquals(listOf(9.0 to AlertType.RAIN, 13.0 to AlertType.STORM), hoursAndTypes(live(storm, Rules(), t(6))))
    }

    /** Whatever the weather: each stretch of it is told exactly so many hours before, and planned moments miss nothing. */
    @Test fun anyWeather() {
        var told = 0
        for (seed in 1..400) {
            val r = Random(seed)
            fun series(low: Double, high: Double): List<Double> {
                val out = ArrayList<Double>()
                while (out.size < 96) { val v = if (r.nextInt(12) == 0) Double.NaN else r.nextDouble(low, high); repeat(r.nextInt(1, 14)) { out += v } }
                return out
            }
            val temp = series(0.0, 50.0); val chance = series(0.0, 100.0); val mm = series(0.0, 24.0); val gust = series(0.0, 100.0)
            val uv = series(0.0, 13.0); val aqi = series(0.0, 400.0); val code = series(-1.0, 99.0)
            val f = forecast(96) { h -> Hour(t(h), temp[h], chance[h], mm[h], code[h].takeUnless { it.isNaN() }?.toInt() ?: -1, gust[h], uv[h], aqi[h]) }
            fun limit(low: Int, high: Int) = Limit(r.nextInt(4) > 0, r.nextInt(low, high))
            val rules = Rules(
                leadHours = r.nextInt(1, 13), rain = limit(1, 100), hot = limit(15, 50), cold = limit(0, 25), wind = limit(10, 90), uv = limit(1, 12),
                aqi = limit(50, 350), rainVoiceAt = r.nextInt(1, 101),
            )
            val from = t(r.nextInt(0, 24)) + r.nextInt(3600)
            val log = live(f, rules, from)
            told += log.size

            // The same as looking every quarter of an hour would find, only without the delay.
            val looking = ArrayList<Pair<Long, Found>>(); var l = Ledger()
            for (now in from..t(96) step 900) for (x in AlertRules.find(f, rules, now)) if (l.isNew(x, now)) { l = l.after(x, now); looking += now to x }
            assertTrue("seed $seed: tells as much as looking", log.map { it.second.whole }.containsAll(looking.map { it.second.whole }))
            for ((at, x) in looking) assertTrue("seed $seed: nor later", log.any { (planned, y) -> y.alert.type == x.alert.type && y.worst == x.worst && planned <= at })

            // Each stretch of heat, cold, wind, sun and bad air, told once in time.
            for ((type, limit, value) in listOf(
                Triple(AlertType.HOT, rules.hot, { h: Hour -> h.temp }), Triple(AlertType.WIND, rules.wind, { h: Hour -> h.gust }),
                Triple(AlertType.UV, rules.uv, { h: Hour -> h.uv }), Triple(AlertType.AQI, rules.aqi, { h: Hour -> h.aqi }),
            )) {
                val mine = log.filter { it.second.alert.type == type }
                if (!limit.on) { assertTrue(mine.isEmpty()); continue }
                for (run in f.hours.runs { value(it) >= limit.value }) {
                    if (run.last().time + 3600 <= from) continue
                    val due = maxOf(from, run.first().time - rules.leadHours * 3600L)
                    assertTrue("seed $seed: $type of ${(run.first().time - midnight) / 3600} at ${(due - midnight) / 3600.0}", mine.any { (at, x) ->
                        at == due && x.whole.start == run.first().time
                    })
                }
            }
            val rainy = f.hours.runs { rules.rain.on && (it.rainChance >= rules.rain.value || it.rainMm >= 20 || it.code >= 95) }.filter { it.last().time + 3600 > from }
            for (run in rainy) {
                val due = maxOf(from, run.first().time - rules.leadHours * 3600L)
                assertTrue("seed $seed: rain of ${(run.first().time - midnight) / 3600}", log.any { (at, x) ->
                    x.alert.type in listOf(AlertType.RAIN, AlertType.STORM) && at == due && x.whole.start == run.first().time
                })
            }
        }
        assertTrue("$told", told > 3000)
    }

    @Test fun nothingSwitchedOnPlansNothing() {
        val off = Limit(false, 1)
        val f = forecast { calm(it).copy(rainChance = 90.0, temp = 45.0) }
        assertNull(AlertRules.next(f, Rules(rain = off, hot = off, wind = off), Ledger(), t(0)))
        assertFalse(AlertRules.next(f, Rules(), Ledger(), t(0)) == null)
    }
}
