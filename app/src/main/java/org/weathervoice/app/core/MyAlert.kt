package org.weathervoice.app.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

/** Types of weather to choose from. [code] stands for the type in examples. */
enum class Sky(val code: Int) {
    CLEAR(0), CLOUDY(3), FOG(45), DRIZZLE(53), RAIN(63), STORM(95), SNOW(73);

    fun covers(code: Int): Boolean = when (this) {
        CLEAR -> code in 0..1
        CLOUDY -> code in 2..3
        FOG -> code == 45 || code == 48
        DRIZZLE -> code in 51..57
        RAIN -> code in 61..67 || code in 80..82 || STORM.covers(code) // a thunderstorm brings rain, too
        STORM -> code in 95..99
        SNOW -> code in 71..77 || code in 85..86
    }
}

/** What an hour of the forecast can be checked for, with the values to choose from. */
enum class Measure(val range: IntRange, val step: Int, val usual: Int) {
    WEATHER(0..0, 1, 0),
    TEMPERATURE(-30..55, 1, 35),
    HUMIDITY(5..100, 5, 70),
    RAIN_CHANCE(10..100, 10, 60),
    RAIN_AMOUNT(1..50, 1, 5),
    GUST(10..150, 5, 40),
    UV(1..15, 1, 8),
    AIR(50..500, 25, 200);

    fun of(h: Hour): Double = when (this) {
        WEATHER -> h.code.toDouble()
        TEMPERATURE -> h.temp
        HUMIDITY -> h.humidity
        RAIN_CHANCE -> h.rainChance
        RAIN_AMOUNT -> h.rainMm
        GUST -> h.gust
        UV -> h.uv
        AIR -> h.aqi
    }

    fun isKnown(h: Hour) = if (this == WEATHER) h.code >= 0 else !of(h).isNaN()
}

/** What there is to say about some hours: the highest value, or for a lower limit the lowest. For the type of weather, its code. */
data class Fact(val measure: Measure, val above: Boolean, val value: Int)

/** One of [skies] for the type of weather, otherwise at least or at most [value]. */
data class Condition(
    val measure: Measure,
    val above: Boolean = true,
    val value: Int = measure.usual,
    val skies: Set<Sky> = emptySet(),
) {
    /** Never true for a missing reading. */
    fun holds(h: Hour): Boolean = when {
        measure == Measure.WEATHER -> skies.any { it.covers(h.code) }
        above -> measure.of(h) >= value
        else -> measure.of(h) <= value
    }

    /** Null if this holds in none of the [hours]. */
    fun fact(hours: List<Hour>): Fact? {
        val values = hours.filter(::holds).map(measure::of)
        val extreme = (if (above) values.maxOrNull() else values.minOrNull()) ?: return null
        return Fact(measure, above, extreme.roundToInt()) // the worst type of weather has the highest code
    }

    fun toJson(): JSONObject = JSONObject().put("measure", measure.name).put("above", above).put("value", value)
        .put("skies", JSONArray(skies.map { it.name }))

    companion object {
        fun from(o: JSONObject): Condition? {
            val measure = Measure.entries.firstOrNull { it.name == o.optString("measure") } ?: return null
            val names = o.optJSONArray("skies").let { a -> List(a?.length() ?: 0) { a!!.getString(it) } }
            return Condition(measure, o.optBoolean("above", true), o.optInt("value", measure.usual), Sky.entries.filter { it.name in names }.toSet())
        }
    }
}

/** An alert the user made, or a danger of the high-risk list, which is repeated until it is over. */
data class MyAlert(
    val id: String,
    val on: Boolean = true,
    /** Null for all places. */
    val placeId: String? = null,
    val conditions: List<Condition> = emptyList(),
    /** All conditions in the same hour, or any one of them. */
    val all: Boolean = true,
    /** Read aloud before the weather. */
    val message: String = "",
    /** Hours of warning before it starts, 0 for none. */
    val hoursBefore: Int = 2,
    val atStart: Boolean = false,
    val atEnd: Boolean = false,
    val eveningBefore: Boolean = false,
    /** Minutes after midnight, phone time. */
    val eveningAt: Int = 20 * 60,
    /** Speaks during quiet hours and on silent. */
    val important: Boolean = false,
    /** Read aloud, or written only. */
    val aloud: Boolean = true,
    val highRisk: Boolean = false,
    /** For dangers: how often to remind. */
    val everyMinutes: Int = 60,
) {
    fun appliesTo(place: String) = placeId == null || placeId == place
    fun uses(m: Measure) = conditions.any { it.measure == m }

    /** Whether [o] is about the same weather at the same times and only sounds different. */
    fun onlySoundsDifferent(o: MyAlert) =
        copy(message = o.message, important = o.important, aloud = o.aloud, everyMinutes = o.everyMinutes) == o

    val hasMoment get() = hoursBefore > 0 || atStart || atEnd || eveningBefore

    fun matches(h: Hour) = conditions.isNotEmpty() && if (all) conditions.all { it.holds(h) } else conditions.any { it.holds(h) }

    /** Whether the hours have the readings to tell. */
    fun isTold(hours: List<Hour>) = conditions.all { c -> hours.any(c.measure::isKnown) }

    /** What sets the alert off in these hours. */
    fun facts(hours: List<Hour>): List<Fact> = conditions.mapNotNull { it.fact(hours) }

    fun toJson(): JSONObject = JSONObject().put("id", id).put("on", on).put("all", all).put("message", message)
        .put("conditions", JSONArray(conditions.map { it.toJson() }))
        .put("hoursBefore", hoursBefore).put("atStart", atStart).put("atEnd", atEnd)
        .put("eveningBefore", eveningBefore).put("eveningAt", eveningAt).put("important", important)
        .put("aloud", aloud).put("highRisk", highRisk).put("everyMinutes", everyMinutes)
        .apply { placeId?.let { put("placeId", it) } }

    companion object {
        fun from(o: JSONObject): MyAlert {
            val d = MyAlert("")
            val c = o.optJSONArray("conditions") ?: JSONArray()
            return MyAlert(
                o.getString("id"), o.optBoolean("on", d.on), if (o.has("placeId")) o.getString("placeId") else null,
                List(c.length()) { Condition.from(c.getJSONObject(it)) }.filterNotNull(),
                o.optBoolean("all", d.all), o.optString("message"), o.optInt("hoursBefore", d.hoursBefore),
                o.optBoolean("atStart"), o.optBoolean("atEnd"), o.optBoolean("eveningBefore"),
                o.optInt("eveningAt", d.eveningAt), o.optBoolean("important"),
                o.optBoolean("aloud", d.aloud), o.optBoolean("highRisk"), o.optInt("everyMinutes", d.everyMinutes),
            )
        }
    }
}

