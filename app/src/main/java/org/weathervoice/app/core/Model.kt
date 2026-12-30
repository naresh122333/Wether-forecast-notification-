package org.weathervoice.app.core

import org.json.JSONArray
import org.json.JSONObject

enum class AlertType { STORM, RAIN, HOT, COLD, WIND, UV, AQI }

/** An alert the user can switch on, with the value that triggers it. */
data class Limit(val on: Boolean, val value: Int, val aloud: Boolean = true) {
    fun toJson(): JSONObject = JSONObject().put("on", on).put("value", value).put("aloud", aloud)

    companion object {
        fun from(o: JSONObject?, default: Limit) =
            if (o == null) default else Limit(o.optBoolean("on", default.on), o.optInt("value", default.value), o.optBoolean("aloud", true))
    }
}

/** Alert settings of one place. Daily times are minutes after midnight, phone time. */
data class Rules(
    val dailyOn: Boolean = true,
    val dailyTimes: List<Int> = listOf(7 * 60),
    val dailyAloud: Boolean = true,
    val leadHours: Int = 3,
    val rain: Limit = Limit(true, 50),
    val hot: Limit = Limit(true, 40),
    val cold: Limit = Limit(false, 10),
    val wind: Limit = Limit(true, 50),
    val uv: Limit = Limit(false, 8),
    val aqi: Limit = Limit(false, 200),
    /** From what chance of rain on it is read aloud. Slighter rain, if it is told at all, is only shown. */
    val rainVoiceAt: Int = 1,
    /** Rain and storms in a few words. */
    val shortRain: Boolean = false,
) {
    /** From this chance on, rain is likely. */
    val likelyAt get() = maxOf(rain.value, if (rain.aloud) rainVoiceAt else 0)

    /** Whether slighter rain is told as well, but more quietly. */
    val tellsSlightRain get() = likelyAt > rain.value

    fun limit(t: AlertType) = when (t) {
        AlertType.STORM, AlertType.RAIN -> rain
        AlertType.HOT -> hot
        AlertType.COLD -> cold
        AlertType.WIND -> wind
        AlertType.UV -> uv
        AlertType.AQI -> aqi
    }

    fun toJson(): JSONObject = JSONObject()
        .put("dailyOn", dailyOn)
        .put("dailyTimes", JSONArray(dailyTimes))
        .put("dailyAloud", dailyAloud)
        .put("leadHours", leadHours)
        .put("rain", rain.toJson()).put("hot", hot.toJson()).put("cold", cold.toJson())
        .put("wind", wind.toJson()).put("uv", uv.toJson()).put("aqi", aqi.toJson())
        .put("rainVoiceAt", rainVoiceAt).put("shortRain", shortRain)

    companion object {
        fun from(o: JSONObject): Rules {
            val d = Rules()
            val times = o.optJSONArray("dailyTimes")
            return Rules(
                dailyOn = o.optBoolean("dailyOn", d.dailyOn),
                dailyTimes = times?.let { a -> List(a.length()) { a.getInt(it) } } ?: d.dailyTimes,
                dailyAloud = o.optBoolean("dailyAloud", d.dailyAloud),
                leadHours = o.optInt("leadHours", d.leadHours),
                rain = Limit.from(o.optJSONObject("rain"), d.rain),
                hot = Limit.from(o.optJSONObject("hot"), d.hot),
                cold = Limit.from(o.optJSONObject("cold"), d.cold),
                wind = Limit.from(o.optJSONObject("wind"), d.wind),
                uv = Limit.from(o.optJSONObject("uv"), d.uv),
                aqi = Limit.from(o.optJSONObject("aqi"), d.aqi),
                rainVoiceAt = o.optInt("rainVoiceAt", d.rainVoiceAt).coerceIn(1, 100),
                shortRain = o.optBoolean("shortRain", d.shortRain),
            )
        }
    }
}

data class Place(
    val id: String,
    /** Empty for the current location until the user names it. */
    val name: String,
    val lat: Double,
    val lon: Double,
    val isCurrent: Boolean = false,
    val rules: Rules = Rules(),
) {
    /** The current location has no coordinates until the phone first reports them. */
    val hasPosition get() = !lat.isNaN() && !lon.isNaN()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("isCurrent", isCurrent).put("rules", rules.toJson())
        .apply { if (hasPosition) put("lat", lat).put("lon", lon) }

    companion object {
        fun from(o: JSONObject) = Place(
            o.getString("id"), o.optString("name"), o.optDouble("lat"), o.optDouble("lon"),
            o.optBoolean("isCurrent"), Rules.from(o.optJSONObject("rules") ?: JSONObject()),
        )
    }
}

data class GeoResult(val name: String, val region: String, val lat: Double, val lon: Double)

/** Missing readings are NaN, so every comparison with them is false. Times are epoch seconds. */
data class Hour(
    val time: Long,
    val temp: Double = Double.NaN,
    val rainChance: Double = Double.NaN,
    val rainMm: Double = Double.NaN,
    val code: Int = -1,
    val gust: Double = Double.NaN,
    val uv: Double = Double.NaN,
    val aqi: Double = Double.NaN,
    val humidity: Double = Double.NaN,
)

data class Day(val epochDay: Long, val code: Int, val high: Double, val low: Double, val rainChance: Double)

/** Some hours in one: the temperature at their beginning, the worst weather and the highest chance of rain in them. */
data class Step(val time: Long, val temp: Double, val code: Int, val rainChance: Double)

/** From [start] up to [end], in epoch seconds. */
data class Period(val start: Long, val end: Long) {
    /** Whether both are about the same weather: they overlap, or there is hardly a pause between them. */
    fun meets(o: Period) = start <= o.end + 3600 && o.start <= end + 3600
}

/** The stretches of time for which something [holds]. A pause of a single hour does not end one. */
fun List<Hour>.runs(holds: (Hour) -> Boolean): List<List<Hour>> {
    val runs = ArrayList<MutableList<Hour>>()
    for (h in this) {
        if (!holds(h)) continue
        val run = runs.lastOrNull()
        if (run != null && h.time - run.last().time <= 2 * 3600) run += h else runs += mutableListOf(h)
    }
    return runs
}

data class Forecast(val offsetSeconds: Int, val hours: List<Hour>, val days: List<Day>) {
    /** How it goes on from the next full hour: up to [count] steps of [length] hours. */
    fun steps(nowSec: Long, count: Int, length: Int): List<Step> = hours.filter { it.time > nowSec && !it.temp.isNaN() }.chunked(length).take(count).map { h ->
        Step(h[0].time, h[0].temp, h.maxOf { it.code }, h.map { it.rainChance }.filterNot { it.isNaN() }.maxOrNull() ?: Double.NaN)
    }

    fun hourAt(nowSec: Long): Hour? = hours.lastOrNull { it.time <= nowSec }?.takeIf { nowSec - it.time < 7200 }
    fun localEpochDay(nowSec: Long): Long = Math.floorDiv(nowSec + offsetSeconds, 86400L)
    fun localHour(nowSec: Long): Int = (Math.floorMod(nowSec + offsetSeconds, 86400L) / 3600).toInt()
}
