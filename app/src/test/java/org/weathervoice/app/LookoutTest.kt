package org.weathervoice.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*
import java.time.ZoneId
import kotlin.random.Random

/** The limits of a place, dangers and own alerts together, the way the closed app and the screens use them. */
class LookoutTest {
    private val india = ZoneId.of("Asia/Kolkata")
    private val midnight = 1_749_493_800L
    private fun t(hour: Int) = midnight + hour * 3600L
    private fun forecast(hours: Int = 72, hour: (Int) -> Hour) = Forecast(19800, List(hours) { hour(it) }, emptyList())
    private fun calm(h: Int) = Hour(t(h), temp = 28.0, humidity = 50.0, rainChance = 4.0, rainMm = 0.0, code = 1, gust = 10.0, uv = 5.0, aqi = 60.0)
    private val hot = forecast { h -> calm(h).copy(temp = if (h in 12..15) 46.0 else 30.0) }

    private fun danger(id: String, limit: Int = 45) =
        Dangers.all.first { it.id == id }.copy(conditions = listOf(Condition(Measure.TEMPERATURE, value = limit)), everyMinutes = 60)
    private val fan = MyAlert("fan", conditions = listOf(Condition(Measure.TEMPERATURE, value = 40)), message = "Switch on the fan", hoursBefore = 3)

    private fun News.short(): String = when (this) {
        is News.OfDanger -> "${danger.id} ${step.word}"
        is News.OfMine -> "${alert.id} ${due.moment}"
        is News.OfLimit -> "${found.alert.type}"
    }

    private fun Lookout.week(f: Forecast, from: Long, m: Memory = Memory()) =
        ahead(f, m, from, india).filter { it.second.isNotEmpty() }.map { (at, news) -> (at - midnight) / 3600.0 to news.joinToString { it.short() } }.toList()

    @Test fun oneNotificationForTheSameWeather() {
        assertEquals(listOf(9.0 to "HOT"), Lookout(Rules(), emptyList(), emptyList()).week(hot, t(0)))
        // The danger keeps speaking, so the limit has nothing to add, not even after a while.
        assertEquals(
            listOf(9.0 to "FIRST", 10.0 to "AGAIN", 11.0 to "AGAIN", 12.0 to "AGAIN", 13.0 to "AGAIN", 14.0 to "AGAIN", 15.0 to "AGAIN", 16.0 to "OVER")
                .map { (at, word) -> at to "danger-heat $word" },
            Lookout(Rules(), listOf(danger(Dangers.HEAT)), emptyList()).week(hot, t(0)),
        )
        // An own alert that says "46 degrees" is not marked as important, so the severe one comes as well.
        assertEquals(listOf(9.0 to "fan BEFORE, HOT"), Lookout(Rules(), emptyList(), listOf(fan)).week(hot, t(0)))
        assertEquals(listOf(9.0 to "fan BEFORE"), Lookout(Rules(), emptyList(), listOf(fan.copy(important = true))).week(hot, t(0)))
        // Not heard, so it does not stand in for one that is.
        assertEquals(listOf(9.0 to "fan BEFORE, HOT"), Lookout(Rules(), emptyList(), listOf(fan.copy(important = true, aloud = false))).week(hot, t(0)))
    }

    @Test fun aDangerDoesNotHideOtherWeather() {
        // Extreme heat on the first day; on the second it is just hot, which only the limit tells.
        val f = forecast { h -> calm(h).copy(temp = if (h in 12..13) 46.0 else if (h in 36..38) 41.0 else 30.0, rainChance = if (h == 14) 80.0 else 4.0) }
        val told = Lookout(Rules(), listOf(danger(Dangers.HEAT)), emptyList()).week(f, t(0))
        assertTrue("$told", told.containsAll(listOf(9.0 to "danger-heat FIRST", 11.0 to "danger-heat AGAIN, RAIN", 33.0 to "HOT")))
        // Hot again in the evening, which is to be told while the danger of noon is still going on.
        val twice = forecast { h -> calm(h).copy(temp = if (h in 12..13) 46.0 else if (h in 17..18) 41.0 else 30.0) }
        val both = Lookout(Rules(leadHours = 4), listOf(danger(Dangers.HEAT)), emptyList()).week(twice, t(0))
        assertEquals(listOf(8.0 to "HOT", 13.0 to "danger-heat AGAIN, HOT"), both.filter { "HOT" in it.second })
    }

    @Test fun afterStopRemindersNothingMoreIsPromised() {
        val l = Lookout(Rules(), listOf(danger(Dangers.HEAT)), emptyList())
        val (_, m) = l.look(hot, Memory(), t(9), india)
        val stopped = m.copy(risks = m.risks.mapValues { it.value.copy(stopped = true) })
        assertEquals(emptyList<Any>(), l.week(hot, t(9), stopped))
    }

