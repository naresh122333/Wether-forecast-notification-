package org.weathervoice.app.alerts

import android.content.Context
import org.json.JSONObject
import org.weathervoice.app.R
import org.weathervoice.app.core.Alert
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Condition
import org.weathervoice.app.core.Dangers
import org.weathervoice.app.core.Due
import org.weathervoice.app.core.Event
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.Hour
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.Moment
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.Outlook
import org.weathervoice.app.core.OutlookDay
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.RiskStep
import org.weathervoice.app.core.RiskWord
import org.weathervoice.app.core.Sky
import org.weathervoice.app.data.Lang
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

/**
 * Text to speak, with English for phones that lack the chosen voice. Severe weather speaks at any time if the
 * settings say so; [always] does regardless, for the user's own important alerts.
 */
data class Utterance(val text: String, val english: String, val severe: Boolean = false, val always: Boolean = false) {
    private fun encode() = JSONObject().put("t", text).put("e", english).put("s", severe).put("a", always).toString()

    companion object {
        private fun decode(s: String) = JSONObject(s).run { Utterance(getString("t"), getString("e"), getBoolean("s"), optBoolean("a")) }
        fun decode(all: Array<String>?) = all.orEmpty().map(::decode)
        fun encode(all: List<Utterance>) = all.map { it.encode() }.toTypedArray()
    }
}

object Messages {
    fun num(v: Double) = if (v.isNaN()) "0" else v.roundToInt().toString()

    fun name(c: Context, p: Place) = p.name.ifBlank { c.getString(R.string.current_location) }

    fun condition(code: Int) = when (code) {
        0, 1 -> R.string.cond_clear
        2 -> R.string.cond_partly
        3 -> R.string.cond_cloudy
        45, 48 -> R.string.cond_fog
        in 51..57 -> R.string.cond_drizzle
        in 61..67, in 80..82 -> R.string.cond_rain
        in 71..77, 85, 86 -> R.string.cond_snow
        in 95..99 -> R.string.cond_storm
        else -> R.string.cond_unknown
    }

    fun title(type: AlertType) = when (type) {
        AlertType.STORM, AlertType.RAIN -> R.string.rain_storms
        AlertType.HOT -> R.string.heat
        AlertType.COLD -> R.string.cold
        AlertType.WIND -> R.string.wind
        AlertType.UV -> R.string.uv
        AlertType.AQI -> R.string.air
    }

    /** What the user's own alerts and dangers are called. */
    fun title(a: MyAlert) = when (a.id) {
        Dangers.STORM -> R.string.danger_storm
        Dangers.RAIN -> R.string.danger_rain
        Dangers.HEAT -> R.string.danger_heat
        Dangers.COLD -> R.string.danger_cold
        Dangers.WIND -> R.string.danger_wind
        Dangers.SUN -> R.string.danger_sun
        Dangers.AIR -> R.string.danger_air
        else -> if (a.highRisk) R.string.high_risk else R.string.my_alert
    }

    private inline fun both(context: Context, lang: Lang, severe: Boolean, build: (Context) -> String) =
        Utterance(build(lang.wrap(context)), build(Lang.ENGLISH.wrap(context)), severe)

    /** Today's forecast, or tomorrow's from 6 pm. Null if the forecast does not cover that day. */
    fun daily(context: Context, lang: Lang, p: Place, f: Forecast, nowSec: Long): Utterance? {
        val evening = f.localHour(nowSec) >= 18
        val target = f.localEpochDay(nowSec) + if (evening) 1 else 0
        val d = f.days.firstOrNull { it.epochDay == target } ?: return null
        if (d.high.isNaN() || d.low.isNaN()) return null
        return both(context, lang, false) { c ->
            c.getString(
                if (evening) R.string.msg_tomorrow else R.string.msg_today,
                name(c, p), c.getString(condition(d.code)), num(d.high), num(d.low), num(d.rainChance),
            )
        }
    }

