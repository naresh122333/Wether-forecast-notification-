package org.weathervoice.app.core

/**
 * A stretch of an event within one day, with its [hours]. No [from]: it has begun already. No [to]: it goes on
 * into the next day.
 */
data class Span(val alert: MyAlert, val hours: List<Hour>, val from: Long?, val to: Long?)

data class OutlookDay(val epochDay: Long, val spans: List<Span>)

/** What some hours of a day bring. [from] and [to] as in [Span]. */
data class Stretch(val from: Long?, val to: Long?, val risk: Boolean, val facts: List<Fact>)

/** Alerts whose weather is not in the forecast: [none], or for lack of readings there is no telling: [unknown]. */
data class Missing(val none: List<MyAlert>, val unknown: List<MyAlert>)

/** When the weather the user has switched on is expected, day by day. */
object Outlook {
    /** The built-in alerts of a place that are switched on, in the form of own alerts. Their ids are the alert types. */
    fun builtIn(r: Rules): List<MyAlert> {
        fun one(t: AlertType, vararg c: Condition) = MyAlert(t.name, on = r.limit(t).on, conditions = c.toList(), all = false)
        return listOf(
            one(
                AlertType.RAIN, Condition(Measure.WEATHER, skies = setOf(Sky.STORM)),
                Condition(Measure.RAIN_AMOUNT, value = AlertRules.HEAVY_RAIN_MM.toInt()),
                *setOf(r.rain.value, r.likelyAt).map { Condition(Measure.RAIN_CHANCE, value = it) }.toTypedArray(),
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
        val events = alerts.associateWith { MyAlertRules.events(it, f, nowSec) }
        val today = f.localEpochDay(nowSec)
        val last = f.localEpochDay(f.hours.lastOrNull()?.time ?: return emptyList())
        return (today..minOf(last, today + count - 1)).map { day ->
            val begin = day * 86400L - f.offsetSeconds
            val since = maxOf(begin, nowSec)
            val end = begin + 86400L
            val hours = f.hours.filter { it.time < end && it.time + 3600 > since }
            val spans = events.flatMap { (a, always) ->
                val here = fitted(a, hours)
                (if (here == a) always else MyAlertRules.events(here, f, nowSec)).mapNotNull { span(a, it, since, end) }
            }
            OutlookDay(day, spans.sortedBy { it.from ?: 0L })
        }
    }

    /** Rain with a limit that fits the chance on this day, or a slight chance all day would hide when it is likely. */
    private fun fitted(a: MyAlert, hours: List<Hour>): MyAlert {
        if (a.id != AlertType.RAIN.name) return a
        val (chances, others) = a.conditions.partition { it.measure == Measure.RAIN_CHANCE }
        val from = AlertRules.rainFrom(AlertRules.peak(hours), chances.map { it.value })
        return a.copy(conditions = others + Condition(Measure.RAIN_CHANCE, value = from))
    }

    /** In order of time and dangers first. What several alerts have to say about the same hours is said once. */
    fun stretches(day: OutlookDay): List<Stretch> {
        val said = HashSet<Triple<Long?, Long?, Fact>>()
        return day.spans.groupBy { Triple(it.from, it.to, it.alert.highRisk) }.entries
            .sortedBy { !it.key.third }.sortedBy { it.key.first ?: 0L } // the second sort keeps the order of the first
            .mapNotNull { (key, spans) ->
                val (from, to, risk) = key
                val facts = spans.flatMap { it.alert.facts(it.hours) }.filter { said.add(Triple(from, to, it)) }
                if (facts.isEmpty()) null else Stretch(from, to, risk, facts)
            }
    }

    /** Which of the [alerts] have nothing in [days], which come from [days] for the same alerts. */
    fun missing(alerts: List<MyAlert>, days: List<OutlookDay>, f: Forecast, nowSec: Long): Missing {
        val coming = days.flatMap { day -> day.spans.map { it.alert } }.toSet()
        val last = days.lastOrNull()?.epochDay ?: Long.MIN_VALUE
        val hours = f.hours.filter { it.time + 3600 > nowSec && f.localEpochDay(it.time) <= last }
        val (known, unknown) = alerts.filter { it !in coming }.partition { it.isTold(hours) }
        // Where there is no heat, extreme heat need not be mentioned.
        val builtIn = known.mapNotNull { a -> AlertType.entries.firstOrNull { it.name == a.id } }
        return Missing(known.filter { a -> !Dangers.isReadyMade(a.id) || builtIn.none { a.covers(it) } }, unknown)
    }

    /** Days in a row that bring nothing are put together. */
    fun inRows(days: List<OutlookDay>): List<List<OutlookDay>> {
        val rows = ArrayList<MutableList<OutlookDay>>()
        for (day in days) {
            val row = rows.lastOrNull()
            if (row != null && day.spans.isEmpty() && row[0].spans.isEmpty()) row += day else rows += mutableListOf(day)
        }
        return rows
    }

    private fun span(a: MyAlert, e: Event, since: Long, end: Long): Span? {
        val hours = e.hours.filter { it.time < end && it.time + 3600 > since }
        if (hours.isEmpty()) return null
        val from = e.start.takeIf { it > since }
        val endsAtMidnight = e.end == end && !e.open && from != null
        return Span(a, hours, from, e.end.takeIf { it < end || endsAtMidnight })
    }
}
