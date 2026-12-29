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

    private fun draw() = screen(getString(R.string.app_name), back = false) {
        val places = store.places()
        wide(waiting().apply { if (!refreshing) visibility = View.INVISIBLE }, top = 0) // always there, so that nothing moves
        if (places.isEmpty()) {
            card {
                addView(label(getString(R.string.empty_title), 20f, bold = true))
                addView(label(getString(R.string.empty_body), soft = true).apply { setPadding(0, dp(6), 0, dp(4)) })
            }
        } else {
            val missing = Setup.missing(this@MainActivity, store, voiceMissing)
            if (missing.isNotEmpty()) setupCard(missing)
            places.forEach { dangerCards(it) }
            places.forEach { placeCard(it) }
        }
        val addPlace = button(getString(R.string.add_place), primary = places.isEmpty()) { open(SearchActivity::class.java) }
        val settings = button(getString(R.string.settings), primary = false) { open(SettingsActivity::class.java) }
        if (places.isEmpty()) {
            wide(addPlace, top = 16)
        } else {
            wide(button(getString(R.string.listen_title)) { open(ListenActivity::class.java) }, top = 16)
            pair(
                button(getString(R.string.my_alerts), primary = false) { open(MyAlertsActivity::class.java) },
                button(getString(R.string.high_risk), primary = false) {
                    startActivity(Intent(this@MainActivity, MyAlertsActivity::class.java).putExtra(MyAlertsActivity.RISK, true))
                },
            )
            pair(addPlace, button(getString(R.string.refresh), primary = false) { refresh(force = true) })
        }
        wide(settings)
        if (places.isNotEmpty()) wide(label(getString(R.string.auto_refresh), 13f, soft = true), top = 20)
        wide(label(getString(R.string.attribution), 13f, soft = true).apply {
            minHeight = dp(48)
            setOnClickListener { Setup.open(this@MainActivity, Intent(Intent.ACTION_VIEW, Uri.parse("https://open-meteo.com/"))) }
        }, top = 20)
    }

    private fun open(screen: Class<*>) = startActivity(Intent(this, screen))

    /** What reminders are going on about, with a way to end them. */
    private fun LinearLayout.dangerCards(p: Place) {
        val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return
        val nowSec = System.currentTimeMillis() / 1000
        for (danger in store.dangers()) {
            val event = RiskRules.active(danger, f, store.risk(danger.id, p.id), nowSec) ?: continue
            val said = Messages.risk(context, store.language, p, danger, RiskStep(null, event, null), f.offsetSeconds, nowSec)
            card(R.color.danger_bg) {
                addView(label(getString(Messages.title(danger)), 18f, bold = true).apply { setTextColor(getColor(R.color.danger)) })
                addView(label(said.text))
                addView(textButton(getString(R.string.stop_reminders)) {
                    StopReceiver.stopReminders(context, Store.riskKey(danger.id, p.id)) // the card goes with the change in the store
                })
            }
        }
    }

    private fun LinearLayout.setupCard(steps: List<Setup.Step>) = card(R.color.warn_bg) {
        addView(label(getString(R.string.setup_title), bold = true))
        steps.forEach { s ->
            addView(row {
                addView(label(s.title, 15f), weight())
                addView(textButton(getString(R.string.fix)) { s.fix() }.apply {
                    contentDescription = "${getString(R.string.fix)}: ${s.title}"
                })
            })
        }
    }

    private fun LinearLayout.placeCard(p: Place) = card(onClick = {
        startActivity(Intent(this@MainActivity, PlaceActivity::class.java).putExtra(PlaceActivity.ID, p.id))
    }) {
        addView(label(Messages.name(this@MainActivity, p), 18f, bold = true))
        val f = Weather.cached(store, p.id, 12 * 3600_000L)
        val nowSec = System.currentTimeMillis() / 1000
        val hour = f?.hourAt(nowSec)
        if (f == null || hour == null || hour.temp.isNaN()) {
            addView(label(getString(R.string.no_data), soft = true))
            return@card
        }
        addView(row {
            addView(label("${Messages.num(hour.temp)}°", 44f).apply { setPadding(0, 0, dp(16), 0) })
            addView(column {
                addView(label(getString(Messages.condition(hour.code)).replaceFirstChar { it.uppercase() }))
                f.days.firstOrNull { it.epochDay == f.localEpochDay(nowSec) }?.let { d ->
                    addView(label(getString(R.string.high_low, Messages.num(d.high), Messages.num(d.low)), 15f, soft = true))
                    addView(label(getString(R.string.rain_chance, Messages.num(d.rainChance)), 15f, soft = true))
                }
            }, weight())
        })
        store.weather(p.id)?.let { w ->
            val t = Instant.ofEpochMilli(w.fetchedMs).atZone(ZoneId.systemDefault())
            addView(label(getString(R.string.updated, clock(t.hour * 60 + t.minute)), 13f, soft = true))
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
            ready.size - Weather.upToDate(store, ready, if (force) 0 else 15 * 60_000L).size
        }) { failed ->
            refreshing = false
            Scheduler.scheduleNext(this) // the new forecast may bring a danger or an own alert before the next check
            if (failed > 0 && force) toast(R.string.network_error)
            redrawSoon()
            // A place added while this was running.
            refresh(force = false, except = except + stale.map { it.id })
        }
    }
}
