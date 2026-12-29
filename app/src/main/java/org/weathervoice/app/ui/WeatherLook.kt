package org.weathervoice.app.ui

import org.weathervoice.app.R
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Condition
import org.weathervoice.app.core.Fact
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.MyAlert

/** What kinds of weather look like: coloured pictures for the sky, and line icons for lists and buttons. */
object WeatherLook {
    fun isNight(f: Forecast, time: Long) = f.localHour(time) !in 6..18

    fun picture(code: Int, night: Boolean) = when (code) {
        0, 1 -> if (night) R.drawable.wx_clear_night else R.drawable.wx_clear_day
        2 -> if (night) R.drawable.wx_partly_night else R.drawable.wx_partly_day
        45, 48 -> R.drawable.wx_fog
        in 51..57 -> R.drawable.wx_drizzle
        in 61..67, in 80..82 -> R.drawable.wx_rain
        in 71..77, 85, 86 -> R.drawable.wx_snow
        in 95..99 -> R.drawable.wx_storm
        else -> R.drawable.wx_cloudy
    }

    /** The colours of the sky, from top to bottom. */
    fun sky(code: Int, night: Boolean, temp: Double = Double.NaN): Pair<Int, Int> = when {
        code >= 95 -> R.color.sky_storm_top to R.color.sky_storm_bottom
        code >= 51 -> R.color.sky_rain_top to R.color.sky_rain_bottom
        code >= 3 || code < 0 -> R.color.sky_cloud_top to R.color.sky_cloud_bottom
        night -> R.color.sky_night_top to R.color.sky_night_bottom
        temp >= 40 -> R.color.sky_heat_top to R.color.sky_heat_bottom
        else -> R.color.sky_day_top to R.color.sky_day_bottom
    }

    fun icon(t: AlertType) = when (t) {
        AlertType.STORM, AlertType.RAIN -> R.drawable.ic_rain
        AlertType.HOT -> R.drawable.ic_heat
        AlertType.COLD -> R.drawable.ic_cold
        AlertType.WIND -> R.drawable.ic_wind
        AlertType.UV -> R.drawable.ic_sun
        AlertType.AQI -> R.drawable.ic_air
    }

    fun icon(f: Fact) = icon(f.measure, f.above, f.value)

    fun icon(c: Condition) = icon(c.measure, c.above, c.skies.maxOfOrNull { it.code } ?: -1)

    /** For the first condition, which is the one that people name first. */
    fun icon(a: MyAlert) = a.conditions.firstOrNull()?.let(::icon) ?: if (a.highRisk) R.drawable.ic_risk else R.drawable.ic_bell

    private fun icon(m: Measure, above: Boolean, code: Int) = when (m) {
        Measure.WEATHER -> when (code) {
            in 0..2 -> R.drawable.ic_sun
            45, 48 -> R.drawable.ic_fog
            in 51..57 -> R.drawable.ic_drizzle
            in 61..67, in 80..82 -> R.drawable.ic_rain
            in 71..77, 85, 86 -> R.drawable.ic_snow
            in 95..99 -> R.drawable.ic_storm
            else -> R.drawable.ic_cloud
        }
        Measure.TEMPERATURE -> if (above) R.drawable.ic_heat else R.drawable.ic_cold
        Measure.HUMIDITY -> R.drawable.ic_humidity
        Measure.RAIN_CHANCE -> R.drawable.ic_umbrella
        Measure.RAIN_AMOUNT -> R.drawable.ic_amount
        Measure.GUST -> R.drawable.ic_wind
        Measure.UV -> R.drawable.ic_sun
        Measure.AIR -> R.drawable.ic_air
    }
}
