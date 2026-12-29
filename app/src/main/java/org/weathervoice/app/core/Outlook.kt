package org.weathervoice.app.core

/**
 * A stretch of an event within one day, with its [hours]. No [from]: it has begun already. No [to]: it goes on
 * into the next day.
 */
data class Span(val alert: MyAlert, val hours: List<Hour>, val from: Long?, val to: Long?)

data class OutlookDay(val epochDay: Long, val spans: List<Span>)

/** When the weather the user has switched on is expected, day by day. */
object Outlook {
    /** The built-in alerts of a place that are switched on, in the form of own alerts. Their ids are the alert types. */
    fun builtIn(r: Rules): List<MyAlert> {
        fun one(t: AlertType, vararg c: Condition) = MyAlert(t.name, on = r.limit(t).on, conditions = c.toList(), all = false)
        return listOf(
            one(
                AlertType.RAIN, Condition(Measure.WEATHER, skies = setOf(Sky.STORM)),
                Condition(Measure.RAIN_AMOUNT, value = AlertRules.HEAVY_RAIN_MM.toInt()), Condition(Measure.RAIN_CHANCE, value = r.rain.value),
            ),
            one(AlertType.HOT, Condition(Measure.TEMPERATURE, value = r.hot.value)),
            one(AlertType.COLD, Condition(Measure.TEMPERATURE, above = false, value = r.cold.value)),
            one(AlertType.WIND, Condition(Measure.GUST, value = r.wind.value)),
            one(AlertType.UV, Condition(Measure.UV, value = r.uv.value)),
            one(AlertType.AQI, Condition(Measure.AIR, value = r.aqi.value)),
        ).filter { it.on }
    }

    /** Up to [count] days from today, as far as the forecast goes. Days without anything are empty, not missing. */
    fun days(alerts: List<MyAlert>, f: Forecast, nowSec: Long, count: Int): List<OutlookDay> {
        val events = alerts.flatMap { a -> MyAlertRules.events(a, f, nowSec).map { a to it } }
        val today = f.localEpochDay(nowSec)
        val last = f.localEpochDay(f.hours.lastOrNull()?.time ?: return emptyList())
        return (today..minOf(last, today + count - 1)).map { day ->
            val begin = day * 86400L - f.offsetSeconds
            val since = maxOf(begin, nowSec)
            OutlookDay(day, events.mapNotNull { (a, e) -> span(a, e, since, begin + 86400L) }.sortedBy { it.from ?: 0 })
        }
    }

    private fun span(a: MyAlert, e: Event, since: Long, end: Long): Span? {
        val hours = e.hours.filter { it.time < end && it.time + 3600 > since }
        if (hours.isEmpty()) return null
        val from = e.start.takeIf { it > since }
        val endsAtMidnight = e.end == end && !e.open && from != null
        return Span(a, hours, from, e.end.takeIf { it < end || endsAtMidnight })
    }
}
