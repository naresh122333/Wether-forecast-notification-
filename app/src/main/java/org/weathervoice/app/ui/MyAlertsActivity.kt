package org.weathervoice.app.ui

import android.content.Intent
import android.view.Gravity
import android.widget.LinearLayout
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.core.Dangers
import org.weathervoice.app.core.Measure
import org.weathervoice.app.core.MyAlert

/** The alerts the user made, or with [RISK] the high-risk list: switch on and off, open to change, or make a new one. */
class MyAlertsActivity : BaseActivity() {
    private val risk by lazy { intent.getBooleanExtra(RISK, false) }

    override fun onResume() {
        super.onResume()
        draw()
    }

    override fun onNewWeather() = draw()

    private fun draw(): Unit = screen(getString(if (risk) R.string.high_risk else R.string.my_alerts), back = true) {
        val alerts = if (risk) store.dangers() else store.alerts()
        if (risk) note(getString(R.string.risk_intro), R.drawable.ic_bell)
        else if (alerts.isEmpty()) note(getString(R.string.my_alerts_empty), R.drawable.ic_bell)
        alerts.forEach { alertCard(it) }
        wide(button(getString(if (risk) R.string.new_danger else R.string.new_alert), R.drawable.ic_add) { edit(null) }, top = 16)
    }

    private fun LinearLayout.alertCard(a: MyAlert) = card(onClick = { edit(a.id) }) {
        val weather = Messages.summary(this@MyAlertsActivity, a)
        val title = if (Dangers.isReadyMade(a.id)) getString(Messages.title(a)) else a.message.ifEmpty { weather }
        val place = a.placeId?.let(store::place)?.let { Messages.name(this@MyAlertsActivity, it) } ?: getString(R.string.all_places)
        addView(row {
            addView(badge(WeatherLook.icon(a), if (!a.on) Tint.OFF else if (risk) Tint.DANGER else Tint.ACCENT))
            addView(column {
                addView(label(title, 17f, bold = true))
                // "Thunderstorm" needs no explanation, "Extreme heat" does.
                if (title != weather && !(Dangers.isReadyMade(a.id) && a.uses(Measure.WEATHER))) addView(label(weather, 15f, soft = true))
                setPadding(0, 0, dp(12), 0)
            }, weight())
            addView(switch(title, a.on) { on ->
                save(a.copy(on = on))
                draw()
            })
        })
        if (!a.on) return@card
        divider()
        if (store.places().size > 1) detail(R.drawable.ic_place, place)
        if (risk) {
            val every = getString(if (a.everyMinutes == 30) R.string.every_30 else R.string.every_60)
            detail(R.drawable.ic_bell, "${getString(R.string.lead)}: ${a.hoursBefore} · $every")
        }
        when (val next = next(a)) {
            null -> detail(R.drawable.ic_calendar, noNext(a))
            else -> detail(R.drawable.ic_calendar, next, if (risk) R.color.danger else R.color.accent)
        }
    }

    private fun LinearLayout.detail(res: Int, text: String, color: Int = R.color.ink_soft) = wide(row {
        gravity = Gravity.TOP
        addView(icon(res, color, 18))
        space(10)
        addView(label(text, 14f, color = color), weight())
    }, top = 8)

    private fun edit(id: String?) =
        startActivity(Intent(this, AlertActivity::class.java).putExtra(AlertActivity.ID, id).putExtra(RISK, risk))

    companion object { const val RISK = "risk" }
}
