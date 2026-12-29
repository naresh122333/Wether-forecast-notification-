package org.weathervoice.app.core

import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/** URLs and response parsing for open-meteo.com. No key; free for non-commercial use. */
object OpenMeteo {
    // Two decimals is about 1 km: finer than the forecast grid, and no more than the service needs to know.
    private fun at(lat: Double, lon: Double) = String.format(Locale.ROOT, "latitude=%.2f&longitude=%.2f", lat, lon)

    fun forecastUrl(lat: Double, lon: Double) = "https://api.open-meteo.com/v1/forecast?${at(lat, lon)}" +
        "&hourly=temperature_2m,relative_humidity_2m,precipitation_probability,precipitation,weather_code,wind_gusts_10m,uv_index" +
        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
        "&timezone=auto&timeformat=unixtime&forecast_days=3"

    fun airUrl(lat: Double, lon: Double) = "https://air-quality-api.open-meteo.com/v1/air-quality?${at(lat, lon)}" +
        "&hourly=us_aqi&timezone=auto&timeformat=unixtime&forecast_days=2"

    /** Names come back in [language] where the service knows them, otherwise in English. */
    fun searchUrl(query: String, language: String) = "https://geocoding-api.open-meteo.com/v1/search?count=10&format=json" +
        "&language=$language&name=" + URLEncoder.encode(query.trim(), "UTF-8")

    fun parseForecast(forecast: String, air: String?): Forecast {
        val root = JSONObject(forecast)
        val h = root.getJSONObject("hourly")
        val aqi = HashMap<Long, Double>()
        air?.let { JSONObject(it).optJSONObject("hourly") }?.let { a ->
            val t = a.getJSONArray("time")
            for (i in 0 until t.length()) aqi[t.getLong(i)] = a.num("us_aqi", i)
        }
        val times = h.getJSONArray("time")
        val hours = List(times.length()) { i ->
            val t = times.getLong(i)
            Hour(
                t, h.num("temperature_2m", i), h.num("precipitation_probability", i), h.num("precipitation", i),
                h.code(i), h.num("wind_gusts_10m", i), h.num("uv_index", i), aqi[t] ?: Double.NaN, h.num("relative_humidity_2m", i),
            )
        }
        val offset = root.optInt("utc_offset_seconds")
        val d = root.getJSONObject("daily")
        val dayTimes = d.getJSONArray("time")
        val days = List(dayTimes.length()) { i ->
            Day(
                Math.floorDiv(dayTimes.getLong(i) + offset, 86400L), d.code(i),
                d.num("temperature_2m_max", i), d.num("temperature_2m_min", i), d.num("precipitation_probability_max", i),
            )
        }
        return Forecast(offset, hours, days)
    }

    fun parseSearch(json: String): List<GeoResult> {
        val a = JSONObject(json).optJSONArray("results") ?: JSONArray()
        return List(a.length()) { i ->
            val o = a.getJSONObject(i)
            val region = listOf("admin2", "admin1", "country").map { o.optString(it) }.filter { it.isNotEmpty() }
            GeoResult(o.getString("name"), region.distinct().joinToString(", "), o.getDouble("latitude"), o.getDouble("longitude"))
        }
    }

    private fun JSONObject.num(key: String, i: Int) = optJSONArray(key)?.optDouble(i) ?: Double.NaN
    private fun JSONObject.code(i: Int) = optJSONArray("weather_code")?.optInt(i, -1) ?: -1
}
