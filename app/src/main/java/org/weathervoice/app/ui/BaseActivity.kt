package org.weathervoice.app.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.text.LineBreaker
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Planner
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.core.Day
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.MyAlertRules
import org.weathervoice.app.core.Place
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** What every screen does: keep up with language, weather and reminders, and draw itself. */
abstract class BaseActivity : Look() {
    protected val store by lazy { Store(this) }
    private lateinit var shownLanguage: Lang
    private var stopWatching = {}
    private var touching = false
    private var ignoring = false
    private var movedAt = 0L
    private val redraw = Runnable { if (touching) redrawSoon() else redrawNow() }

    override fun attachBaseContext(base: Context) {
        shownLanguage = Store(base).language
        super.attachBaseContext(shownLanguage.wrap(base))
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val light = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK != Configuration.UI_MODE_NIGHT_YES
        // The theme asks for dark buttons on the light navigation bar, which Android 8.0 does not understand yet.
        @Suppress("DEPRECATION")
        if (Build.VERSION.SDK_INT == 26 && light) window.decorView.run { systemUiVisibility = systemUiVisibility or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR }
    }

    override fun onResume() {
        super.onResume()
        // Before a screen first draws itself, so that it misses nothing: a check may bring weather at any moment.
        stopWatching = store.watch(::redrawSoon)
        if (store.language != shownLanguage) recreate()
    }

    override fun onPause() {
        stopWatching()
        window.decorView.removeCallbacks(redraw)
        super.onPause()
    }

    /** Weather or reminders have changed while the screen is open. */
    protected open fun onNewWeather() = Unit

    /** One drawing for several changes in a row, and none under the user's finger, which would lose the tap. */
    protected fun redrawSoon() {
        window.decorView.removeCallbacks(redraw)
        window.decorView.postDelayed(redraw, 150)
    }

    private fun redrawNow() {
        fun height() = findViewById<ViewGroup>(R.id.scroll)?.getChildAt(0)?.height
        val before = height()
        movedAt = SystemClock.uptimeMillis()
        onNewWeather()
        window.decorView.post { if (height() == before) movedAt = 0 } // laid out again, and all is where it was
    }

