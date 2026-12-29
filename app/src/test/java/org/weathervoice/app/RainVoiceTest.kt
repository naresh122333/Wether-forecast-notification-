package org.weathervoice.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.weathervoice.app.core.*
import kotlin.random.Random

/** Rain that is told from a slight chance on and read aloud once it is likely. */
class RainVoiceTest {
    private val rules = Rules(rain = Limit(true, 1), rainVoiceAt = 70, shortRain = true, leadHours = 6)
    private val midnight = 1_749_493_800L
    private fun t(hour: Int) = midnight + hour * 3600L
    private fun rain(p: Double) = Alert(AlertType.RAIN, p, 1000L, false)
    private fun chances(vararg c: Double) = Forecast(19800, c.mapIndexed { h, v -> Hour(t(h), rainChance = v, rainMm = 0.0, code = 3) }, emptyList())
    private fun told(f: Forecast, r: Rules = rules) = AlertRules.evaluate(f, r, t(0)).single()

    @Test fun highChanceBreaksCooldownOnlyOnce() {
        val log = Ledger()
        log.record(rain(30.0), 1000L)
        assertFalse(log.shouldSend(rain(60.0), 1100L))
        assertTrue(log.shouldSend(rain(70.0), 1200L, likely = true))
        log.record(rain(70.0), 1200L, likely = true)
        val saved = Ledger.decode(log.encode())
        assertFalse(saved.shouldSend(rain(90.0), 1300L, likely = true))
        assertTrue(saved.shouldSend(rain(90.0).copy(severe = true), 1300L, likely = true))
        assertFalse("saved by an older version", Ledger.decode("RAIN,1000,true").shouldSend(rain(90.0), 1100L, likely = true))
        assertTrue("saved by an older version", Ledger.decode("RAIN,1000,false").shouldSend(rain(90.0), 1100L, likely = true))
    }

    @Test fun onlyLikelyRainIsReadAloud() {
        assertFalse(rain(69.0).isAloud(rules))
        assertTrue(rain(70.0).isAloud(rules))
        assertTrue("very heavy rain always is", rain(Double.NaN).copy(severe = true).isAloud(rules))
        assertTrue("a storm always is", Alert(AlertType.STORM, 5.0, 1000L, true).isAloud(rules))
        assertTrue("other weather has no such limit", Alert(AlertType.WIND, 50.0, 1000L, false).isAloud(rules))
        val silent = rules.copy(rain = Limit(true, 1, aloud = false))
        assertFalse(rain(80.0).isAloud(silent))
        assertFalse("without a voice, all rain is alike", rain(80.0).isLikelyRain(silent))
    }

    @Test fun rulesOfOlderVersionsStayAsTheyWere() {
        assertEquals(rules, Rules.from(JSONObject(rules.toJson().toString())))
        val old = Rules.from(JSONObject("""{"rain":{"on":true,"value":50,"aloud":true}}"""))
        assertEquals(Rules(), old)
        assertTrue(rain(50.0).isAloud(old))
        assertFalse("nothing stands out", rain(95.0).isLikelyRain(old))
        // A limit for the voice below the one for the notification changes nothing.
        val below = Rules(rain = Limit(true, 50), rainVoiceAt = 30)
        assertEquals(50, below.likelyAt)
        assertFalse(rain(95.0).isLikelyRain(below))
    }

    /** "In an hour, 75 percent" would be wrong if it is 5 percent in an hour and 75 in five hours. */
    @Test fun theTimeFitsTheChance() {
        assertEquals(Alert(AlertType.RAIN, 75.0, t(5), false), told(chances(2.0, 5.0, 20.0, 40.0, 60.0, 75.0, 30.0)))
        // Not likely yet: the time is that of the higher chances, too.
        assertEquals(Alert(AlertType.RAIN, 40.0, t(3), false), told(chances(2.0, 5.0, 10.0, 25.0, 40.0, 10.0)))
        assertEquals(Alert(AlertType.RAIN, 1.0, t(2), false), told(chances(0.0, 0.0, 1.0, 1.0)))
        // Also without a limit of its own for the voice, but from 50 percent on, the first hour counts as before.
        assertEquals(t(3), told(chances(10.0, 20.0, 30.0, 50.0, 90.0), Rules(rain = Limit(true, 10), leadHours = 6)).time)
        assertEquals(t(1), told(chances(10.0, 50.0, 60.0, 90.0), Rules(rain = Limit(true, 50))).time)
        assertTrue(AlertRules.evaluate(chances(0.0, 0.0), rules, t(0)).isEmpty())
        assertTrue(AlertRules.evaluate(chances(Double.NaN, Double.NaN), rules, t(0)).isEmpty())
        assertFalse("too far ahead", told(chances(1.0, 1.0, 1.0, 1.0, 1.0, 75.0), rules.copy(leadHours = 3)).isAloud(rules))
    }

    @Test fun theListenPageSaysWhenRainIsLikely() {
        fun day(r: Rules, chance: (Int) -> Double) = Outlook.stretches(
            Outlook.days(Outlook.builtIn(r.copy(hot = Limit(false, 40), wind = Limit(false, 50))), chances(*DoubleArray(48) { chance(it) }), t(0), 1)[0],
        ).map { Triple(it.from, it.to, it.facts.single().value) }

        fun shower(h: Int, peak: Double) = if (h in 14..16) peak else 8.0
        assertEquals(listOf(Triple(t(14), t(17), 85)), day(rules) { shower(it, 85.0) })
        assertEquals("not likely, but not nothing", listOf(Triple(t(14), t(17), 40)), day(rules) { shower(it, 40.0) })
        assertEquals("slight all day", listOf(Triple(null, null, 8)), day(rules) { 8.0 })
        assertEquals(listOf(Triple(t(14), t(17), 85)), day(Rules()) { shower(it, 85.0) })
        assertTrue(day(rules) { 0.0 }.isEmpty())
    }

    /** Whatever the weather and the limits: what is said is true for the time that is said. */
    @Test fun anyChances() {
        var likely = 0
        for (seed in 1..3000) {
            val r = Random(seed)
            var v = r.nextDouble(100.0)
            val f = chances(*DoubleArray(72) { v = (v + r.nextDouble(-25.0, 25.0)).coerceIn(0.0, 100.0); if (r.nextInt(15) == 0) Double.NaN else v })
            val limits = Rules(rain = Limit(true, listOf(1, 10, 30, 50, 80).random(r)), rainVoiceAt = r.nextInt(1, 101), leadHours = r.nextInt(1, 13))
            val now = t(r.nextInt(48)) + r.nextInt(3600)
            AlertRules.evaluate(f, limits, now).firstOrNull()?.let { a ->
                val then = f.hours.single { it.time == a.time }.rainChance
                assertTrue("seed $seed: told from the limit on", a.value >= limits.rain.value && then >= limits.rain.value)
                assertTrue("seed $seed: at least half of ${a.value}, but $then", then >= a.value / 2)
                if (a.isLikelyRain(limits)) { likely++; assertTrue("seed $seed: likely at that time", then >= limits.likelyAt && a.isAloud(limits)) }
            }
            for (day in Outlook.days(Outlook.builtIn(limits), f, now, 2)) for (s in Outlook.stretches(day)) {
                val said = s.facts.single().value // rounded
                val first = f.hours.firstOrNull { it.time == s.from }?.rainChance ?: continue // it began the day before
                assertTrue("seed $seed: said $said, but $first", first >= limits.rain.value && first >= (said - 0.5) / 2)
            }
        }
        assertTrue("likely rain was among them: $likely", likely > 500)
    }
}
