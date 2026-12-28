package org.weathervoice.app.alerts

import android.content.Context
import org.weathervoice.app.R
import org.weathervoice.app.core.AlertRules
import org.weathervoice.app.core.DailySchedule
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.ZoneId

/** One pass over all places: download, decide, notify. Returns what should be read aloud. */
object Checker {
    class Result(val speech: List<Utterance>, val needsRetry: Boolean)

    private const val USABLE_CACHE_MS = 6 * 3600_000L

    @Synchronized // the alarm and the regular check can overlap
    fun run(context: Context, nowMs: Long = System.currentTimeMillis()): Result {
        val store = Store(context)
        val lang = store.language
        val zone = ZoneId.systemDefault()
        val nowSec = nowMs / 1000
        val speech = ArrayList<Utterance>()
        var retry = false

        for (saved in store.places()) {
            val place = Weather.locate(context, store, saved)
            if (!place.hasPosition) continue
            val rules = place.rules
            val dailyDue = rules.dailyOn && DailySchedule.isDue(rules.dailyTimes, store.lastDaily(place.id, nowMs), nowMs, zone)

            val forecast = Weather.refresh(store, place) ?: Weather.cached(store, place.id, USABLE_CACHE_MS)
            if (forecast == null) {
                // Leaves "last daily" untouched, so a due forecast is still due on the retry.
                retry = true
                continue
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
        }
        // Warnings first.
        return Result(speech.sortedByDescending { it.severe }, retry)
    }
}