    fun alert(context: Context, lang: Lang, p: Place, a: Alert, nowSec: Long): Utterance {
        return both(context, lang, a.severe) { c ->
            val start = inHours(c, a.time - nowSec)
            val text = when (a.type) {
                AlertType.STORM -> R.string.msg_storm
                AlertType.RAIN -> if (a.severe) R.string.msg_heavy_rain else R.string.msg_rain
                AlertType.HOT -> R.string.msg_hot
                AlertType.COLD -> R.string.msg_cold
                AlertType.WIND -> R.string.msg_wind
                AlertType.UV -> R.string.msg_uv
                AlertType.AQI -> R.string.msg_aqi
            }
            c.resources.getString(text, *arrayOf(name(c, p), start, num(a.value)))
        }
    }

    private fun inHours(c: Context, seconds: Long): String {
        val minutes = seconds / 60
        return when {
            minutes <= 60 -> c.getString(R.string.when_now)
            minutes < 90 -> c.getString(R.string.when_hour)
            else -> c.getString(R.string.when_hours, (minutes / 60.0).roundToInt().toString())
        }
    }

    fun measure(m: Measure) = when (m) {
        Measure.WEATHER -> R.string.m_weather
        Measure.TEMPERATURE -> R.string.m_temperature
        Measure.HUMIDITY -> R.string.m_humidity
        Measure.RAIN_CHANCE -> R.string.m_chance
        Measure.RAIN_AMOUNT -> R.string.m_amount
        Measure.GUST -> R.string.m_gust
        Measure.UV -> R.string.m_uv
        Measure.AIR -> R.string.m_air
    }

    fun skies(c: Context, skies: Set<Sky>) = Sky.entries.filter { it in skies }.joinToString(", ") { c.getString(condition(it.code)) }
        .replaceFirstChar { it.uppercase() }

    /** For the list of alerts, such as "Rain + Wind gusts (km/h) ≥ 40". */
    fun summary(c: Context, a: MyAlert) = a.conditions.joinToString(if (a.all) " + " else " / ") { x ->
        if (x.measure == Measure.WEATHER) skies(c, x.skies)
        else "${c.getString(measure(x.measure))} ${if (x.above) "≥" else "≤"}\u00A0${x.value}" // kept together on one line
    }

    /** One of the user's own alerts: their message, then the weather that set it off. */
    fun mine(context: Context, lang: Lang, p: Place, a: MyAlert, d: Due, offsetSeconds: Int, nowSec: Long): Utterance {
        val said = both(context, lang, false) { c ->
            val what = ahead(c, a, d.event, nowSec)
            own(a) + when (d.moment) {
                Moment.BEFORE -> c.getString(R.string.say_before, name(c, p), inHours(c, d.event.start - nowSec), what)
                Moment.START -> c.getString(R.string.say_now, name(c, p), what)
                Moment.END -> c.getString(R.string.say_end, name(c, p), what)
                Moment.EVENING -> c.getString(R.string.say_evening, name(c, p), clock(c, d.event.start, offsetSeconds), what)
            }
        }
        return said.copy(always = a.important)
    }

    /** A danger: ahead, under way, put off, called off or over. Only the first warning disregards the quiet rules. */
    fun risk(context: Context, lang: Lang, p: Place, a: MyAlert, step: RiskStep, offsetSeconds: Int, nowSec: Long): Utterance {
        val said = both(context, lang, false) { c ->
            val e = step.event
            when {
                step.word == RiskWord.GONE -> c.getString(R.string.say_gone, name(c, p), inGeneral(c, a))
                step.word == RiskWord.OVER || e == null -> c.getString(R.string.say_over, name(c, p), inGeneral(c, a))
                step.word == RiskWord.LATER ->
                    c.getString(R.string.say_later, name(c, p), dayAndClock(c, e.start, offsetSeconds, nowSec), inGeneral(c, a))
                else -> {
                    val what = ahead(c, a, e, nowSec)
                    val until = if (e.open) "" else " " + c.getString(R.string.say_lasts, dayAndClock(c, e.end, offsetSeconds, nowSec))
                    val weather = if (e.start > nowSec) c.getString(R.string.say_before, name(c, p), inHours(c, e.start - nowSec), what)
                        else c.getString(R.string.say_now, name(c, p), what) + until
                    val advice = if (a.id == Dangers.STORM) " " + c.getString(R.string.advice_storm) else ""
                    c.getString(R.string.say_risk, own(a) + weather + advice)
                }
            }
        }
        return said.copy(always = step.word == RiskWord.FIRST)
    }

