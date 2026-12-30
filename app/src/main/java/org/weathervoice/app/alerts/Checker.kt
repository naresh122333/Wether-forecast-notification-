package org.weathervoice.app.alerts

import android.content.Context
import android.util.Log
import org.weathervoice.app.R
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.DailySchedule
import org.weathervoice.app.core.Level
import org.weathervoice.app.core.News
import org.weathervoice.app.core.isAloud
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.ZoneId

/** One pass over all places: get the forecast, decide, notify. Returns what should be read aloud. */
object Checker {
    /** [stale] if some place had to make do with an older forecast, or none. */
    class Result(val speech: List<Utterance>, val stale: Boolean)

    /** The regular check brings new forecasts, unless the app has just been opened. */
    const val REGULAR_MAX_AGE_MS = 10 * 60_000L

    /** A daily forecast is read at its exact time from the last regular check, without waiting for the network. */
    const val DAILY_MAX_AGE_MS = 45 * 60_000L

    /** Better than silence without a connection, and enough for a phone that is offline all night. */
    const val USABLE_AGE_MS = 12 * 3600_000L

    @Synchronized // the alarm and the regular check can overlap
    fun run(context: Context, maxAgeMs: Long): Result {
        val nowMs = System.currentTimeMillis()
        val store = Store(context)
        val lang = store.language
        val zone = ZoneId.systemDefault()
        val nowSec = nowMs / 1000
        val speech = ArrayList<Utterance>()

        val onlyPlace = store.places().size < 2
        val places = store.places().map { Weather.locate(context, store, it) }.filter { it.hasPosition }
        val forecasts = Weather.upToDate(store, places, maxAgeMs)
        val warnings = ArrayList<() -> Unit>() // shown last, because Android puts the newest on top
        for (id in places.map { it.id }) {
            val place = store.place(id) ?: continue // it may have been changed or deleted while the forecast was on its way
            val rules = place.rules
            val dailyDue = rules.dailyOn && DailySchedule.isDue(rules.dailyTimes, store.lastDaily(place.id, nowMs), nowMs, zone)

            val forecast = forecasts[place.id] ?: Weather.cached(store, place.id, USABLE_AGE_MS)
            if (forecast == null) {
                continue // "last daily" stays as it was, so a due forecast is still due once there is one
            }

            if (dailyDue) {
                Messages.daily(context, lang, place, forecast, nowSec)?.let {
                    Notifier.show(context, "daily:${place.id}", Notifier.Kind.DAILY, R.string.daily_forecast, it)
                    if (rules.dailyAloud) speech += it
                }
            }
            store.setLastDaily(place.id, nowMs)

            val shown = HashSet<AlertType>()
            for (news in store.remember(place.id) { store.lookout(place).look(forecast, it, nowSec, zone) }) when (news) {
                is News.OfDanger -> {
                    val said = Messages.risk(context, lang, place, news.danger, news.step, forecast.offsetSeconds, nowSec)
                    warnings += {
                        Notifier.show(
                            context, Store.riskKey(news.danger.id, place.id), Notifier.Kind.RISK, Messages.title(news.danger), said,
                            reminds = news.step.state != null,
                        )
                    }
                    if (news.danger.aloud) speech += said
                }
                is News.OfMine -> {
                    val said = Messages.mine(context, lang, place, news.alert, news.due, forecast.offsetSeconds, nowSec)
                    Notifier.show(context, "mine:${news.alert.id}:${place.id}", Notifier.Kind.MINE, Messages.title(news.alert), said)
                    if (news.alert.aloud) speech += said
                }
                is News.OfLimit -> {
                    val alert = news.found.alert
                    val said = Messages.alert(context, lang, place, alert, nowSec, onlyPlace)
                    val kind = when (news.found.level) {
                        Level.SEVERE -> Notifier.Kind.SEVERE
                        Level.LIKELY -> Notifier.Kind.LIKELY
                        Level.USUAL -> Notifier.Kind.ALERT
                    }
                    // Two showers found at once are two notifications; later ones replace that of the first.
                    val tag = if (shown.add(alert.type)) "${alert.type}" else "${alert.type}${alert.time}"
                    Notifier.show(context, "$tag:${place.id}", kind, Messages.title(alert.type), said)
                    if (alert.isAloud(rules)) speech += said
                }
            }
        }
        warnings.forEach { it() }
        store.lastCheck = nowMs
        Log.i("Checker", "${places.size} places, ${forecasts.size} up to date, ${speech.size} to say")
        // Warnings first.
        return Result(speech.sortedByDescending { it.severe || it.always }, stale = forecasts.size < places.size)
    }
}
