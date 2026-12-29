package org.weathervoice.app.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Build
import android.text.Editable
import android.text.InputType
import android.text.SpannableString
import android.text.TextPaint
import android.text.TextWatcher
import android.text.style.LineHeightSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.Switch
import android.widget.TextView
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Messages

/** The parts that all screens are made of. Every icon stands beside a text or has a name for screen readers. */
abstract class Look : Activity() {
    protected fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** The user has chosen text so large that things beside each other no longer fit. */
    protected val enlarged get() = resources.configuration.fontScale > 1.15f

    // --- arranging

    protected fun column(fill: LinearLayout.() -> Unit = {}) =
        LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; fill() }

    protected fun row(fill: LinearLayout.() -> Unit) =
        LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; fill() }

    protected fun weight() = LinearLayout.LayoutParams(0, WRAP, 1f)

    protected fun LinearLayout.wide(v: View, top: Int = 12) =
        addView(v, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(top) })

    /** Two things beside each other, or below each other if the text is enlarged. */
    protected fun LinearLayout.pair(a: View, b: View, top: Int = 12) {
        if (enlarged) {
            wide(a, top)
            return wide(b)
        }
        wide(row {
            addView(a, LinearLayout.LayoutParams(0, MATCH, 1f))
            addView(b, LinearLayout.LayoutParams(0, MATCH, 1f).apply { marginStart = dp(12) })
        }, top)
    }

    protected fun LinearLayout.space(width: Int) = addView(View(context), LinearLayout.LayoutParams(dp(width), 1))

    protected fun LinearLayout.divider(color: Int = R.color.line, top: Int = 12) =
        addView(View(context).apply { setBackgroundColor(getColor(color)) }, LinearLayout.LayoutParams(MATCH, dp(1)).apply { topMargin = dp(top) })

    // --- text and icons

    protected fun label(text: CharSequence, size: Float = 16f, bold: Boolean = false, soft: Boolean = false, color: Int? = null): TextView =
        WholeWords(this).apply {
            this.text = whole(text)
            textSize = size
            setTextColor(getColor(color ?: if (soft) R.color.ink_soft else R.color.ink))
            if (bold) typeface = Typeface.DEFAULT_BOLD
        }

    /** Before Android 9, a line is only as high as Latin letters need, which cuts off the lower parts of Telugu or Malayalam ones. */
    protected fun whole(text: CharSequence): CharSequence =
        if (Build.VERSION.SDK_INT >= 28 || text.isEmpty()) text else SpannableString(text).apply { setSpan(WholeLetters, 0, length, 0) }

    private object WholeLetters : LineHeightSpan.WithDensity {
        override fun chooseHeight(text: CharSequence, start: Int, end: Int, top: Int, height: Int, line: Paint.FontMetricsInt, paint: TextPaint) {
            val ink = Rect().also { paint.getTextBounds(text.toString(), start, end, it) }
            line.top = minOf(line.top, ink.top)
            line.ascent = minOf(line.ascent, ink.top)
            line.descent = maxOf(line.descent, ink.bottom)
            line.bottom = maxOf(line.bottom, ink.bottom)
        }

        override fun chooseHeight(text: CharSequence, start: Int, end: Int, top: Int, height: Int, line: Paint.FontMetricsInt) = Unit
    }

    /** With large text, some words are longer than their line. Such a text becomes a little smaller, instead of breaking the word. */
    private class WholeWords(c: Context) : TextView(c) {
        private var size = 0f

        override fun onMeasure(width: Int, height: Int) {
            if (size == 0f) size = textSize
            paint.textSize = size
            val room = MeasureSpec.getSize(width) - compoundPaddingLeft - compoundPaddingRight
            if (MeasureSpec.getMode(width) != MeasureSpec.UNSPECIFIED && room > 0) {
                val longest = text.split(WORDS).maxOf { paint.measureText(it) }
                if (longest > room) paint.textSize = size * room / longest * 0.99f
            }
            super.onMeasure(width, height)
        }

        override fun setTextSize(unit: Int, size: Float) {
            super.setTextSize(unit, size)
            this.size = textSize
        }

        private companion object { val WORDS = Regex("(?<=[-/])|[ \n]") }
    }

    /** Screen readers can jump from heading to heading. */
    protected fun TextView.asHeading() = apply { if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true }

    /** An icon or, without a [color] of its own, a picture. The text beside it says the same, so screen readers pass over it. */
    protected fun icon(res: Int, color: Int? = R.color.accent, size: Int = 24) = ImageView(this).apply {
        setImageResource(res)
        color?.let { imageTintList = ColorStateList.valueOf(getColor(it)) }
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        // Icons grow with the text beside them, pictures do not.
        dp(if (color == null) size else grown(size)).let { layoutParams = LinearLayout.LayoutParams(it, it) }
    }

    private fun grown(size: Int) = (size * resources.configuration.fontScale.coerceIn(1f, 1.4f)).toInt()

    /** Makes screen readers say [text] instead of the parts; [alone] if nothing around it reads it out already. */
    protected fun ViewGroup.readAs(text: String, alone: Boolean = true) {
        contentDescription = text
        if (alone && Build.VERSION.SDK_INT >= 28) isScreenReaderFocusable = true
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    protected enum class Tint(val ink: Int, val paper: Int) {
        ACCENT(R.color.accent, R.color.tint), DANGER(R.color.danger, R.color.danger_bg), OFF(R.color.ink_soft, R.color.bg)
    }

    /** An icon in a circle, for the beginning of a card. */
    protected fun badge(res: Int, tint: Tint = Tint.ACCENT) = ImageView(this).apply {
        setImageDrawable(badgeDrawable(res, tint))
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(BADGE), dp(BADGE)).apply { marginEnd = dp(12) }
    }

    private fun badgeDrawable(res: Int, tint: Tint): Drawable {
        val circle = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(getColor(tint.paper)) }
        return LayerDrawable(arrayOf(circle, tinted(res, tint.ink))).apply {
            dp(BADGE / 4).let { setLayerInset(1, it, it, it, it) }
            setBounds(0, 0, dp(BADGE), dp(BADGE))
        }
    }

    protected fun tinted(res: Int, color: Int, size: Int = 24): Drawable = getDrawable(res)!!.mutate().apply {
        setTint(getColor(color))
        dp(grown(size)).let { setBounds(0, 0, it, it) }
    }

    /** The title of a card or a part of one. */
    protected fun heading(text: String, res: Int, color: Int = R.color.accent) = row {
        minimumHeight = dp(32)
        addView(icon(res, color))
        space(12)
        addView(label(text, 17f, bold = true).asHeading(), weight())
    }

    // --- surfaces

    private fun rounded(color: Int, radius: Int, border: Boolean = false) = GradientDrawable().apply {
        setColor(getColor(color))
        cornerRadius = dp(radius).toFloat()
        if (border) setStroke(dp(1), getColor(R.color.line))
    }

    /** A soft background for a part of a card. */
    protected fun View.boxed(color: Int) {
        background = rounded(color, 12)
        setPadding(dp(10), dp(8), dp(10), dp(8))
    }

    /** Shows where the finger is, on something that is no button. */
    protected fun View.pressable() {
        background = RippleDrawable(ColorStateList.valueOf(getColor(R.color.line)), null, rounded(R.color.card, 12))
    }

    private fun ripple(shape: Drawable, color: Int = R.color.line) = RippleDrawable(ColorStateList.valueOf(getColor(color)), shape, null)

    /** [tight] if it begins and ends with controls, which bring enough room of their own. */
    protected fun LinearLayout.card(
        color: Int = R.color.card, tight: Boolean = false, onClick: (() -> Unit)? = null, fill: LinearLayout.() -> Unit,
    ) {
        val shape = rounded(color, 20, border = color == R.color.card)
        surface(if (onClick == null) shape else ripple(shape), if (tight) 6 else 16, onClick, fill)
    }

    /** Something to know about the screen. */
    protected fun LinearLayout.note(text: String, res: Int) = card(R.color.tint) {
        addView(row {
            addView(icon(res))
            space(12)
            addView(label(text), weight())
        })
    }

    /** A card with weather on its own sky. Text on it takes the colours that begin with on_sky. */
    protected fun LinearLayout.sky(colors: Pair<Int, Int>, onClick: (() -> Unit)? = null, fill: LinearLayout.() -> Unit) {
        val shape = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(getColor(colors.first), getColor(colors.second)))
        shape.cornerRadius = dp(24).toFloat()
        surface(if (onClick == null) shape else ripple(shape, R.color.on_sky_line), 16, onClick, fill)
    }

    private fun LinearLayout.surface(background: Drawable, room: Int, onClick: (() -> Unit)?, fill: LinearLayout.() -> Unit) {
        val c = column { setPadding(dp(16), dp(room), dp(16), dp(room)) }
        c.background = background
        onClick?.let { go -> c.setOnClickListener { go() } }
        c.fill()
        wide(c)
    }

    // --- controls

    /** The [primary] button of a screen, or one of second rank. */
    protected fun button(text: String, icon: Int? = null, primary: Boolean = true, onClick: () -> Unit): Button = MiddleButton(this).apply {
        plain(text, onClick)
        minHeight = dp(56)
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = ripple(rounded(if (primary) R.color.accent else R.color.card, 16, border = !primary))
        paint(if (primary) R.color.on_accent else R.color.accent, icon)
    }

    /** A place to go to: an icon with its name below. */
    protected fun tile(text: String, res: Int, tint: Tint = Tint.ACCENT, onClick: () -> Unit): Button {
        if (enlarged) return button(text, res, primary = false, onClick)
        return Button(this).apply {
            plain(text, onClick)
            textSize = 15f
            minHeight = dp(108)
            setPadding(dp(8), dp(14), dp(8), dp(12))
            background = ripple(rounded(R.color.card, 20, border = true))
            setTextColor(getColor(R.color.ink))
            compoundDrawablePadding = dp(8)
            setCompoundDrawablesRelative(null, badgeDrawable(res, tint), null, null)
        }
    }

    /** A question with a list of answers, each an icon and a text. */
    protected fun ask(title: String, answers: List<Pair<Int, String>>, pick: (Int) -> Unit) {
        val rows = object : ArrayAdapter<Pair<Int, String>>(this, 0, answers) {
            override fun getView(i: Int, old: View?, parent: ViewGroup) = row {
                minimumHeight = dp(56)
                setPadding(dp(24), dp(8), dp(24), dp(8))
                addView(icon(answers[i].first))
                space(16)
                addView(label(answers[i].second), weight())
            }
        }
        AlertDialog.Builder(this).setTitle(title).setAdapter(rows) { _, i -> pick(i) }.show()
    }

    protected fun textButton(text: String, color: Int = R.color.accent, icon: Int? = null, onClick: () -> Unit): Button =
        MiddleButton(this, android.R.attr.borderlessButtonStyle).apply {
            plain(text, onClick)
            minWidth = dp(48)
            minimumWidth = dp(48)
            minHeight = dp(48)
            paint(color, icon)
        }

    /** For a coloured card: a button of which only the edge and the text have a [color]. */
    protected fun outlined(text: String, color: Int, icon: Int? = null, onClick: () -> Unit): Button = textButton(text, color, icon, onClick).apply {
        val edge = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setStroke(dp(1), getColor(color)) }
        background = RippleDrawable(ColorStateList.valueOf(getColor(R.color.on_sky_line)), edge, rounded(R.color.card, 14))
        setPadding(dp(14), dp(8), dp(14), dp(8))
        minWidth = dp(72)
    }

    private fun Button.plain(text: String, onClick: () -> Unit) {
        this.text = whole(text)
        isAllCaps = false
        textSize = 16f
        stateListAnimator = null
        setOnClickListener { onClick() }
    }

    private fun Button.paint(color: Int, icon: Int?) {
        setTextColor(getColor(color))
        if (icon == null) return
        compoundDrawablePadding = dp(10)
        setCompoundDrawablesRelative(tinted(icon, color, 22), null, null, null)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL // MiddleButton moves both to the middle
    }

    /** Android puts the icon of a button at its edge, far from a text in the middle. This keeps them together. */
    private class MiddleButton(c: Context, style: Int = android.R.attr.buttonStyle) : Button(c, null, style) {
        override fun onDraw(canvas: Canvas) {
            val l = layout
            if (l != null && compoundDrawablesRelative[0] != null) {
                val text = (0 until l.lineCount).maxOfOrNull { l.getLineWidth(it) } ?: 0f
                canvas.translate((width - compoundPaddingLeft - compoundPaddingRight - text).coerceAtLeast(0f) / 2, 0f)
            }
            super.onDraw(canvas)
        }
    }

    /** A button with an icon alone, for which [name] is what a screen reader says. */
    protected fun iconButton(res: Int, name: String, color: Int = R.color.accent, circle: Boolean = false, onClick: () -> Unit) = ImageButton(this).apply {
        setImageDrawable(tinted(res, color))
        contentDescription = name
        val shape = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(if (circle) getColor(R.color.tint) else 0) }
        background = if (circle) InsetDrawable(ripple(shape), dp(4)) else RippleDrawable(ColorStateList.valueOf(getColor(R.color.line)), null, shape.apply { setColor(-1) })
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
        setOnClickListener { onClick() }
    }

    protected fun toggle(title: String, detail: String?, on: Boolean, icon: Int? = null, change: (Boolean) -> Unit): View = row {
        minimumHeight = dp(48)
        setPadding(0, dp(8), 0, dp(8))
        val switch = switch(title, on, change).apply { isFocusable = false }
        icon?.let { addView(icon(it)); space(12) }
        addView(column {
            addView(label(title, bold = icon != null))
            detail?.let { addView(label(it, 14f, soft = true)) }
            setPadding(0, 0, dp(12), 0)
        }, weight())
        addView(switch, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(-8); bottomMargin = dp(-8) }) // into the room of the row
        setOnClickListener { switch.toggle() }
        pressable()
        // For screen readers, too, the whole row is the switch.
        readAs(listOfNotNull(title, detail).joinToString(". "))
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = Switch::class.java.name
                info.isCheckable = true
                info.isChecked = switch.isChecked
            }
        }
    }

    protected fun switch(name: String, on: Boolean, change: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        contentDescription = name
        minHeight = dp(48)
        minWidth = dp(52)
        setOnCheckedChangeListener { _, v -> change(v) }
    }

    /** A number with minus and plus buttons. With [bare], the title is only for screen readers. */
    protected fun stepper(title: String, start: Int, range: IntRange, step: Int, bare: Boolean = false, change: (Int) -> Unit): View = row {
        var value = start
        val shown = label("", 18f, bold = true).apply { gravity = Gravity.CENTER; minWidth = dp(44) }
        val sides = ArrayList<View>()
        fun show() {
            shown.text = Messages.num(value.toDouble())
            sides.zip(listOf(value > range.first, value < range.last)).forEach { (side, possible) ->
                side.isEnabled = possible
                side.alpha = if (possible) 1f else 0.4f
            }
        }
        fun side(res: Int, name: Int, by: Int) = iconButton(res, "${getString(name)}: $title", circle = true) {
            // To the next multiple of the step, also from the end of a range such as 1 to 100 in steps of 10.
            value = ((if (by > 0) Math.floorDiv(value, step) + 1 else Math.floorDiv(value - 1, step)) * step).coerceIn(range)
            show()
            change(value)
        }
        sides += side(R.drawable.ic_less, R.string.less, -step)
        sides += side(R.drawable.ic_add, R.string.more, step)
        show()
        minimumHeight = dp(56)
        if (!bare) addView(label(title, soft = true).apply { setPadding(0, 0, dp(8), 0) }, weight())
        addView(sides[0])
        addView(shown)
        addView(sides[1])
    }

    /** One of several: a list or, if [beside] and all names fit, the parts of a bar. [used] is the width that something else takes. */
    protected fun choices(names: List<String>, selected: Int, beside: Boolean = false, used: Int = 0, pick: (Int) -> Unit) = RadioGroup(this).apply {
        val bar = beside && fit(names, used)
        if (bar) {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(R.color.bg, 16, border = true)
            dp(4).let { setPadding(it, it, it, it) }
        }
        names.forEachIndexed { i, name ->
            val choice = radio(name)
            choice.id = i + 1
            if (bar) choice.asPart()
            addView(choice, if (bar) RadioGroup.LayoutParams(0, MATCH, 1f) else RadioGroup.LayoutParams(MATCH, WRAP))
        }
        if (selected >= 0) check(selected + 1)
        setOnCheckedChangeListener { _, id -> if (id > 0) pick(id - 1) }
    }

    protected fun radio(name: String) = RadioButton(this).apply {
        // The page is always drawn with the right choice. When it is rebuilt, Android would give each button what
        // anything else with the same id has saved, and so change settings behind the user's back or even crash.
        isSaveFromParentEnabled = false // neither saved nor restored, whereas isSaveEnabled only prevents saving
        text = whole(name)
        textSize = 16f
        minHeight = dp(48)
        setPadding(dp(8), 0, 0, 0)
        setTextColor(getColor(R.color.ink))
    }

    /** Whether names fit beside each other into a card, of which something else takes [used]. */
    protected fun fit(names: List<String>, used: Int = 0): Boolean {
        val paint = label("", PART_TEXT, bold = true).paint
        val each = (minOf(resources.configuration.screenWidthDp, WIDEST) - 72 - used) / names.size - 16
        return names.all { paint.measureText(it) <= dp(each) }
    }

    private fun RadioButton.asPart() {
        val on = intArrayOf(android.R.attr.state_checked)
        val fill = StateListDrawable().apply { addState(on, rounded(R.color.accent, 12)) }
        setButtonDrawable(null)
        background = RippleDrawable(ColorStateList.valueOf(getColor(R.color.line)), fill, rounded(R.color.card, 12))
        setTextColor(ColorStateList(arrayOf(on, intArrayOf()), intArrayOf(getColor(R.color.on_accent), getColor(R.color.ink))))
        textSize = PART_TEXT
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(4), 0, dp(4), 0)
    }

    /** Something to type in below its title, which is its name for screen readers. */
    protected fun LinearLayout.titled(title: String, res: Int, field: EditText) {
        field.id = R.id.text_field
        field.isSaveFromParentEnabled = false // the page is always drawn with the right text
        val heading = heading(title, res)
        heading.getChildAt(heading.childCount - 1).run {
            id = R.id.text_title // or labelFor makes one up, which another view may have
            labelFor = R.id.text_field
        }
        addView(heading)
        wide(field, top = 8)
    }

    /** Calls back with the trimmed text after every keystroke. */
    protected fun textField(text: String, hint: Int, changed: (String) -> Unit = {}) = EditText(this).apply {
        setText(text)
        this.hint = getString(hint)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minHeight = dp(52)
        textSize = 17f
        fun field(edge: Int, width: Int) = rounded(R.color.bg, 14).apply { setStroke(dp(width), getColor(edge)) }
        background = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), field(R.color.accent, 2))
            addState(intArrayOf(), field(R.color.edge, 1))
        }
        setPadding(dp(14), dp(10), dp(14), dp(10))
        setTextColor(getColor(R.color.ink))
        setHintTextColor(getColor(R.color.ink_soft))
        addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: Editable) = changed(s.toString().trim())
        })
    }

    /** Shown while waiting for the network. */
    protected fun waiting(): View = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
        isIndeterminate = true
    }

    protected companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        const val WIDEST = 640
        private const val BADGE = 44
        private const val PART_TEXT = 15f
    }
}
