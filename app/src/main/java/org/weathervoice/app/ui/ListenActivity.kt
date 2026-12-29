package org.weathervoice.app.ui

import android.os.Bundle
import android.widget.LinearLayout
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Speaker
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.core.Outlook
import org.weathervoice.app.core.Place
import org.weathervoice.app.data.Weather

/** At what times the weather that the user has switched on is expected, today or in the next 7 days: to hear and to read. */
class ListenActivity : BaseActivity() {
    private var days = 1
    private var stopWatchingSpeaker = {}

    private fun places(): List<Place> = store.places().filter { p -> intent.getStringExtra(PlaceActivity.ID).let { it == null || it == p.id } }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        days = state?.getInt(DAYS) ?: 1
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putInt(DAYS, days)
    }

    override fun onResume() {
        super.onResume()
        stopWatchingSpeaker = Speaker.watch { runOnUiThread { if (!isDestroyed) redrawSoon() } }
        draw()
        refresh()
    }

    override fun onPause() {
        stopWatchingSpeaker()
        if (isFinishing) Speaker.stopAnswer()
        super.onPause()
    }

    override fun onNewWeather() = draw()

    private fun draw() = screen(getString(R.string.listen_title), back = true) {
        wide(label(getString(R.string.listen_intro), soft = true), top = 0)
        pair(
            button(getString(R.string.today), primary = days == 1) { listen(1) },
            button(getString(R.string.week), primary = days == WEEK) { listen(WEEK) },
        )
        if (Speaker.isSpeaking) wide(button(getString(R.string.action_stop), primary = false) { Speaker.stop() })
        places().forEach { placeCard(it) }
    }

    private fun LinearLayout.placeCard(p: Place) = card {
        addView(label(Messages.name(context, p), 18f, bold = true))
        val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS)
        if (f == null) {
            addView(label(getString(R.string.no_data), soft = true))
            return@card
        }
        val nowSec = System.currentTimeMillis() / 1000
        val all = Outlook.days(store.switchedOn(p), f, nowSec, days)
        val eventful = all.filter { it.spans.isNotEmpty() }
        for (day in eventful) {
            addView(label(Messages.dayName(context, day.epochDay, f.localEpochDay(nowSec)), 15f, bold = true).apply { setPadding(0, dp(12), 0, 0) })
            for (line in Messages.lines(context, day, f.offsetSeconds)) {
                addView(label(if (line.risk) "${getString(R.string.high_risk)}: ${line.text}" else line.text).apply {
                    setPadding(0, dp(4), 0, 0)
                    if (line.risk) setTextColor(getColor(R.color.danger))
                })
            }
        }
        val nothing = if (eventful.isEmpty()) R.string.nothing_expected else R.string.nothing_else
        if (eventful.size < all.size) addView(label(getString(nothing), 15f, soft = true).apply { setPadding(0, dp(12), 0, 0) })
    }

    private fun listen(count: Int) {
        days = count
        draw()
        val nowSec = System.currentTimeMillis() / 1000
        val texts = places().flatMap { p ->
            val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return@flatMap emptyList()
            Messages.outlook(this, store.language, p, store.switchedOn(p), f, nowSec, count)
        }
        if (texts.isEmpty()) toast(R.string.no_data) else VoiceService.start(this, VoiceService.SPEAK_NOW, texts)
    }

    /** Also if the forecast at hand does not reach far enough: up to version 1.3 it covered three days. */
    private fun refresh() {
        val ends = System.currentTimeMillis() / 1000 + (WEEK - 2) * 86400L
        val old = places().filter { p ->
            val f = Weather.cached(store, p.id, 30 * 60_000L)
            p.hasPosition && (f == null || (f.hours.lastOrNull()?.time ?: 0) < ends)
        }
        if (old.isNotEmpty()) background({ Weather.upToDate(store, old, 0) }) { } // the screen is told by onNewWeather
    }

    private companion object {
        const val WEEK = 7
        const val DAYS = "days"
    }
}
