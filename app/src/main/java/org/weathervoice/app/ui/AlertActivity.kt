package org.weathervoice.app.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.core.Condition
import org.weathervoice.app.core.Dangers
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.Sky
import org.weathervoice.app.data.Weather
import java.util.UUID

/** One of the user's own alerts or a danger. Every change is saved at once; without a condition there is nothing to keep. */
class AlertActivity : BaseActivity() {
    private lateinit var alert: MyAlert
    private var expected: TextView? = null
    private val fetched = HashSet<Measure>()

    /** Of a ready-made danger, only the trigger value can be changed. */
    private val readyMade get() = Dangers.isReadyMade(alert.id)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        alert = state?.getString(DRAFT)?.let { MyAlert.from(JSONObject(it)) }
            ?: intent.getStringExtra(ID)?.let(store::alert)
            ?: UUID.randomUUID().toString().let { if (intent.getBooleanExtra(MyAlertsActivity.RISK, false)) Dangers.own(it) else MyAlert(it) }
        draw()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putString(DRAFT, alert.toJson().toString())
    }

    override fun onNewWeather() { expected?.text = whole(expectedText()) }

    /** When the chosen weather comes next, which shows whether the alert makes sense. */
    private fun expectedText() = next(alert) ?: noNext(alert)

    /** [redraw] only where the change shows or hides something, so that typing and plus and minus stay smooth. */
    private fun change(redraw: Boolean = true, how: (MyAlert) -> MyAlert) {
        alert = how(alert)
        save(alert)
        fetchWhatIsMissing()
        if (redraw) draw() else expected?.text = whole(expectedText())
    }

    private fun changeCondition(i: Int, redraw: Boolean = true, how: (Condition) -> Condition) =
        change(redraw) { a -> a.copy(conditions = a.conditions.mapIndexed { n, c -> if (n == i) how(c) else c }) }

    private fun heading() = when {
        alert.conditions.isNotEmpty() -> Messages.title(alert)
        alert.highRisk -> R.string.new_danger
        else -> R.string.new_alert
    }

    private fun draw() = screen(getString(heading()), back = true) {
        card {
            addView(heading(getString(R.string.conditions), R.drawable.ic_cloud))
            if (alert.conditions.isEmpty()) wide(label(getString(R.string.need_condition), soft = true), top = 8)
            alert.conditions.forEachIndexed { i, c -> condition(i, c) }
            if (!readyMade) wide(button(getString(R.string.add_condition), R.drawable.ic_add, primary = false) { addCondition() }, top = 14)
            if (alert.conditions.size > 1) {
                wide(choices(listOf(getString(R.string.match_all), getString(R.string.match_any)), if (alert.all) 0 else 1, beside = true) { i ->
                    change(redraw = false) { it.copy(all = i == 0) }
                })
            }
            expected = null
            if (alert.conditions.isNotEmpty()) {
                expected = label(expectedText(), 15f, soft = true)
                wide(row {
                    gravity = Gravity.TOP
                    addView(icon(R.drawable.ic_calendar, R.color.ink_soft, 18))
                    space(10)
                    addView(expected, weight())
                })
            }
        }
        val places = store.places()
        if (places.size > 1) card {
            addView(heading(getString(R.string.for_place), R.drawable.ic_place))
            val names = listOf(getString(R.string.all_places)) + places.map { Messages.name(context, it) }
            addView(choices(names, places.indexOfFirst { it.id == alert.placeId } + 1) { i ->
                change(redraw = false) { it.copy(placeId = places.getOrNull(i - 1)?.id) }
            })
        }
        card { if (alert.highRisk) reminders() else moments() }
        card {
            titled(getString(R.string.my_message), R.drawable.ic_message, textField(alert.message, R.string.my_message_hint) { text ->
                change(redraw = false) { it.copy(message = text) }
            })
        }
        card(tight = true) {
            addView(toggle(getString(R.string.aloud), null, alert.aloud, R.drawable.ic_listen) { on -> change(redraw = false) { it.copy(aloud = on) } })
            if (!alert.highRisk) wide(toggle(getString(R.string.important), getString(R.string.important_desc), alert.important, R.drawable.ic_night) { on ->
                change(redraw = false) { it.copy(important = on) }
            }, top = 8)
        }
        wide(button(getString(R.string.hear_example), R.drawable.ic_listen, primary = false) { example() }, top = 16)
        if (alert.conditions.isNotEmpty() && !readyMade) {
            wide(textButton(getString(R.string.delete_alert), R.color.danger, R.drawable.ic_delete) {
                confirm(getString(R.string.delete_alert_confirm)) {
                    save(alert.copy(conditions = emptyList()))
                    finish()
                }
            }, top = 20)
        }
    }

    private fun LinearLayout.reminders() {
        addView(heading(getString(R.string.remind_every), R.drawable.ic_bell))
        addView(stepper(getString(R.string.lead), alert.hoursBefore, 1..24, 1) { v -> change(redraw = false) { it.copy(hoursBefore = v) } })
        val every = listOf(30, 60)
        addView(choices(listOf(getString(R.string.every_30), getString(R.string.every_60)), every.indexOf(alert.everyMinutes), beside = true) { i ->
            change(redraw = false) { it.copy(everyMinutes = every[i]) }
        })
    }

    private fun LinearLayout.moments() {
        addView(heading(getString(R.string.tell_me), R.drawable.ic_bell))
        addView(toggle(getString(R.string.before_start), null, alert.hoursBefore > 0) { on ->
            change { it.copy(hoursBefore = if (on) MyAlert("").hoursBefore else 0) }
        })
        if (alert.hoursBefore > 0) {
            addView(stepper(getString(R.string.lead), alert.hoursBefore, 1..24, 1) { v -> change(redraw = false) { it.copy(hoursBefore = v) } })
        }
        addView(toggle(getString(R.string.at_start), null, alert.atStart) { on -> change { it.copy(atStart = on) } })
        addView(toggle(getString(R.string.at_end), null, alert.atEnd) { on -> change { it.copy(atEnd = on) } })
        addView(toggle(getString(R.string.evening_before), null, alert.eveningBefore) { on -> change { it.copy(eveningBefore = on) } })
        if (alert.eveningBefore) {
            addView(timeRow(R.string.at_time, alert.eveningAt) { t -> change { it.copy(eveningAt = t) } })
        }
        if (!alert.hasMoment) {
            addView(label(getString(R.string.need_moment), 15f).apply { setTextColor(getColor(R.color.danger)) })
        }
    }

    private fun LinearLayout.condition(i: Int, c: Condition) {
        val name = getString(Messages.measure(c.measure))
        if (readyMade) {
            if (c.measure == Measure.WEATHER) return wide(label(Messages.skies(context, c.skies)), top = 8)
            return addView(stepper("$name · ${getString(if (c.above) R.string.above else R.string.below)}", c.value, c.measure.range, c.measure.step) { v ->
                changeCondition(i, redraw = false) { it.copy(value = v) }
            })
        }
        divider()
        wide(row {
            addView(icon(WeatherLook.icon(c)))
            space(12)
            addView(label(name, bold = true), weight())
            addView(iconButton(R.drawable.ic_remove, getString(R.string.remove_time, name), R.color.ink_soft) {
                change { a -> a.copy(conditions = a.conditions.filterIndexed { n, _ -> n != i }) }
            })
        }, top = 4)
        if (c.measure == Measure.WEATHER) return addView(button(Messages.skies(context, c.skies), R.drawable.ic_name, primary = false) {
            chooseSkies(c.skies) { chosen -> changeCondition(i) { it.copy(skies = chosen) } }
        })
        val sides = listOf(getString(R.string.above), getString(R.string.below))
        val number = stepper(name, c.value, c.measure.range, c.measure.step, bare = true) { v -> changeCondition(i, redraw = false) { it.copy(value = v) } }
        val beside = fit(sides, STEPPER)
        val side = choices(sides, if (c.above) 0 else 1, beside = true, used = if (beside) STEPPER else 0) { n ->
            changeCondition(i, redraw = false) { it.copy(above = n == 0) }
        }
        if (beside) return addView(row {
            addView(side, weight())
            space(8)
            addView(number)
        })
        addView(side)
        addView(number.apply { (this as LinearLayout).gravity = Gravity.CENTER })
    }

    private fun addCondition() {
        ask(getString(R.string.add_condition), Measure.entries.map { WeatherLook.icon(Condition(it)) to getString(Messages.measure(it)) }) { i ->
            val measure = Measure.entries[i]
            if (measure == Measure.WEATHER) {
                chooseSkies(emptySet()) { chosen -> change { it.copy(conditions = it.conditions + Condition(measure, skies = chosen)) } }
            } else {
                change { it.copy(conditions = it.conditions + Condition(measure)) }
            }
        }
    }

    private fun chooseSkies(now: Set<Sky>, done: (Set<Sky>) -> Unit) {
        val chosen = now.toMutableSet()
        val names = Sky.entries.map { whole(Messages.skies(this, setOf(it))) }
        AlertDialog.Builder(this).setTitle(getString(R.string.m_weather))
            .setMultiChoiceItems(names.toTypedArray(), BooleanArray(names.size) { Sky.entries[it] in now }) { _, i, on ->
                if (on) chosen += Sky.entries[i] else chosen -= Sky.entries[i]
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.ok)) { _, _ -> if (chosen.isNotEmpty()) done(chosen) }
            .show()
    }

    /** Air quality is only downloaded for places with an alert that uses it. */
    private fun fetchWhatIsMissing() {
        val needed = listOf(Measure.HUMIDITY, Measure.AIR).filter { alert.uses(it) && it !in fetched }
        if (needed.isEmpty()) return
        val places = store.places().filter { p ->
            val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS)
            alert.appliesTo(p.id) && p.hasPosition && f != null && needed.any { m -> f.hours.all { m.of(it).isNaN() } }
        }
        if (places.isEmpty()) return
        fetched += needed
        background({ Weather.upToDate(store, places, 0) }) { } // the screen is told by onNewWeather
    }

    private fun example() {
        val place = store.places().run { firstOrNull { it.id == alert.placeId } ?: firstOrNull() }
        if (alert.conditions.isEmpty() || place == null) return toast(R.string.need_condition)
        val said = Messages.example(this, store.language, place, alert, System.currentTimeMillis() / 1000)
        VoiceService.start(this, VoiceService.SPEAK_NOW, listOf(said))
    }

    companion object {
        const val ID = "id"
        private const val DRAFT = "draft"
        private const val STEPPER = 156
    }
}