    @Test fun theEveningBeforeIsPromisedOnlyIfThereIsSomething() {
        val a = fan.copy(hoursBefore = 0, eveningBefore = true, eveningAt = 20 * 60)
        val tomorrow = forecast { h -> calm(h).copy(temp = if (h in 60..61) 43.0 else 30.0) }
        val off = Limit(false, 40)
        assertEquals(listOf(44.0 to "fan EVENING"), Lookout(Rules(hot = off), emptyList(), listOf(a)).week(tomorrow, t(0)))
    }

    /** Rain at 2 PM appears in the forecast while the phone holds the regular check back: the alert must still be in time. */
    @Test fun aChangedForecastIsNoticedWithinAnHour() {
        val l = Lookout(Rules(), emptyList(), emptyList())
        val before = forecast { calm(it) }
        val after = forecast { h -> calm(h).copy(rainChance = if (h in 14..15) 80.0 else 4.0) }
        for (minutes in 0..13 * 60 step 7) {
            val changed = midnight + minutes * 60
            var now = t(0)
            var m = Memory()
            while (true) {
                val f = if (now < changed) before else after
                val (news, remembered) = l.look(f, m, now, india)
                if (news.isNotEmpty()) break
                m = remembered
                now = listOfNotNull(l.ahead(f, m, now, india).firstOrNull()?.first, Heartbeat.next(now * 1000, now * 1000) / 1000).min()
            }
            if (changed <= t(10)) assertEquals("changed after $minutes minutes: three hours before", t(11), now)
            else assertTrue("changed after $minutes minutes: told after ${(now - changed) / 60}", now - maxOf(changed, t(11)) in 0..3600)
        }
    }

    /**
     * Any weather, with any settings: a check every ten minutes finds nothing that the closed app has not planned for, and at no
     * other time. So what the screen calls the next notification is what comes next. An own alert says one thing at a time: what
     * else is due then follows a minute later as planned, or with the next of these checks.
     */
    @Test fun nothingIsMissedBetweenThePlannedMoments() {
        var told = 0
        for (seed in 1..60) {
            val r = Random(seed)
            fun series(low: Double, high: Double): List<Double> {
                val out = ArrayList<Double>()
                while (out.size < 72) { val v = r.nextDouble(low, high); repeat(r.nextInt(1, 14)) { out += v } }
                return out
            }
            val temp = series(0.0, 50.0); val chance = series(0.0, 100.0); val mm = series(0.0, 24.0); val gust = series(0.0, 100.0); val code = series(0.0, 99.0)
            val f = forecast { h -> calm(h).copy(temp = temp[h], rainChance = chance[h], rainMm = mm[h], code = code[h].toInt(), gust = gust[h]) }
            fun limit(low: Int, high: Int) = Limit(r.nextInt(4) > 0, r.nextInt(low, high), r.nextBoolean())
            val rules = Rules(leadHours = r.nextInt(1, 13), rain = limit(1, 100), hot = limit(15, 50), wind = limit(10, 90), rainVoiceAt = r.nextInt(1, 101))
            fun alert(id: String) = MyAlert(
                id, conditions = listOf(Condition(listOf(Measure.TEMPERATURE, Measure.RAIN_CHANCE, Measure.GUST).random(r), r.nextBoolean(), r.nextInt(10, 60))),
                aloud = r.nextBoolean(), hoursBefore = r.nextInt(0, 13), atStart = r.nextBoolean(), atEnd = r.nextBoolean(),
                eveningBefore = r.nextBoolean(), eveningAt = r.nextInt(0, 144) * 10, important = r.nextBoolean(),
                highRisk = id.startsWith("danger"), everyMinutes = if (r.nextBoolean()) 30 else 60,
            )
            val l = Lookout(rules, listOf(alert("danger1"), alert("danger2")), listOf(alert("a"), alert("b")))
            val from = t(r.nextInt(0, 24))

            val planned = ArrayList<Pair<Long, List<News>>>()
            var m = l.look(f, Memory(), from, india).second // what is due at the start is told at the start
            for (x in l.ahead(f, m, from, india)) planned += x
            assertTrue("seed $seed: ${planned.size} wake-ups in three days", planned.size < 250)
            assertEquals("seed $seed: each later than the one before", planned.map { it.first }.distinct().sorted(), planned.map { it.first })

            val found = ArrayList<Pair<Long, List<News>>>()
            for (now in from + 600..t(72) step 600) {
                val (news, after) = l.look(f, m, now, india)
                if (news.isNotEmpty()) found += now to news
                m = after
            }
            fun List<Pair<Long, List<News>>>.each() = flatMap { (at, news) -> news.map { it.short() to at } }.sortedWith(compareBy({ it.first }, { it.second }))
            assertEquals("seed $seed", found.each().map { it.first }, planned.each().map { it.first })
            for ((x, y) in found.each().zip(planned.each())) {
                val waiting = y.second % 600 / 60
                assertTrue("seed $seed: $x found, but planned as $y", y.second % 60 == 0L && waiting <= 3 && x.second == y.second - waiting * 60 + waiting * 600)
            }
            told += found.size
        }
        assertTrue("$told", told > 1500)
    }
}
