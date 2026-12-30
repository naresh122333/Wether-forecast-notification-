package org.weathervoice.app.alerts

import android.content.Context
import org.weathervoice.app.R
import org.weathervoice.app.core.DailySchedule
import org.weathervoice.app.core.Dangers
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.News
import org.weathervoice.app.core.Place
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.ZoneId

/**
 * When something is next due, if the forecast stays as it is. The closed app wakes up for it; the regular checks in between
 * only serve to notice that the forecast has changed.
 */
object Planner {
    class Next(val atMs: Long, val what: (Context) -> String)

    /** The next moment at which a check is worth its while for any place. */
    fun wakeUp(store: Store, nowMs: Long): Long? =
        store.places().flatMap { p -> listOfNotNull(daily(p, nowMs), ahead(store, p, nowMs).firstOrNull()?.let { (at, _) -> at * 1000 }) }.minOrNull()

    /** The next notification about a place. */
    fun next(store: Store, p: Place, nowMs: Long): Next? {
        val alert = ahead(store, p, nowMs).firstOrNull { (_, news) -> news.isNotEmpty() }
            ?.let { (at, news) -> Next(at * 1000) { name(it, news.first()) } }
        val daily = daily(p, nowMs)?.let { at -> Next(at) { it.getString(R.string.daily_forecast) } }
        return listOfNotNull(alert, daily).minByOrNull { it.atMs }
    }

    private fun daily(p: Place, nowMs: Long) =
        if (p.rules.dailyOn) DailySchedule.next(p.rules.dailyTimes, nowMs, ZoneId.systemDefault()) else null

    private fun ahead(store: Store, p: Place, nowMs: Long): Sequence<Pair<Long, List<News>>> {
        val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return emptySequence()
        return store.lookout(p).ahead(f, store.memory(p.id), nowMs / 1000, ZoneId.systemDefault())
    }

    private fun name(c: Context, n: News) = when (n) {
        is News.OfDanger -> name(c, n.danger)
        is News.OfMine -> name(c, n.alert)
        is News.OfLimit -> c.getString(Messages.title(n.found.alert.type))
    }

    /** What an own alert or danger is called on the screens. */
    fun name(c: Context, a: MyAlert) =
        if (Dangers.isReadyMade(a.id)) c.getString(Messages.title(a)) else a.message.ifEmpty { Messages.summary(c, a) }
}