    /** The user's own words, with a pause before the weather. */
    private fun own(a: MyAlert): String {
        val m = a.message.trim()
        return if (m.isEmpty()) "" else if (m.last() in ".!?।…") "$m " else "$m. "
    }

    /** What the alert sounds like, with weather that just sets it off. */
    fun example(context: Context, lang: Lang, p: Place, a: MyAlert, nowSec: Long): Utterance {
        val hour = typical(a, nowSec + maxOf(a.hoursBefore, 1) * 3600L)
        val event = Event(hour.time, hour.time + 3600, listOf(hour), false)
        return if (a.highRisk) risk(context, lang, p, a, RiskStep(RiskWord.FIRST, event, null), 0, nowSec)
            else mine(context, lang, p, a, Due(Moment.BEFORE, event), 0, nowSec)
    }

    private fun typical(a: MyAlert, time: Long): Hour {
        fun value(m: Measure) = a.conditions.firstOrNull { it.measure == m }?.value?.toDouble() ?: Double.NaN
        return Hour(
            time, value(Measure.TEMPERATURE), value(Measure.RAIN_CHANCE), value(Measure.RAIN_AMOUNT),
            a.conditions.firstNotNullOfOrNull { it.skies.firstOrNull() }?.code ?: -1,
            value(Measure.GUST), value(Measure.UV), value(Measure.AIR), value(Measure.HUMIDITY),
        )
    }

    /** The danger without the figures of the day, for when it is not in the forecast any more. */
    private fun inGeneral(c: Context, a: MyAlert) =
        if (Dangers.isReadyMade(a.id)) c.getString(title(a)) else describe(c, a, listOf(typical(a, 0)))

    /** What counts is the next half day: a dry spell may last beyond the forecast. */
    private fun ahead(c: Context, a: MyAlert, e: Event, nowSec: Long): String {
        val from = maxOf(nowSec, e.start)
        return describe(c, a, e.hours.filter { it.time + 3600 > from && it.time < from + 12 * 3600 }.ifEmpty { e.hours })
    }

    private fun describe(c: Context, a: MyAlert, hours: List<Hour>) = parts(c, a, hours).joinToString(", ")

    private fun parts(c: Context, a: MyAlert, hours: List<Hour>) =
        a.conditions.filter { x -> hours.any(x::holds) }.map { describe(c, it, hours) }

    private fun describe(c: Context, x: Condition, hours: List<Hour>): String {
        val values = hours.filter(x::holds).map(x.measure::of)
        val value = num(if (x.above) values.max() else values.min())
        val (high, low) = when (x.measure) {
            Measure.WEATHER -> return c.getString(condition(values.max().toInt())) // the worst has the highest code
            Measure.TEMPERATURE -> R.string.v_temp_high to R.string.v_temp_low
            Measure.HUMIDITY -> R.string.v_humidity_high to R.string.v_humidity_low
            Measure.RAIN_CHANCE -> R.string.v_chance to R.string.v_chance
            Measure.RAIN_AMOUNT -> R.string.v_amount to R.string.v_amount
            Measure.GUST -> R.string.v_gust to R.string.v_gust
            Measure.UV -> R.string.v_uv to R.string.v_uv
            Measure.AIR -> R.string.v_air to R.string.v_air
        }
        return c.getString(if (x.above) high else low, value)
    }

    // --- the outlook

    /** One alert's weather on one day. */
    data class Line(val text: String, val risk: Boolean)