    /** A tap meant for what was there a moment ago must not hit what has just moved there, such as "Stop reminders". */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) ignoring = e.eventTime - movedAt < 600
        touching = e.actionMasked != MotionEvent.ACTION_UP && e.actionMasked != MotionEvent.ACTION_CANCEL
        return ignoring || super.dispatchTouchEvent(e)
    }

    /** Replaces the whole screen, keeping the scroll position when the same screen is redrawn. [action] goes beside the title. */
    protected fun screen(title: String, back: Boolean, action: View? = null, fill: LinearLayout.() -> Unit) {
        val oldScroll = findViewById<View>(R.id.scroll)?.scrollY ?: 0
        val root = column()
        // On tablets and in landscape, lines as long as the screen would be hard to read.
        val side = maxOf(dp(16), dp(resources.configuration.screenWidthDp - WIDEST) / 2)
        root.setBackgroundColor(getColor(R.color.bg))
        root.addView(row {
            setPadding(side - dp(if (back) 12 else 0) + dp(if (back) 0 else 4), dp(8), side - dp(if (action == null) 0 else 8), dp(4))
            minimumHeight = dp(60)
            if (back) addView(iconButton(R.drawable.ic_back, getString(R.string.back), R.color.ink) { finish() })
            addView(label(title, 22f, bold = true).asHeading().apply { if (back) setPadding(dp(4), 0, 0, 0) }, weight())
            action?.let { addView(it) }
        })
        val scroll = ScrollView(this).apply { id = R.id.scroll; clipToPadding = false; setPadding(0, 0, 0, dp(24)) }
        val content = column { setPadding(side, 0, side, dp(8)); fill() }
        scroll.addView(content)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH, 0, 1f))
        root.setOnApplyWindowInsetsListener { v, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                WindowInsets.CONSUMED
            } else {
                v.onApplyWindowInsets(insets)
            }
        }
        if (Build.VERSION.SDK_INT < 30) root.fitsSystemWindows = true
        if (Build.VERSION.SDK_INT < 28) { // before Android 9, a text field further down took the cursor by itself, and the page went there
            root.isFocusableInTouchMode = true
            root.defaultFocusHighlightEnabled = false
        }
        setContentView(root)
        if (oldScroll > 0) scroll.post { scroll.scrollTo(0, oldScroll) }
    }

    // --- the weather at a place

    /** The weather at a place now, on its own sky. [full] is larger and tells how it goes on. */
    protected fun LinearLayout.weatherCard(p: Place, full: Boolean, onClick: (() -> Unit)? = null) {
        val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS)
        val nowSec = System.currentTimeMillis() / 1000
        val hour = f?.hourAt(nowSec)?.takeUnless { it.temp.isNaN() }
        val night = f != null && WeatherLook.isNight(f, nowSec)
        sky(WeatherLook.sky(hour?.code ?: -1, night, hour?.temp ?: Double.NaN), onClick) {
            if (onClick != null) addView(row { // otherwise the place is the title of the screen
                addView(icon(R.drawable.ic_place, R.color.on_sky_soft, 18))
                space(8)
                addView(label(Messages.name(context, p), 19f, bold = true, color = R.color.on_sky), weight())
                addView(icon(R.drawable.ic_open, R.color.on_sky_soft))
            })
            if (f == null || hour == null) return@sky wide(label(getString(R.string.no_data), color = R.color.on_sky_soft), top = if (onClick == null) 0 else 8)
            val degrees = label("${Messages.num(hour.temp)}°", if (full) 60f else 44f, color = R.color.on_sky).apply { includeFontPadding = false }
            val picture = icon(WeatherLook.picture(hour.code, night), null, if (full) 104 else 64)
            val beside = !full && !enlarged // degrees and picture before the words, which takes less height
            wide(row {
                if (beside) {
                    addView(degrees)
                    space(8)
                    addView(picture)
                    space(12)
                }
                addView(column {
                    if (!beside) addView(degrees)
                    addView(label(conditionName(hour.code), if (full) 18f else 16f, bold = true, color = R.color.on_sky))
                    f.days.firstOrNull { it.epochDay == f.localEpochDay(nowSec) }?.let { d ->
                        wide(skyFact(R.drawable.ic_temperature, highLow(d)), top = if (beside) 2 else 6)
                        addView(skyFact(R.drawable.ic_umbrella, getString(R.string.rain_chance, Messages.num(d.rainChance))))
                    }
                }, weight())
                if (!beside) addView(picture)
            }, top = if (onClick == null) 0 else 8)
            if (full) steps(f, nowSec, alone = onClick == null)
            nextNotification(p)?.let { wide(skyFact(R.drawable.ic_bell, it), top = if (full) 10 else 6) }
            store.weather(p.id)?.let { w ->
                val t = Instant.ofEpochMilli(w.fetchedMs).atZone(ZoneId.systemDefault())
                wide(label(getString(R.string.updated, clock(t.hour * 60 + t.minute)), 13f, color = R.color.on_sky_soft), top = if (full) 4 else 2)
            }
        }
    }

    /** When the next notification about a place is due, if the forecast stays as it is. */
    private fun nextNotification(p: Place): String? {
        val now = System.currentTimeMillis()
        val next = Planner.next(store, p, now) ?: return null
        val offset = ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(next.atMs)).totalSeconds
        fun day(ms: Long) = Math.floorDiv(ms / 1000 + offset, 86_400L)
        val at = "${Messages.dayName(this, day(next.atMs), day(now))} ${Messages.clock(this, next.atMs / 1000, offset)}"
        return getString(R.string.next_notification, "$at · ${next.what(this)}")
    }

    /** On two lines, if it must be, "Low 25°" stays together. */
    protected fun highLow(d: Day) = getString(R.string.high_low, Messages.num(d.high), Messages.num(d.low))
        .split("·").joinToString(" · ") { it.trim().replace(' ', '\u00A0') }

    protected fun conditionName(code: Int) = getString(Messages.condition(code)).replaceFirstChar { it.uppercase() }

    @SuppressLint("InlinedApi") // versions before Android 10 know this number from Layout
    private fun skyFact(res: Int, text: String) = row {
        addView(icon(res, R.color.on_sky_soft, 18))
        space(6)
        addView(label(text, 14f, color = R.color.on_sky_soft).apply { breakStrategy = LineBreaker.BREAK_STRATEGY_BALANCED }, weight())
    }

    /** The next half day, three hours in each column. */
    private fun LinearLayout.steps(f: Forecast, nowSec: Long, alone: Boolean) {
        val steps = f.steps(nowSec, if (enlarged) 4 else 5, 3).ifEmpty { return }
        divider(R.color.on_sky_line, top = 14)
        wide(row {
            for (s in steps) addView(column {
                val at = hourName(f.localHour(s.time))
                addView(label(at, 13f, color = R.color.on_sky_soft).apply { gravity = Gravity.CENTER })
                addView(icon(WeatherLook.picture(s.code, WeatherLook.isNight(f, s.time)), null), LinearLayout.LayoutParams(MATCH, dp(38)))
                addView(label("${Messages.num(s.temp)}°", 17f, bold = true, color = R.color.on_sky).apply { gravity = Gravity.CENTER })
                addView(rain(s.rainChance))
                readAs("$at: ${conditionName(s.code)}, ${Messages.num(s.temp)}°, ${getString(R.string.rain_chance, Messages.num(s.rainChance))}", alone)
            }, weight())
        })
    }

    /** "6 PM", in the words of the phone if they are short enough for a column. */
    private fun hourName(hour: Int): String {
        val half = LocalTime.of(hour, 0).format(DateTimeFormatter.ofPattern("a", store.language.locale))
        return "${(hour + 11) % 12 + 1}\u00A0${half.takeIf { it.length <= 2 } ?: if (hour < 12) "AM" else "PM"}".uppercase()
    }

    protected fun rain(chance: Double) = row {
        gravity = Gravity.CENTER
        addView(icon(R.drawable.ic_amount, R.color.on_sky_rain, 13))
        addView(label("${Messages.num(chance)}%", 13f, color = R.color.on_sky_rain).apply { setPadding(dp(2), 0, 0, 0) })
    }

    protected fun timeRow(title: Int, minutes: Int, save: (Int) -> Unit): View = row {
        addView(label(getString(title), soft = true), weight())
        addView(textButton(clock(minutes), icon = R.drawable.ic_clock) { pickTime(minutes, save) }.apply {
            textSize = 18f
            contentDescription = "${getString(title)}: ${clock(minutes)}"
        })
    }

    /** Saves an alert, or deletes it if it has no condition. If it now means something else, its reminders start afresh. */
    protected fun save(a: MyAlert) {
        val new = if (a.conditions.isEmpty()) { store.removeAlert(a.id); true } else store.saveAlert(a)
        if (new) Notifier.clear(this) { it.startsWith(Store.riskKey(a.id, "")) }
        Scheduler.scheduleNext(this)
    }

    /** When the weather of an alert comes next, or null if none is in the forecast. */
    protected fun next(a: MyAlert): String? {
        val now = System.currentTimeMillis() / 1000
        val (e, f, p) = store.places().filter { a.appliesTo(it.id) }.mapNotNull { p ->
            val f = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return@mapNotNull null
            MyAlertRules.events(a, f, now).firstOrNull()?.let { Triple(it, f, p) }
        }.minByOrNull { it.first.start } ?: return null
        val from = "${Messages.dayName(this, f.localEpochDay(e.start), f.localEpochDay(now))} ${Messages.clock(this, e.start, f.offsetSeconds)}"
        val to = if (e.open) "…" else Messages.dayAndClock(this, e.end, f.offsetSeconds, e.start)
        return getString(R.string.next_match, "$from – $to, ${Messages.name(this, p)}")
    }

    /** What to say if [next] knows of nothing. Without readings, it does not mean that nothing is coming. */
    protected fun noNext(a: MyAlert): String {
        val told = store.places().any { p -> a.appliesTo(p.id) && Weather.cached(store, p.id, Checker.USABLE_AGE_MS)?.let { a.isTold(it.hours) } == true }
        return getString(if (told) R.string.no_match else R.string.no_data)
    }

    protected fun confirm(question: String, yes: () -> Unit) {
        AlertDialog.Builder(this).setMessage(whole(question))
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.ok)) { _, _ -> yes() }
            .show()
    }

    /** "7:00 AM". Android writes "am" for India, but the alerts say "AM". */
    protected fun clock(minutes: Int): String = LocalTime.of(minutes / 60, minutes % 60)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(store.language.locale)).uppercase()

    protected fun pickTime(start: Int, done: (Int) -> Unit) = android.app.TimePickerDialog(
        this, { _, h, m -> done(h * 60 + m) }, start / 60, start % 60, android.text.format.DateFormat.is24HourFormat(this),
    ).show()

    protected fun toast(text: Int) = Toast.makeText(this, getString(text), Toast.LENGTH_LONG).show()

    /** Runs [work] off the main thread, then [done] on it if the screen is still there. */
    protected fun <T> background(work: () -> T, done: (T) -> Unit) {
        Thread {
            val r = work()
            runOnUiThread { if (!isDestroyed) done(r) }
        }.start()
    }
}
