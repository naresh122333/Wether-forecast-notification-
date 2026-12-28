package org.weathervoice.app.ui

import android.app.AlertDialog
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.widget.EditText
import android.widget.LinearLayout
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.core.Limit
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.Rules
import org.weathervoice.app.data.Weather

/** One place: its name and when to be told about it. Every change is saved at once. */
class PlaceActivity : BaseActivity() {
    private lateinit var placeId: String

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        placeId = intent.getStringExtra(ID).orEmpty()
        draw()
    }

    private fun draw() {
        val p = store.place(placeId) ?: return finish()
        val r = p.rules
        screen(Messages.name(this, p), back = true) {
            wide(button(getString(R.string.listen_now)) { listen() })
            card {
                addView(label(getString(R.string.place_name), 14f, soft = true))
                addView(nameField(p))
            }
            card {
                addView(toggle(getString(R.string.daily_forecast), null, r.dailyOn) { on ->
                    saveDaily { it.copy(dailyOn = on) }
                    draw()
                })
                if (r.dailyOn) {
                    r.dailyTimes.sorted().forEach { t ->
                        addView(row {
                            addView(label(clock(t), 20f, bold = true), weight())
                            addView(textButton("✕", R.color.ink_soft) { removeTime(t) }.apply {
                                contentDescription = getString(R.string.remove_time, clock(t))
                            })
                        })
                    }
                    addView(textButton(getString(R.string.add_time)) {
                        pickTime(7 * 60) { t ->
                            saveDaily { it.copy(dailyTimes = (it.dailyTimes + t).distinct()) }
                            draw()
                        }
                    })
                }
            }
            card {
                addView(stepper(getString(R.string.lead), r.leadHours, 1..12, 1) { v -> save { it.copy(leadHours = v) } })
            }
            limit(R.string.rain_storms, R.string.rain_min, r.rain, 10..100, 10) { rules, l -> rules.copy(rain = l) }
            limit(R.string.heat, R.string.hot_above, r.hot, 15..55, 1) { rules, l -> rules.copy(hot = l) }
            limit(R.string.cold, R.string.cold_below, r.cold, -30..30, 1) { rules, l -> rules.copy(cold = l) }
            limit(R.string.wind, R.string.wind_above, r.wind, 10..150, 5) { rules, l -> rules.copy(wind = l) }
            limit(R.string.uv, R.string.uv_above, r.uv, 1..15, 1) { rules, l -> rules.copy(uv = l) }
            limit(R.string.air, R.string.aqi_above, r.aqi, 50..500, 25) { rules, l -> rules.copy(aqi = l) }
            wide(textButton(getString(R.string.delete_place), R.color.danger) { confirmDelete(p) }, top = 20)
        }
    }

    private fun LinearLayout.limit(
        title: Int, valueTitle: Int, l: Limit, range: IntRange, step: Int, put: (Rules, Limit) -> Rules,
    ) = card {
        var now = l
        fun set(next: Limit) { now = next; save { put(it, next) } }
        addView(toggle(getString(title), null, l.on) { on -> set(now.copy(on = on)); draw() })
        if (l.on) addView(stepper(getString(valueTitle), l.value, range, step) { set(now.copy(value = it)) })
    }

    private fun nameField(p: Place) = EditText(this).apply {
        setText(p.name)
        hint = getString(if (p.isCurrent) R.string.current_location else R.string.search_hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        minHeight = dp(48)
        setTextColor(getColor(R.color.ink))
        setHintTextColor(getColor(R.color.ink_soft))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable) {
                val name = s.toString().trim()
                // A searched place cannot be left nameless; it keeps its last name.
                if (name.isNotEmpty() || p.isCurrent) store.update(placeId) { it.copy(name = name) }
            }
        })
    }

    private fun save(change: (Rules) -> Rules) {
        store.update(placeId) { it.copy(rules = change(it.rules)) }
        store.clearLedger(placeId) // new limits deserve a fresh look
    }

    private fun saveDaily(change: (Rules) -> Rules) {
        store.update(placeId) { it.copy(rules = change(it.rules)) }
        store.setLastDaily(placeId, System.currentTimeMillis()) // a time already past today waits for tomorrow
        Scheduler.scheduleNextDaily(this)
    }

    private fun removeTime(t: Int) = confirm(getString(R.string.remove_time, clock(t))) {
        saveDaily { it.copy(dailyTimes = it.dailyTimes - t) }
        draw()
    }

    private fun confirmDelete(p: Place) = confirm(getString(R.string.delete_confirm, Messages.name(this, p))) {
        store.remove(placeId)
        Scheduler.ensure(this)
        finish()
    }

    private fun confirm(question: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(question)
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.ok)) { _, _ -> yes() }
            .show()
    }

    private fun listen() {
        val p = store.place(placeId) ?: return
        background({
            val here = Weather.locate(this, store, p)
            val f = Weather.cached(store, placeId, 30 * 60_000L)
                ?: (if (here.hasPosition) Weather.refresh(store, here) else null)
                ?: Weather.cached(store, placeId, 6 * 3600_000L)
            f?.let { Messages.daily(this, store.language, here, it, System.currentTimeMillis() / 1000) }
        }) { said ->
            if (said == null) toast(R.string.network_error)
            else VoiceService.start(this, VoiceService.SPEAK_NOW, listOf(said))
        }
    }

    companion object { const val ID = "id" }
}
