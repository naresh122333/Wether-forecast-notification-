package org.weathervoice.app.core

/** Dangers that come with the app. They can be changed and switched off, but not deleted. */
object Dangers {
    const val STORM = "danger-storm"
    const val RAIN = "danger-rain"
    const val HEAT = "danger-heat"
    const val COLD = "danger-cold"
    const val WIND = "danger-wind"
    const val SUN = "danger-sun"
    const val AIR = "danger-air"

    val all: List<MyAlert> = listOf(
        danger(STORM, true, Condition(Measure.WEATHER, skies = setOf(Sky.STORM))),
        danger(RAIN, true, Condition(Measure.RAIN_AMOUNT, value = 20)),
        danger(HEAT, true, Condition(Measure.TEMPERATURE, value = 45)),
        danger(WIND, true, Condition(Measure.GUST, value = 75)),
        danger(COLD, false, Condition(Measure.TEMPERATURE, above = false, value = 4)),
        danger(SUN, false, Condition(Measure.UV, value = 11)),
        danger(AIR, false, Condition(Measure.AIR, value = 300)),
    )

    private fun danger(id: String, on: Boolean, c: Condition) = own(id).copy(on = on, conditions = listOf(c))

    /** A danger the user adds, before any condition is chosen. */
    fun own(id: String) = MyAlert(id, highRisk = true, hoursBefore = 3)

    fun isReadyMade(id: String) = all.any { it.id == id }
}

/** What a danger has said for one place. [start] and [end] are those of the event it is about. */
data class RiskState(val start: Long, val end: Long, val last: Long, val stopped: Boolean = false) {
    fun encode() = "$start,$end,$last,$stopped"

    companion object {
        fun decode(s: String?): RiskState? {
            val p = s.orEmpty().split(',')
            if (p.size != 4) return null
            return RiskState(p[0].toLongOrNull() ?: return null, p[1].toLongOrNull() ?: return null, p[2].toLongOrNull() ?: return null, p[3] == "true")
        }
    }
}

enum class RiskWord { FIRST, AGAIN, LATER, GONE, OVER }

/** [word] is what to say now, if anything. [event] is the danger ahead or under way. */
data class RiskStep(val word: RiskWord?, val event: Event?, val state: RiskState?)

object RiskRules {
    /** Near enough to warn about. A danger that has been announced remains so if the forecast moves it a little. */
    private fun ahead(a: MyAlert, events: List<Event>, s: RiskState?, nowSec: Long) =
        events.firstOrNull { it.start - nowSec <= a.hoursBefore * 3600L || (s != null && isSame(s, it)) }

    private fun isSame(s: RiskState, e: Event) = e.start <= s.end + 3600

    /** The danger that reminders are going on about. */
    fun active(a: MyAlert, f: Forecast, s: RiskState?, nowSec: Long): Event? =
        if (s == null || s.stopped) null else ahead(a, MyAlertRules.events(a, f, nowSec), s, nowSec)

    fun step(a: MyAlert, f: Forecast, s: RiskState?, nowSec: Long): RiskStep {
        val events = MyAlertRules.events(a, f, nowSec)
        val e = ahead(a, events, s, nowSec)
        if (e != null) {
            if (s == null || !isSame(s, e)) return RiskStep(RiskWord.FIRST, e, RiskState(e.start, e.end, nowSec))
            val same = s.copy(start = e.start, end = e.end)
            val again = !s.stopped && isDue(a, e, s, nowSec)
            return RiskStep(RiskWord.AGAIN.takeIf { again }, e, if (again) same.copy(last = nowSec) else same)
        }
        if (s == null || s.stopped) return RiskStep(null, null, null)
        if (nowSec >= s.start) return RiskStep(RiskWord.OVER, null, null)
        val later = events.firstOrNull { it.start <= nowSec + 24 * 3600 }
        return RiskStep(if (later != null) RiskWord.LATER else RiskWord.GONE, later, null)
    }

    /**
     * Reminders fall on whole steps before and after the start, so that one comes right when it starts. The first
     * warning may come at any time; a reminder less than half a step after it is left out.
     */
    private fun isDue(a: MyAlert, e: Event, s: RiskState, nowSec: Long): Boolean {
        val every = a.everyMinutes * 60L
        val slot = e.start + Math.floorDiv(nowSec - e.start, every) * every
        return slot - s.last >= every / 2
    }

    /** When there is next something to say or to end, if the forecast stays as it is. */
    fun next(a: MyAlert, f: Forecast, s: RiskState?, nowSec: Long): Long? {
        val events = MyAlertRules.events(a, f, nowSec)
        val times = ArrayList<Long>()
        ahead(a, events, s, nowSec)?.let { e ->
            times += e.end
            if (s == null) times += nowSec + 60 // found just now, by the open app: not to wait for the regular check
            if (s?.stopped != true) {
                val every = a.everyMinutes * 60L
                val slot = e.start + (Math.floorDiv(nowSec - e.start, every) + 1) * every
                times += if (s != null && slot - s.last < every / 2) slot + every else slot
            }
        }
        events.firstOrNull { it.start - nowSec > a.hoursBefore * 3600L }?.let { times += it.start - a.hoursBefore * 3600L }
        return times.filter { it > nowSec }.minOrNull()
    }
}

/** Whether an own alert or danger is about the same weather as a built-in one, which then need not speak as well. */
fun MyAlert.covers(t: AlertType) = conditions.any { c ->
    when (t) {
        AlertType.STORM, AlertType.RAIN -> c.measure == Measure.RAIN_CHANCE || c.measure == Measure.RAIN_AMOUNT ||
            (c.measure == Measure.WEATHER && (Sky.RAIN in c.skies || Sky.STORM in c.skies))
        AlertType.HOT -> c.measure == Measure.TEMPERATURE && c.above
        AlertType.COLD -> c.measure == Measure.TEMPERATURE && !c.above
        AlertType.WIND -> c.measure == Measure.GUST
        AlertType.UV -> c.measure == Measure.UV
        AlertType.AQI -> c.measure == Measure.AIR
    }
}
