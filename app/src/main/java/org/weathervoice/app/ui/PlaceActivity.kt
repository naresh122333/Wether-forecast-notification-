package org.weathervoice.app.ui

import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.core.Alert
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Limit
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.Rules
import org.weathervoice.app.data.Weather

/** One place: its weather, its name and when to be told about it. Every change is saved at once. */
class PlaceActivity : BaseActivity() {
    private lateinit var placeId: String
    private var showWeather = {}

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        placeId = intent.getStringExtra(ID).orEmpty()
        draw()
    }

    private fun draw() {
        val p = store.place(placeId) ?: return finish()
        val r = p.rules
        screen(Messages.name(this, p), back = true) {
            val now = column()
            val week = column()
            showWeather = {
                now.removeAllViews()
                now.weatherCard(p, full = true)
                week.removeAllViews()
                week.weekCard(p)
            }
            showWeather()
            addView(now)
            wide(button(getString(R.string.listen_now), R.drawable.ic_listen) { listen() })
            wide(button(getString(R.string.listen_title), R.drawable.ic_calendar, primary = false) {
                startActivity(Intent(this@PlaceActivity, ListenActivity::class.java).putExtra(ID, placeId))
            })
            addView(week)
            card { titled(getString(R.string.place_name), R.drawable.ic_name, nameField(p)) }
            card(tight = true) { daily(r) }
            card(tight = true) {
                addView(row {
                    addView(icon(R.drawable.ic_clock))
                    space(12)
                    addView(stepper(getString(R.string.lead), r.leadHours, 1..12, 1) { v ->
                        save { it.copy(leadHours = v) }
                        planAnew()
                    }, weight())
                })
            }
            limit(AlertType.RAIN, R.string.rain_min, r.rain, 1..100, 10, { rain() }) { rules, l -> rules.copy(rain = l) }
            limit(AlertType.HOT, R.string.hot_above, r.hot, 15..55, 1) { rules, l -> rules.copy(hot = l) }
            limit(AlertType.COLD, R.string.cold_below, r.cold, -30..30, 1) { rules, l -> rules.copy(cold = l) }
            limit(AlertType.WIND, R.string.wind_above, r.wind, 10..150, 5) { rules, l -> rules.copy(wind = l) }
            limit(AlertType.UV, R.string.uv_above, r.uv, 1..15, 1) { rules, l -> rules.copy(uv = l) }
            limit(AlertType.AQI, R.string.aqi_above, r.aqi, 50..500, 25) { rules, l -> rules.copy(aqi = l) }
            wide(textButton(getString(R.string.delete_place), R.color.danger, R.drawable.ic_delete) { confirmDelete(p) }, top = 20)
        }
    }

    /** Not the whole page, because the name may just be typed. */
    override fun onNewWeather() = showWeather()

    /** The next days at a glance: weather, chance of rain, lowest and highest temperature. */
    private fun LinearLayout.weekCard(p: Place) {
        val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return
        val nowSec = System.currentTimeMillis() / 1000
        val today = f.localEpochDay(nowSec)
        sky(WeatherLook.sky(0, WeatherLook.isNight(f, nowSec))) {
            addView(row {
                addView(icon(R.drawable.ic_calendar, R.color.on_sky))
                space(12)
                addView(label(getString(R.string.week), 17f, bold = true, color = R.color.on_sky).asHeading(), weight())
            })
            for (d in f.days.filter { it.epochDay in today..today + 6 && !it.high.isNaN() }) {
                divider(R.color.on_sky_line, top = 8)
                wide(row {
                    minimumHeight = dp(40)
                    val day = Messages.dayName(context, d.epochDay, today)
                    addView(label(day, color = R.color.on_sky), weight())
                    addView(icon(WeatherLook.picture(d.code, night = false), null, 34))
                    fun number(v: Double, size: Float, bold: Boolean, color: Int) = addView(label("${Messages.num(v)}°", size, bold, color = color).apply {
                        gravity = Gravity.END
                        setPadding(dp(8), 0, 0, 0)
                    }, LinearLayout.LayoutParams(dp((44 * resources.configuration.fontScale.coerceIn(1f, 1.5f)).toInt()), WRAP))
                    addView(rain(d.rainChance), LinearLayout.LayoutParams(dp(if (enlarged) 72 else 60), WRAP))
                    number(d.low, 16f, false, R.color.on_sky_soft)
                    number(d.high, 17f, true, R.color.on_sky)
                    readAs("$day: ${conditionName(d.code)}, ${highLow(d)}, ${getString(R.string.rain_chance, Messages.num(d.rainChance))}")
                }, top = 8)
            }
        }
    }

    private fun LinearLayout.daily(r: Rules) {
        addView(toggle(getString(R.string.daily_forecast), null, r.dailyOn, R.drawable.ic_calendar) { on ->
            saveDaily { it.copy(dailyOn = on) }
            draw()
        })
        if (!r.dailyOn) return
        r.dailyTimes.sorted().forEach { t ->
            wide(row {
                addView(label(clock(t), 20f, bold = true), weight())
                addView(iconButton(R.drawable.ic_remove, getString(R.string.remove_time, clock(t)), R.color.ink_soft) { removeTime(t) })
            }, top = 4)
        }
        addView(textButton(getString(R.string.add_time), icon = R.drawable.ic_add) {
            pickTime(7 * 60) { t ->
                saveDaily { it.copy(dailyTimes = (it.dailyTimes + t).distinct()) }
                draw()
            }
        })
        addView(toggle(getString(R.string.aloud), null, r.dailyAloud) { on -> save { it.copy(dailyAloud = on) } })
    }

    /** [more] is what this kind of weather has beyond the others. It depends on the limit, and changes with it. */
    private fun LinearLayout.limit(
        type: AlertType, valueTitle: Int, l: Limit, range: IntRange, step: Int, more: LinearLayout.() -> Unit = {}, put: (Rules, Limit) -> Rules,
    ) = card(tight = true) {
        var now = l
        val below = column()
        fun set(next: Limit) {
            val other = next.copy(aloud = now.aloud) != now
            now = next
            save { put(it, next) }
            if (other) lookAnew(type) // what is due with the new limit is told within a minute
            below.removeAllViews()
            below.more()
        }
        addView(toggle(getString(Messages.title(type)), null, l.on, WeatherLook.icon(type)) { on -> set(now.copy(on = on)); draw() })
        if (l.on) {
            addView(stepper(getString(valueTitle), l.value, range, step) { set(now.copy(value = it)) })
            addView(toggle(getString(R.string.aloud), null, l.aloud) { set(now.copy(aloud = it)) })
            addView(below.apply { more() })
        }
    }

    /** From what chance on rain is read aloud, with what sound it then comes, and in how many words. */
    private fun LinearLayout.rain() {
        val p = store.place(placeId) ?: return
        val sound = textButton("${getString(R.string.sound)}: ${getString(R.string.likely_rain)}", icon = R.drawable.ic_bell) {
            Setup.openSound(this@PlaceActivity, Notifier.LIKELY)
        }
        fun showSound() { sound.visibility = if (store.place(placeId)?.rules?.tellsSlightRain == true) View.VISIBLE else View.GONE }
        if (p.rules.rain.aloud) {
            addView(stepper(getString(R.string.voice_from), p.rules.likelyAt, p.rules.rain.value..100, 10) { v ->
                save { it.copy(rainVoiceAt = v) }
                lookAnew(AlertType.RAIN)
                showSound()
            })
            addView(sound)
            showSound()
        }
        val example = Messages.alert(
            context, store.language, p.copy(rules = p.rules.copy(shortRain = true)), Alert(AlertType.RAIN, 70.0, 0, severe = false), 0, store.places().size < 2,
        ).text
        addView(toggle(getString(R.string.short_rain), "“$example”", p.rules.shortRain) { on -> save { it.copy(shortRain = on) } })
    }

    private fun lookAnew(type: AlertType) {
        if (type == AlertType.RAIN) store.forgetTold(placeId, type, AlertType.STORM) else store.forgetTold(placeId, type)
        planAnew()
    }

    private fun planAnew() {
        Scheduler.scheduleNext(this)
        redrawSoon() // the weather card tells when the next notification comes
    }

    private fun nameField(p: Place) = textField(p.name, if (p.isCurrent) R.string.current_location else R.string.search_hint) { name ->
        // A searched place cannot be left nameless; it keeps its last name.
        if (name.isNotEmpty() || p.isCurrent) store.update(placeId) { it.copy(name = name) }
    }

    private fun save(change: (Rules) -> Rules) = store.update(placeId) { it.copy(rules = change(it.rules)) }

    private fun saveDaily(change: (Rules) -> Rules) {
        store.update(placeId) { it.copy(rules = change(it.rules)) }
        store.setLastDaily(placeId, System.currentTimeMillis()) // a time already past today waits for tomorrow
        Scheduler.scheduleNext(this)
    }

    private fun removeTime(t: Int) = confirm(getString(R.string.remove_time, clock(t))) {
        saveDaily { it.copy(dailyTimes = it.dailyTimes - t) }
        draw()
    }

    private fun confirmDelete(p: Place) = confirm(getString(R.string.delete_confirm, Messages.name(this, p))) {
        store.remove(placeId)
        Notifier.clear(this) { it.endsWith(":$placeId") }
        Scheduler.ensure(this)
        finish()
    }

    private fun listen() {
        val p = store.place(placeId) ?: return
        background({
            val here = Weather.locate(this, store, p)
            val ready = listOf(here).filter { it.hasPosition }
            val f = Weather.upToDate(store, ready, 30 * 60_000L)[placeId] ?: Weather.cached(store, placeId, 12 * 3600_000L)
            f?.let { Messages.daily(this, store.language, here, it, System.currentTimeMillis() / 1000) }
        }) { said ->
            if (said == null) toast(R.string.network_error)
            else VoiceService.start(this, VoiceService.SPEAK_NOW, listOf(said))
        }
    }

    companion object { const val ID = "id" }
}
