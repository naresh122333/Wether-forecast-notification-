package org.weathervoice.app.ui

import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.StopReceiver
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.RiskRules
import org.weathervoice.app.core.RiskStep
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.Instant
import java.time.ZoneId

class MainActivity : BaseActivity() {
    private var voiceMissing = false
    private var refreshing = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        Notifier.createChannels(this)
        if (!store.languageChosen) askLanguage()
    }

    override fun onResume() {
        super.onResume()
        Scheduler.ensure(this)
        draw()
        refresh(force = false)
        background({ Setup.voiceInstalled(this, store.language) }) { installed ->
            if (voiceMissing == installed) {
                voiceMissing = !installed
                redrawSoon()
            }
        }
    }

    override fun onNewWeather() = draw()

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) = draw()

    private fun askLanguage() {
        AlertDialog.Builder(this)
            .setTitle("Language · भाषा")
            .setCancelable(false)
            .setItems(Lang.entries.map { it.label }.toTypedArray()) { _, i ->
                store.language = Lang.entries[i]
                store.languageChosen = true
                recreate()
            }.show()
    }

    private fun draw() {
        val places = store.places()
        val action = if (places.isEmpty()) null else iconButton(R.drawable.ic_refresh, getString(R.string.refresh)) { refresh(force = true) }
        screen(getString(R.string.app_name), back = false, action) {
            wide(waiting().apply { if (!refreshing) visibility = View.INVISIBLE }, top = 0) // always there, so that nothing moves
            if (places.isEmpty()) welcome() else home(places)
            if (places.isNotEmpty()) wide(label(listOfNotNull(getString(R.string.auto_refresh), lastCheck()).joinToString(" "), 13f, soft = true), top = 20)
            wide(label(getString(R.string.attribution), 13f, soft = true).apply {
                minHeight = dp(48)
                pressable()
                setOnClickListener { Setup.open(this@MainActivity, Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"))) }
            }, top = 12)
        }
    }

    /** Tells whether the phone lets the closed app work. */
    private fun lastCheck(): String? {
        val at = store.lastCheck.takeIf { it > 0 } ?: return null
        val offset = ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(at)).totalSeconds
        return getString(R.string.last_check, Messages.dayAndClock(this, at / 1000, offset, System.currentTimeMillis() / 1000))
    }

    private fun LinearLayout.welcome() {
        sky(WeatherLook.sky(0, night = false)) {
            addView(icon(R.drawable.wx_partly_day, null, 120))
            wide(label(getString(R.string.empty_title), 24f, bold = true, color = R.color.on_sky), top = 8)
            wide(label(getString(R.string.empty_body), color = R.color.on_sky_soft), top = 6)
        }
        wide(button(getString(R.string.add_place), R.drawable.ic_add) { open(SearchActivity::class.java) }, top = 16)
        wide(button(getString(R.string.settings), R.drawable.ic_settings, primary = false) { open(SettingsActivity::class.java) })
    }

    private fun LinearLayout.home(places: List<Place>) {
        places.forEach { dangerCards(it) }
        val missing = Setup.missing(this@MainActivity, store, voiceMissing)
        if (missing.isNotEmpty()) setupCard(missing)
        places.forEachIndexed { i, p ->
            weatherCard(p, full = i == 0) { startActivity(Intent(this@MainActivity, PlaceActivity::class.java).putExtra(PlaceActivity.ID, p.id)) }
        }
        wide(button(getString(R.string.listen_title), R.drawable.ic_listen) { open(ListenActivity::class.java) }, top = 16)
        pair(
            tile(getString(R.string.my_alerts), R.drawable.ic_bell) { open(MyAlertsActivity::class.java) },
            tile(getString(R.string.high_risk), R.drawable.ic_risk, Tint.DANGER) {
                startActivity(Intent(this@MainActivity, MyAlertsActivity::class.java).putExtra(MyAlertsActivity.RISK, true))
            },
        )
        pair(
            tile(getString(R.string.add_place), R.drawable.ic_add) { open(SearchActivity::class.java) },
            tile(getString(R.string.settings), R.drawable.ic_settings) { open(SettingsActivity::class.java) },
        )
    }

    private fun open(screen: Class<*>) = startActivity(Intent(this, screen))

    /** What reminders are going on about, with a way to end them. */
    private fun LinearLayout.dangerCards(p: Place) {
        val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return
        val nowSec = System.currentTimeMillis() / 1000
        for (danger in store.dangers()) {
            val event = RiskRules.active(danger, f, store.risk(danger.id, p.id), nowSec) ?: continue
            val said = Messages.risk(context, store.language, p, danger, RiskStep(null, event, null), f.offsetSeconds, nowSec)
            card(R.color.danger_card) {
                addView(row {
                    addView(icon(WeatherLook.icon(danger), R.color.on_danger, 32))
                    space(12)
                    addView(label(getString(Messages.title(danger)), 20f, bold = true, color = R.color.on_danger).asHeading(), weight())
                })
                wide(label(said.text, color = R.color.on_danger), top = 6)
                wide(outlined(getString(R.string.stop_reminders), R.color.on_danger, R.drawable.ic_silent) {
                    StopReceiver.stopReminders(context, Store.riskKey(danger.id, p.id)) // the card goes with the change in the store
                })
            }
        }
    }

    private fun LinearLayout.setupCard(steps: List<Setup.Step>) = card(R.color.warn_bg) {
        addView(heading(getString(R.string.setup_title), R.drawable.ic_fix, R.color.warn_ink))
        for (s in steps) {
            val fix = outlined(getString(R.string.fix), R.color.warn_ink) { s.fix() }
            fix.contentDescription = "${getString(R.string.fix)}: ${s.title}"
            if (enlarged) {
                wide(label(s.title))
                wide(fix, top = 8)
            } else wide(row {
                addView(label(s.title).apply { setPadding(0, 0, dp(12), 0) }, weight())
                addView(fix)
            }, top = 8)
        }
    }

    /** Updates what is on screen. Alerts are left to the background check. */
    private fun refresh(force: Boolean, except: Set<String> = emptySet()) {
        val stale = store.places().filter { it.id !in except && (force || Weather.cached(store, it.id, 15 * 60_000L) == null) }
        if (refreshing || stale.isEmpty()) return
        refreshing = true
        draw()
        background({
            val ready = stale.map { Weather.locate(this, store, it) }.filter { it.hasPosition }
            val got = Weather.upToDate(store, ready, if (force) 0 else 15 * 60_000L).size
            Scheduler.scheduleNext(applicationContext) // for the new forecast, even if the app has been closed meanwhile
            ready.size - got
        }) { failed ->
            refreshing = false
            if (failed > 0 && force) toast(R.string.network_error)
            redrawSoon()
            // A place added while this was running.
            refresh(force = false, except = except + stale.map { it.id })
        }
    }
}
