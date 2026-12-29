package org.weathervoice.app.alerts

import android.content.Context
import android.util.Log
import org.weathervoice.app.R
import org.weathervoice.app.core.AlertRules
import org.weathervoice.app.core.DailySchedule
import org.weathervoice.app.core.MyAlertRules
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.LocalTime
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

        val clock = LocalTime.now(zone)
        val mine = store.alerts().filter { it.on }
        val places = store.places().map { Weather.locate(context, store, it) }.filter { it.hasPosition }
        val forecasts = Weather.upToDate(store, places, maxAgeMs)
        for (place in places) {
            val rules = place.rules
            val dailyDue = rules.dailyOn && DailySchedule.isDue(rules.dailyTimes, store.lastDaily(place.id, nowMs), nowMs, zone)

            val forecast = forecasts[place.id] ?: Weather.cached(store, place.id, USABLE_AGE_MS)
            if (forecast == null) {
                continue // "last daily" stays as it was, so a due forecast is still due once there is one
            }

            if (dailyDue) {
                Messages.daily(context, lang, place, forecast, nowSec)?.let {
                    Notifier.show(context, "daily:${place.id}", Notifier.Kind.DAILY, R.string.daily_forecast, it)
                    speech += it
                }
            }
            store.setLastDaily(place.id, nowMs)

            val ledger = store.ledger(place.id)
            for (alert in AlertRules.evaluate(forecast, rules, nowSec)) {
                if (!ledger.shouldSend(alert, nowSec)) continue
                val said = Messages.alert(context, lang, place, alert, nowSec)
                val kind = if (alert.severe) Notifier.Kind.SEVERE else Notifier.Kind.ALERT
                Notifier.show(context, "${alert.type}:${place.id}", kind, Messages.title(alert.type), said)
                speech += said
                ledger.record(alert, nowSec)
            }
            store.saveLedger(place.id, ledger)

            for (alert in mine) {
                if (!alert.appliesTo(place.id)) continue
                val told = store.told(alert.id, place.id)
                val due = MyAlertRules.due(alert, forecast, told, nowSec, clock.hour * 60 + clock.minute) ?: continue
                val said = Messages.mine(context, lang, place, alert, due, forecast.offsetSeconds, nowSec)
                Notifier.show(context, "mine:${alert.id}:${place.id}", Notifier.Kind.MINE, R.string.my_alert, said)
                speech += said
                store.saveTold(alert.id, place.id, told.after(due, forecast.localEpochDay(nowSec)))
            }
        }
        Log.i("Checker", "${places.size} places, ${forecasts.size} up to date, ${speech.size} to say")
        // Warnings first.
        return Result(speech.sortedByDescending { it.severe || it.always }, stale = forecasts.size < places.size)
    }
}