    /** In order of time and dangers first. What several alerts have to say about the same hours is said once. */
    fun lines(c: Context, day: OutlookDay, offsetSeconds: Int): List<Line> {
        val said = HashSet<Triple<Long?, Long?, String>>()
        return day.spans.sortedWith(compareBy({ it.from ?: 0 }, { !it.alert.highRisk }))
            .groupBy { Triple(it.from, it.to, it.alert.highRisk) }.mapNotNull { (key, spans) ->
                val (begin, end, risk) = key
                val what = spans.flatMap { parts(c, it.alert, it.hours) }.filter { said.add(Triple(begin, end, it)) }
                    .joinToString(", ").replaceFirstChar { it.uppercase() }
                val from = begin?.let { clock(c, it, offsetSeconds) }
                val to = end?.let { clock(c, it, offsetSeconds) }
                val text = when {
                    what.isEmpty() -> return@mapNotNull null
                    from != null && to != null -> c.getString(R.string.span_times, what, from, to)
                    from != null -> c.getString(R.string.span_from, what, from)
                    to != null -> c.getString(R.string.span_until, what, to)
                    else -> c.getString(R.string.span_all_day, what)
                }
                Line(text, risk)
            }
    }

    fun dayName(c: Context, epochDay: Long, today: Long): String = when (epochDay) {
        today -> c.getString(R.string.today)
        today + 1 -> c.getString(R.string.tomorrow)
        else -> LocalDate.ofEpochDay(epochDay).format(DateTimeFormatter.ofPattern("EEEE", locale(c)))
    }

    /** The weather in [alerts] that is coming at one place: a text for each day, so that none is too long to be read. */
    fun outlook(context: Context, lang: Lang, p: Place, alerts: List<MyAlert>, f: Forecast, nowSec: Long, days: Int): List<Utterance> {
        val all = Outlook.days(alerts, f, nowSec, days)
        val eventful = all.filter { it.spans.isNotEmpty() }
        if (eventful.isEmpty()) return listOf(both(context, lang, false) { c ->
            "${name(c, p)}, ${c.getString(if (days == 1) R.string.today else R.string.week)}: ${c.getString(R.string.nothing_expected)}"
        })
        val texts = eventful.mapIndexed { i, day ->
            both(context, lang, false) { c ->
                val place = if (i == 0) "${name(c, p)}, " else ""
                val lines = lines(c, day, f.offsetSeconds).joinToString(" ") { if (it.risk) "${c.getString(R.string.high_risk)}: ${it.text}" else it.text }
                "$place${dayName(c, day.epochDay, f.localEpochDay(nowSec))}: $lines"
            }
        }
        return if (eventful.size == all.size) texts else texts + both(context, lang, false) { it.getString(R.string.nothing_else) }
    }

    // --- times at the place, written as the language of the context does

    private fun locale(c: Context) = c.resources.configuration.locales[0]

    private fun at(time: Long, offsetSeconds: Int): OffsetDateTime =
        Instant.ofEpochSecond(time).atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds))

    /** "4 PM", and in the other languages "4 in the evening", because it is mostly heard and that is how people say it. */
    fun clock(c: Context, time: Long, offsetSeconds: Int): String {
        val t = at(time, offsetSeconds)
        val part = when (t.hour) {
            in 0..3 -> R.string.part_early
            in 4..11 -> R.string.part_morning
            in 12..15 -> R.string.part_noon
            in 16..17 -> R.string.part_afternoon
            in 18..19 -> R.string.part_evening
            else -> R.string.part_night
        }
        val hour = (t.hour + 11) % 12 + 1
        val number = if (t.minute == 0) "$hour" else "$hour:${t.minute.toString().padStart(2, '0')}"
        return c.getString(R.string.clock, c.getString(part), number).replace(' ', '\u00A0') // in one piece on the screen
    }

    /** With the day of the week, unless it is today. */
    fun dayAndClock(c: Context, time: Long, offsetSeconds: Int, nowSec: Long): String {
        val t = at(time, offsetSeconds)
        val clock = clock(c, time, offsetSeconds)
        return if (t.toLocalDate() == at(nowSec, offsetSeconds).toLocalDate()) clock
            else "${t.format(DateTimeFormatter.ofPattern("EEEE", locale(c)))} $clock"
    }
}
