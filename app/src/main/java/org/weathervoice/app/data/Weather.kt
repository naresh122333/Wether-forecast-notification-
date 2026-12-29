package org.weathervoice.app.data

import android.content.Context
import android.location.Geocoder
import android.os.SystemClock
import android.util.Log
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.GeoResult
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.OpenMeteo
import org.weathervoice.app.core.Place
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** Network access to the weather service. Call from a background thread. */
object Weather {
    private const val TAG = "Weather"

    /** Replaced in tests. */
    @Volatile var get: (String) -> String = ::httpGet

    /** The weather service knows few places by their Indian spelling, so the phone's own place finder fills in. */
    fun search(context: Context, query: String, lang: Lang): List<GeoResult> {
        var failure: IOException? = null
        val found = try {
            OpenMeteo.parseSearch(get(OpenMeteo.searchUrl(query, lang.code)))
        } catch (e: IOException) {
            failure = e
            emptyList()
        }
        if (found.isNotEmpty()) return found
        val more = searchWithPhone(context, query, lang)
        if (more.isEmpty() && failure != null) throw failure
        return more
    }

    private fun searchWithPhone(context: Context, query: String, lang: Lang): List<GeoResult> {
        if (!Geocoder.isPresent()) return emptyList()
        val found = try {
            @Suppress("DEPRECATION") // the replacement needs Android 13, and this already runs in the background
            Geocoder(context, lang.locale).getFromLocationName(query, 10).orEmpty()
        } catch (e: IOException) {
            Log.w(TAG, "The phone could not look up places", e)
            emptyList()
        }
        return found.filter { it.hasLatitude() && it.hasLongitude() }.map { a ->
            // The most exact name, unless it is a house number or a grid code such as 8H4X+2V.
            val name = a.featureName?.takeIf { n -> n.any(Char::isLetter) && '+' !in n } ?: a.locality ?: query
            val region = listOfNotNull(a.locality, a.subAdminArea, a.adminArea, a.countryName).distinct() - name
            GeoResult(name, region.joinToString(", "), a.latitude, a.longitude)
        }
    }

    /** Downloads and stores fresh weather, or returns null if that fails. */
    fun refresh(store: Store, place: Place): Forecast? = try {
        val raw = get(OpenMeteo.forecastUrl(place.lat, place.lon))
        val air = if (!needsAir(store, place)) null else try { // a second download, so only for those who use it
            get(OpenMeteo.airUrl(place.lat, place.lon))
        } catch (e: IOException) {
            Log.w(TAG, "No air quality this time", e)
            null
        }
        val parsed = OpenMeteo.parseForecast(raw, air)
        store.saveWeather(place.id, RawWeather(System.currentTimeMillis(), raw, air))
        parsed
    } catch (e: Exception) { // offline, or an answer that is not the expected JSON
        Log.w(TAG, "Weather download failed", e)
        null
    }

    private fun needsAir(store: Store, place: Place) =
        place.rules.aqi.on || store.alerts().any { it.on && it.appliesTo(place.id) && it.uses(Measure.AIR) }

    /**
     * Forecasts that are at most [maxAgeMs] old, by place id. Downloads what is missing, all places at once.
     * A place is left out if that fails or takes over 30 seconds, because alerts must not wait for a slow
     * connection. A late answer is still stored for the next time.
     */
    fun upToDate(store: Store, places: List<Place>, maxAgeMs: Long): Map<String, Forecast> {
        val found = ConcurrentHashMap<String, Forecast>()
        val end = SystemClock.elapsedRealtime() + 30_000
        places.map { p -> thread { (cached(store, p.id, maxAgeMs) ?: refresh(store, p))?.let { found[p.id] = it } } }
            .forEach { it.join((end - SystemClock.elapsedRealtime()).coerceAtLeast(1)) }
        return found.toMap()
    }

    fun cached(store: Store, id: String, maxAgeMs: Long): Forecast? {
        val w = store.weather(id) ?: return null
        if (System.currentTimeMillis() - w.fetchedMs !in 0..maxAgeMs) return null
        return OpenMeteo.parseForecast(w.forecast, w.air)
    }

    /** Refreshes the phone's position first if this place follows the phone. */
    fun locate(context: Context, store: Store, place: Place): Place {
        if (!place.isCurrent) return place
        val here = Locator.current(context) ?: return place
        if (place.hasPosition) {
            val moved = FloatArray(1)
            android.location.Location.distanceBetween(place.lat, place.lon, here.latitude, here.longitude, moved)
            // Somewhere else: the forecast and what was announced there say nothing about here.
            if (moved[0] > 30_000) store.forgetWeather(place.id)
        }
        store.update(place.id) { it.copy(lat = here.latitude, lon = here.longitude) }
        return store.place(place.id) ?: place
    }

    private class Refused(code: Int) : IOException("HTTP $code")

    /** Tries twice, because mobile connections drop out and some network addresses do not answer. */
    private fun httpGet(url: String): String = try {
        httpGetOnce(url)
    } catch (e: Refused) {
        throw e
    } catch (e: IOException) {
        httpGetOnce(url)
    }

    private fun httpGetOnce(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8_000
            c.readTimeout = 12_000
            if (c.responseCode != 200) throw Refused(c.responseCode)
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
    }
}
