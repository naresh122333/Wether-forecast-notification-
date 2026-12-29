package org.weathervoice.app

import org.junit.Assert.*
import org.junit.Test
import org.weathervoice.app.core.*

class RainVoiceTest {
    private val rules = Rules(rain = Limit(true, 1), rainVoiceAt = 70, shortRain = true, leadHours = 6)
    private fun rain(p: Double) = Alert(AlertType.RAIN, p, 1000L, false)

    @Test fun highChanceBreaksCooldownOnlyOnce() {
        val log = Ledger()
        log.record(rain(30.0), 1000L, false)
        assertFalse(log.shouldSend(rain(60.0), 1100L, false))
        assertTrue(log.shouldSend(rain(70.0), 1200L, true))
        log.record(rain(70.0), 1200L, true)
        val saved = Ledger.decode(log.encode())
        assertFalse(saved.shouldSend(rain(90.0), 1300L, true))
        assertTrue(saved.shouldSend(rain(90.0).copy(severe = true), 1300L, true))
        assertFalse(Ledger.decode("RAIN,1000,true").shouldSend(rain(90.0), 1100L, true))
    }

    @Test fun voiceAndForecast() {
        assertEquals(rules, Rules.from(rules.toJson()))
        assertFalse(rain(69.0).readAloud(rules))
        assertTrue(rain(70.0).readAloud(rules))
        assertTrue(rain(Double.NaN).copy(severe = true).readAloud(rules))
        assertFalse(rain(80.0).readAloud(rules.copy(rain = Limit(true, 1, false))))
        val forecast = Forecast(0, listOf(Hour(0, rainChance = 1.0), Hour(18000, rainChance = 75.0)), emptyList())
        assertTrue(AlertRules.evaluate(forecast, rules, 100).single().readAloud(rules))
        assertFalse(AlertRules.evaluate(forecast, rules.copy(leadHours = 3), 100).single().readAloud(rules))
    }
}