enum class Moment { BEFORE, START, END, EVENING }

/** A stretch of hours with the chosen weather. [open] if it lasts beyond the forecast, so its end is unknown. */
data class Event(val start: Long, val end: Long, val hours: List<Hour>, val open: Boolean)

data class Due(val moment: Moment, val event: Event)

/**
 * What an alert has already said for one place, as the end of the event it was about. Forecasts shift by an
 * hour here and there, and that is not a new event.
 */
data class Told(val before: Long = 0, val start: Long = 0, val end: Long = 0, val eveningDay: Long = 0) {
    fun knows(m: Moment, e: Event) = when (m) {
        Moment.BEFORE -> e.start <= before + 3600
        Moment.START -> e.start <= start + 3600
        Moment.END -> e.end <= end + 3600
        Moment.EVENING -> false
    }

    fun after(d: Due, today: Long) = when (d.moment) {
        Moment.BEFORE -> copy(before = d.event.end)
        Moment.START -> copy(start = d.event.end)
        Moment.END -> copy(end = d.event.end)
        Moment.EVENING -> copy(eveningDay = today)
    }

    fun encode() = "$before,$start,$end,$eveningDay"

    companion object {
        fun decode(s: String?): Told {
            val n = s.orEmpty().split(',').map { it.toLongOrNull() ?: 0 }
            return if (n.size == 4) Told(n[0], n[1], n[2], n[3]) else Told()
        }
    }
}

object MyAlertRules {
    /** The events that are not over yet. A pause of a single hour does not end one. */
    fun events(a: MyAlert, f: Forecast, nowSec: Long): List<Event> {
        val horizon = f.hours.lastOrNull()?.time ?: 0
        return f.hours.runs(a::matches).map { Event(it.first().time, it.last().time + 3600, it, it.last().time >= horizon) }.filter { it.end > nowSec }
    }

    /** What to say now, if anything. [phoneMinutes] is the time on the phone's clock. */
    fun due(a: MyAlert, f: Forecast, told: Told, nowSec: Long, phoneMinutes: Int): Due? {
        val events = events(a, f, nowSec)
        for (e in events) {
            val running = e.start <= nowSec
            if (a.atStart && running && !told.knows(Moment.START, e)) return Due(Moment.START, e)
            if (!running && e.start - nowSec <= a.hoursBefore * 3600L && !told.knows(Moment.BEFORE, e)) return Due(Moment.BEFORE, e)
            // It has begun before there was a chance to tell: the alert is new, or the forecast has changed.
            if (running && a.hoursBefore > 0 && !told.knows(Moment.BEFORE, e) && !told.knows(Moment.START, e)) return Due(Moment.START, e)
            if (a.atEnd && running && !e.open && e.end - nowSec <= 3600 && !told.knows(Moment.END, e)) return Due(Moment.END, e)
        }
        val today = f.localEpochDay(nowSec)
        if (a.eveningBefore && phoneMinutes >= a.eveningAt && told.eveningDay < today) {
            events.firstOrNull { f.localEpochDay(it.start) == today + 1 }?.let { return Due(Moment.EVENING, it) }
        }
        return null
    }

    /**
     * When the alert next has something to say if the forecast stays as it is, apart from the evening before: in a minute if
     * it has now.
     */
    fun next(a: MyAlert, f: Forecast, told: Told, nowSec: Long, phoneMinutes: Int): Long? {
        if (due(a, f, told, nowSec, phoneMinutes) != null) return nowSec + 60
        return events(a, f, nowSec).flatMap { e ->
            listOfNotNull(
                (e.start - a.hoursBefore * 3600L).takeIf { a.hoursBefore > 0 && !told.knows(Moment.BEFORE, e) },
                e.start.takeIf { a.atStart && !told.knows(Moment.START, e) },
                (e.end - 3600).takeIf { a.atEnd && !e.open && !told.knows(Moment.END, e) },
            )
        }.filter { it > nowSec }.minOrNull()
    }
}
