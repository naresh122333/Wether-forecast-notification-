package org.weathervoice.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Checker
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.MyAlertRules
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Shared look and small building blocks for every screen. */
abstract class BaseActivity : Activity() {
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

    /** Replaces the whole screen, keeping the scroll position when the same screen is redrawn. */
    protected fun screen(title: String, back: Boolean, fill: LinearLayout.() -> Unit) {
        val oldScroll = findViewById<View>(R.id.scroll)?.scrollY ?: 0
        val root = column()
        root.setBackgroundColor(getColor(R.color.bg))
        root.addView(row {
            setPadding(dp(if (back) 4 else 20), dp(10), dp(20), dp(6))
            if (back) addView(textButton("←") { finish() }.apply {
                textSize = 22f
                contentDescription = getString(R.string.back)
            }, LinearLayout.LayoutParams(dp(52), dp(52)))
            addView(label(title, 24f, bold = true).apply {
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }, weight())
        })
        val scroll = ScrollView(this).apply { id = R.id.scroll; clipToPadding = false; setPadding(0, 0, 0, dp(24)) }
        val content = column { setPadding(dp(16), dp(4), dp(16), dp(8)); fill() }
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
        setContentView(root)
        if (oldScroll > 0) scroll.post { scroll.scrollTo(0, oldScroll) }
    }

    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    protected fun column(fill: LinearLayout.() -> Unit = {}) =
        LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fill() }

    protected fun row(fill: LinearLayout.() -> Unit) =
        LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; fill() }

    protected fun weight() = LinearLayout.LayoutParams(0, WRAP, 1f)

    protected fun label(text: CharSequence, size: Float = 16f, bold: Boolean = false, soft: Boolean = false) =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(getColor(if (soft) R.color.ink_soft else R.color.ink))
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    private fun rounded(color: Int, radius: Int = 16) =
        GradientDrawable().apply { setColor(getColor(color)); cornerRadius = dp(radius).toFloat() }

    private fun ripple(shape: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(getColor(R.color.line)), shape, null)

    protected fun LinearLayout.card(color: Int = R.color.card, onClick: (() -> Unit)? = null, fill: LinearLayout.() -> Unit) {
        val c = column { setPadding(dp(16), dp(14), dp(16), dp(14)) }
        c.background = if (onClick == null) rounded(color) else ripple(rounded(color))
        onClick?.let { go -> c.setOnClickListener { go() } }
        c.fill()
        addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(12) })
    }

    protected fun button(text: String, primary: Boolean = true, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        minHeight = dp(52)
        stateListAnimator = null
        setPadding(dp(18), dp(10), dp(18), dp(10))
        background = ripple(rounded(if (primary) R.color.accent else R.color.card, 14).apply {
            if (!primary) setStroke(dp(1), getColor(R.color.line))
        })
        setTextColor(getColor(if (primary) R.color.on_accent else R.color.accent))
        setOnClickListener { onClick() }
    }

    /** Shown while waiting for the network. */
    protected fun waiting(): View = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
    }

    protected fun LinearLayout.wide(v: View, top: Int = 12) =
        addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top) })

    /** Two buttons beside each other, or below each other if the text is enlarged. */
    protected fun LinearLayout.pair(a: Button, b: Button, top: Int = 12) {
        if (resources.configuration.fontScale > 1.15f) {
            wide(a, top)
            return wide(b)
        }
        for (x in listOf(a, b)) x.setPadding(dp(8), dp(10), dp(8), dp(10))
        wide(row {
            addView(a, LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(b, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = dp(12) })
        }, top)
    }

    protected fun textButton(text: String, color: Int = R.color.accent, onClick: () -> Unit) =
        Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            this.text = text
            isAllCaps = false
            textSize = 16f
            minWidth = dp(48)
            minimumWidth = dp(48)
            setTextColor(getColor(color))
            setOnClickListener { onClick() }
        }

    protected fun toggle(title: String, detail: String?, on: Boolean, change: (Boolean) -> Unit): View = row {
        minimumHeight = dp(48)
        val sw = Switch(context).apply { isChecked = on; contentDescription = title }
        addView(column {
            addView(label(title))
            detail?.let { addView(label(it, 14f, soft = true)) }
            setPadding(0, 0, dp(12), 0)
        }, weight())
        addView(sw)
        sw.setOnCheckedChangeListener { _, v -> change(v) }
        setOnClickListener { sw.toggle() }
    }

    /** A number with minus and plus buttons. */
    protected fun stepper(title: String, start: Int, range: IntRange, step: Int, change: (Int) -> Unit): View = row {
        var value = start
        val shown = label(Messages.num(value.toDouble()), 18f, bold = true).apply { gravity = Gravity.CENTER; minWidth = dp(44) }
        fun move(by: Int) {
            value = if (range.first == 1 && step == 10 && value == 1 && by > 0) 10 else (value + by).coerceIn(range)
            shown.text = Messages.num(value.toDouble())
            change(value)
        }
        fun side(sign: String, name: Int, by: Int) = textButton(sign) { move(by) }.apply {
            textSize = 22f
            contentDescription = "${getString(name)}: $title"
        }
        addView(label(title, soft = true), weight())
        addView(side("−", R.string.less, -step), LinearLayout.LayoutParams(dp(48), dp(48)))
        addView(shown)
        addView(side("+", R.string.more, step), LinearLayout.LayoutParams(dp(48), dp(48)))
    }

    /** One of several, below each other or, for two short ones, beside each other if the text is not enlarged. */
    protected fun choices(names: List<String>, selected: Int, short: Boolean = false, pick: (Int) -> Unit) = RadioGroup(this).apply {
        val beside = short && resources.configuration.fontScale <= 1.15f
        orientation = if (beside) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        names.forEachIndexed { i, name ->
            addView(RadioButton(context).apply {
                id = i + 1
                // The page is always drawn with the right choice. When it is rebuilt, Android would restore buttons
                // by their id, which those of other groups share, and so change settings behind the user's back.
                isSaveEnabled = false
                text = name
                textSize = if (beside) 15f else 16f
                minHeight = dp(48)
                setTextColor(getColor(R.color.ink))
            }, if (beside) RadioGroup.LayoutParams(0, WRAP, 1f) else RadioGroup.LayoutParams(MATCH, WRAP))
        }
        if (selected >= 0) check(selected + 1)
        setOnCheckedChangeListener { _, id -> if (id > 0) pick(id - 1) }
    }

    protected fun timeRow(title: Int, minutes: Int, save: (Int) -> Unit): View = row {
        addView(label(getString(title), soft = true), weight())
        addView(textButton(clock(minutes)) { pickTime(minutes, save) }.apply {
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
        AlertDialog.Builder(this).setMessage(question)
            .setNegativeButton(getString(R.string.cancel), null)
            .setPositiveButton(getString(R.string.ok)) { _, _ -> yes() }
            .show()
    }

    /** Calls back with the trimmed text after every keystroke. */
    protected fun textField(text: String, hint: Int, changed: (String) -> Unit) = EditText(this).apply {
        setText(text)
        this.hint = getString(hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minHeight = dp(48)
        setTextColor(getColor(R.color.ink))
        setHintTextColor(getColor(R.color.ink_soft))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable) = changed(s.toString().trim())
        })
    }

    protected fun clock(minutes: Int): String = LocalTime.of(minutes / 60, minutes % 60)
        .format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(store.language.locale))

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

    protected companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
