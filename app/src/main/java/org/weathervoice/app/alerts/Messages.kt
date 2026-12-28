package org.weathervoice.app.alerts

import android.content.Context
import org.json.JSONObject
import org.weathervoice.app.R
import org.weathervoice.app.core.Alert
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.Place
import org.weathervoice.app.data.Lang
import kotlin.math.roundToInt

/** Text to speak, with English for phones that lack the chosen voice. */
data class Utterance(val text: String, val english: String, val severe: Boolean = false) {
    private fun encode() = JSONObject().put("t", text).put("e", english).put("s", severe).toString()

    companion object {
        private fun decode(s: String) = JSONObject(s).run { Utterance(getString("t"), getString("e"), getBoolean("s")) }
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
        val minutes = (a.time - nowSec) / 60
        return both(context, lang, a.severe) { c ->
            val start = when {
                minutes <= 60 -> c.getString(R.string.when_now)
                minutes < 90 -> c.getString(R.string.when_hour)
                else -> c.getString(R.string.when_hours, (minutes / 60.0).roundToInt().toString())
            }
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
}
