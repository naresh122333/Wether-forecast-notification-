package org.weathervoice.app.alerts

import android.content.Context
import android.util.Log
import org.weathervoice.app.R
import org.weathervoice.app.core.AlertRules
import org.weathervoice.app.core.DailySchedule
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.MyAlertRules
import org.weathervoice.app.core.RiskRules
import org.weathervoice.app.core.covers
import org.weathervoice.app.core.isAloud
import org.weathervoice.app.core.isLikelyRain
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
        val dangers = store.dangers().filter { it.on }
        val onlyPlace = store.places().size < 2
        val places = store.places().map { Weather.locate(context, store, it) }.filter { it.hasPosition }
        val forecasts = Weather.upToDate(store, places, maxAgeMs)
        val warnings = ArrayList<() -> Unit>() // shown last, because Android puts the newest on top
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
                    if (rules.dailyAloud) speech += it
                }
            }
            store.setLastDaily(place.id, nowMs)

            // Dangers that are going on and own alerts of this very check, which built-in alerts would only repeat.
            val told = ArrayList<MyAlert>()
            for (danger in dangers) {
                if (!danger.appliesTo(place.id)) continue
                val step = store.stepRisk(danger.id, place.id) { RiskRules.step(danger, forecast, it, nowSec) }
                val ahead = step.state != null
                if (ahead) told += danger
                if (step.word == null) continue
                val said = Messages.risk(context, lang, place, danger, step, forecast.offsetSeconds, nowSec)
                val key = Store.riskKey(danger.id, place.id)
                warnings += { Notifier.show(context, key, Notifier.Kind.RISK, Messages.title(danger), said, reminds = ahead) }
                if (danger.aloud) speech += said
            }

            for (alert in mine) {
                if (!alert.appliesTo(place.id)) continue
                val before = store.told(alert.id, place.id)
                val due = MyAlertRules.due(alert, forecast, before, nowSec, clock.hour * 60 + clock.minute) ?: continue
                val said = Messages.mine(context, lang, place, alert, due, forecast.offsetSeconds, nowSec)
                Notifier.show(context, "mine:${alert.id}:${place.id}", Notifier.Kind.MINE, Messages.title(alert), said)
                if (alert.aloud) speech += said
                store.saveTold(alert.id, place.id, before.after(due, forecast.localEpochDay(nowSec)))
                told += alert
            }

            val ledger = store.ledger(place.id)
            for (alert in AlertRules.evaluate(forecast, rules, nowSec)) {
                val likely = alert.isLikelyRain(rules)
                if (!ledger.shouldSend(alert, nowSec, likely)) continue
                ledger.record(alert, nowSec, likely)
                val aloud = alert.isAloud(rules)
                // One notification for the same weather, unless this one would be heard and the other not.
                if (told.any { it.covers(alert.type) && (it.aloud || !aloud) && (it.highRisk || it.important || !alert.severe) }) continue
                val said = Messages.alert(context, lang, place, alert, nowSec, onlyPlace)
                val kind = when {
                    alert.severe -> Notifier.Kind.SEVERE
                    likely -> Notifier.Kind.LIKELY
                    else -> Notifier.Kind.ALERT
                }
                Notifier.show(context, "${alert.type}:${place.id}", kind, Messages.title(alert.type), said)
                if (aloud) speech += said
            }
            store.saveLedger(place.id, ledger)
        }
        warnings.forEach { it() }
        Log.i("Checker", "${places.size} places, ${forecasts.size} up to date, ${speech.size} to say")
        // Warnings first.
        return Result(speech.sortedByDescending { it.severe || it.always }, stale = forecasts.size < places.size)
    }
}
