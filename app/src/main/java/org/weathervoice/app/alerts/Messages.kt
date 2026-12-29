package org.weathervoice.app.alerts

import android.content.Context
import org.json.JSONObject
import org.weathervoice.app.R
import org.weathervoice.app.core.Alert
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Condition
import org.weathervoice.app.core.Due
import org.weathervoice.app.core.Event
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.Hour
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.Moment
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.Sky
import org.weathervoice.app.data.Lang
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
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
        // What counts is the next half day: a dry spell may last beyond the forecast.
        val from = maxOf(nowSec, d.event.start)
        val hours = d.event.hours.filter { it.time + 3600 > from && it.time < from + 12 * 3600 }.ifEmpty { d.event.hours }
        val said = both(context, lang, false) { c ->
            val what = a.conditions.filter { x -> hours.any(x::holds) }.joinToString(", ") { describe(c, it, hours) }
            val weather = when (d.moment) {
                Moment.BEFORE -> c.getString(R.string.say_before, name(c, p), inHours(c, d.event.start - nowSec), what)
                Moment.START -> c.getString(R.string.say_now, name(c, p), what)
                Moment.END -> c.getString(R.string.say_end, name(c, p), what)
                Moment.EVENING -> c.getString(R.string.say_evening, name(c, p), clock(c, d.event.start, offsetSeconds), what)
            }
            val own = a.message.trim().let { if (it.isNotEmpty() && it.last().isLetterOrDigit()) "$it." else it }
            "$own $weather".trim()
        }
        return said.copy(always = a.important)
    }

    /** What the alert sounds like, with weather that just sets it off. */
    fun example(context: Context, lang: Lang, p: Place, a: MyAlert, nowSec: Long): Utterance {
        fun value(m: Measure) = a.conditions.firstOrNull { it.measure == m }?.value?.toDouble() ?: Double.NaN
        val start = nowSec + maxOf(a.hoursBefore, 1) * 3600L
        val hour = Hour(
            start, value(Measure.TEMPERATURE), value(Measure.RAIN_CHANCE), value(Measure.RAIN_AMOUNT),
            a.conditions.firstNotNullOfOrNull { it.skies.firstOrNull() }?.code ?: -1,
            value(Measure.GUST), value(Measure.UV), value(Measure.AIR), value(Measure.HUMIDITY),
        )
        return mine(context, lang, p, a, Due(Moment.BEFORE, Event(start, start + 3600, listOf(hour), false)), 0, nowSec)
    }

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

    /** A time at the place, written as the language of [c] does. */
    fun clock(c: Context, time: Long, offsetSeconds: Int): String =
        Instant.ofEpochSecond(time).atOffset(ZoneOffset.ofTotalSeconds(offsetSeconds)).toLocalTime()
            .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(c.resources.configuration.locales[0]))
}
