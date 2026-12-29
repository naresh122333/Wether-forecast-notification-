package org.weathervoice.app.ui

import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.core.Condition
import org.weathervoice.app.core.Event
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.MyAlertRules
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.Sky
import org.weathervoice.app.data.Weather
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID

/** One of the user's own alerts. Every change is saved at once; without a condition there is nothing to keep. */
class AlertActivity : BaseActivity() {
    private lateinit var alert: MyAlert
    private var expected: TextView? = null
    private var stopWatching = {}
    private val fetched = HashSet<Measure>()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        alert = state?.getString(DRAFT)?.let { MyAlert.from(JSONObject(it)) }
            ?: intent.getStringExtra(ID)?.let(store::alert)
            ?: MyAlert(UUID.randomUUID().toString())
        draw()
    }

    override fun onSaveInstanceState(state: Bundle) {
        super.onSaveInstanceState(state)
        state.putString(DRAFT, alert.toJson().toString())
    }

    override fun onResume() {
        super.onResume()
        stopWatching = store.onNewWeather { expected?.text = expectedText() }
    }

    override fun onPause() {
        stopWatching()
        super.onPause()
    }

    /** [redraw] only where the change shows or hides something, so that typing and plus and minus stay smooth. */
    private fun change(redraw: Boolean = true, how: (MyAlert) -> MyAlert) {
        alert = how(alert)
        if (alert.conditions.isEmpty()) store.removeAlert(alert.id) else store.saveAlert(alert)
        Scheduler.scheduleNext(this)
        fetchWhatIsMissing()
        if (redraw) draw() else expected?.text = expectedText()
    }

    private fun changeCondition(i: Int, redraw: Boolean = true, how: (Condition) -> Condition) =
        change(redraw) { a -> a.copy(conditions = a.conditions.mapIndexed { n, c -> if (n == i) how(c) else c }) }

    private fun draw() = screen(getString(if (alert.conditions.isEmpty()) R.string.new_alert else R.string.my_alert), back = true) {
        card {
            addView(label(getString(R.string.conditions), bold = true))
            if (alert.conditions.isEmpty()) addView(label(getString(R.string.need_condition), soft = true))
            alert.conditions.forEachIndexed { i, c -> addView(condition(i, c)) }
            addView(textButton(getString(R.string.add_condition)) { addCondition() })
            if (alert.conditions.size > 1) {
                addView(choices(listOf(getString(R.string.match_all), getString(R.string.match_any)), if (alert.all) 0 else 1) { i ->
                    change(redraw = false) { it.copy(all = i == 0) }
                })
            }
            expected = null
            if (alert.conditions.isNotEmpty()) {
                expected = label(expectedText(), 15f, soft = true).apply { setPadding(0, dp(8), 0, 0) }
                addView(expected)
            }
        }
        val places = store.places()
        if (places.size > 1) card {
            addView(label(getString(R.string.for_place), bold = true))
            val names = listOf(getString(R.string.all_places)) + places.map { Messages.name(context, it) }
            addView(choices(names, places.indexOfFirst { it.id == alert.placeId } + 1) { i ->
                change(redraw = false) { it.copy(placeId = places.getOrNull(i - 1)?.id) }
            })
        }
        card { moments() }
        card {
            addView(label(getString(R.string.my_message), 14f, soft = true))
            addView(textField(alert.message, R.string.my_message_hint) { text -> change(redraw = false) { it.copy(message = text) } })
        }
        card {
            addView(toggle(getString(R.string.important), getString(R.string.important_desc), alert.important) { on ->
                change(redraw = false) { it.copy(important = on) }
            })
        }
        wide(button(getString(R.string.hear_example), primary = false) { example() }, top = 16)
        if (alert.conditions.isNotEmpty()) {
            wide(textButton(getString(R.string.delete_alert), R.color.danger) {
                confirm(getString(R.string.delete_alert_confirm)) {
                    store.removeAlert(alert.id)
                    Scheduler.scheduleNext(this@AlertActivity)
                    finish()
                }
            }, top = 20)
        }
    }

    private fun LinearLayout.moments() {
        addView(label(getString(R.string.tell_me), bold = true))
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

    private fun condition(i: Int, c: Condition): View = column {
        setPadding(0, dp(6), 0, dp(6))
        val name = getString(Messages.measure(c.measure))
        val remove = textButton("✕", R.color.ink_soft) {
            change { a -> a.copy(conditions = a.conditions.filterIndexed { n, _ -> n != i }) }
        }.apply { contentDescription = getString(R.string.remove_time, name) }
        if (c.measure == Measure.WEATHER) {
            addView(row {
                addView(label(name, soft = true), weight())
                addView(remove, LinearLayout.LayoutParams(dp(48), dp(48)))
            })
            addView(label(Messages.skies(context, c.skies), 17f, bold = true).apply {
                minHeight = dp(40)
                setTextColor(getColor(R.color.accent))
                setOnClickListener { chooseSkies(c.skies) { chosen -> changeCondition(i) { it.copy(skies = chosen) } } }
            })
        } else {
            addView(stepper(name, c.value, c.measure.range, c.measure.step) { v -> changeCondition(i, redraw = false) { it.copy(value = v) } })
            addView(row {
                addView(choices(listOf(getString(R.string.above), getString(R.string.below)), if (c.above) 0 else 1, short = true) { n ->
                    changeCondition(i, redraw = false) { it.copy(above = n == 0) }
                }, weight())
                addView(remove, LinearLayout.LayoutParams(dp(48), dp(48)))
            })
        }
    }

    private fun addCondition() {
        val names = Measure.entries.map { getString(Messages.measure(it)) }
        AlertDialog.Builder(this).setTitle(getString(R.string.add_condition))
            .setItems(names.toTypedArray()) { _, i ->
                val measure = Measure.entries[i]
                if (measure == Measure.WEATHER) {
                    chooseSkies(emptySet()) { chosen -> change { it.copy(conditions = it.conditions + Condition(measure, skies = chosen)) } }
                } else {
                    change { it.copy(conditions = it.conditions + Condition(measure)) }
                }
            }.show()
    }

    private fun chooseSkies(now: Set<Sky>, done: (Set<Sky>) -> Unit) {
        val chosen = now.toMutableSet()
        val names = Sky.entries.map { Messages.skies(this, setOf(it)) }
        AlertDialog.Builder(this).setTitle(getString(R.string.m_weather))
            .setMultiChoiceItems(names.toTypedArray(), BooleanArray(names.size) { Sky.entries[it] in now }) { _, i, on ->
                if (on) chosen += Sky.entries[i] else chosen -= Sky.entries[i]
            }
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.ok)) { _, _ -> if (chosen.isNotEmpty()) done(chosen) }
            .show()
    }

    /** When the chosen weather comes next, which shows whether the alert makes sense. */
    private fun expectedText(): String {
        val now = System.currentTimeMillis() / 1000
        val next = store.places().filter { alert.appliesTo(it.id) }.mapNotNull { p ->
            val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return@mapNotNull null
            MyAlertRules.events(alert, f, now).firstOrNull()?.let { Triple(it, f.offsetSeconds, p) }
        }.minByOrNull { it.first.start } ?: return getString(R.string.no_match)
        return getString(R.string.next_match, span(next.first, next.second, next.third))
    }

    private fun span(e: Event, offset: Int, p: Place): String {
        fun day(t: Long) = Instant.ofEpochSecond(t).atOffset(ZoneOffset.ofTotalSeconds(offset))
            .format(DateTimeFormatter.ofPattern("EEEE", store.language.locale))
        val from = "${day(e.start)} ${Messages.clock(this, e.start, offset)}"
        val to = when {
            e.open -> "…"
            day(e.end) == day(e.start) -> Messages.clock(this, e.end, offset)
            else -> "${day(e.end)} ${Messages.clock(this, e.end, offset)}"
        }
        return "$from – $to, ${Messages.name(this, p)}"
    }

    /** Humidity is new in this version, and air quality is only downloaded for alerts that use it. */
    private fun fetchWhatIsMissing() {
        val needed = listOf(Measure.HUMIDITY, Measure.AIR).filter { alert.uses(it) && it !in fetched }
        if (needed.isEmpty()) return
        val places = store.places().filter { p ->
            val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS)
            alert.appliesTo(p.id) && p.hasPosition && f != null && needed.any { m -> f.hours.all { m.of(it).isNaN() } }
        }
        if (places.isEmpty()) return
        fetched += needed
        background({ Weather.upToDate(store, places, 0) }) { } // the screen hears of it through onNewWeather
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
    }
}
