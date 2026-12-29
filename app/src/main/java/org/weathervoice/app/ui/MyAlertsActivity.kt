package org.weathervoice.app.ui

import android.content.Intent
import android.widget.LinearLayout
import android.widget.Switch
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
        if (risk) card { addView(label(getString(R.string.risk_intro))) }
        else if (alerts.isEmpty()) card { addView(label(getString(R.string.my_alerts_empty))) }
        alerts.forEach { alertCard(it) }
        wide(button(getString(if (risk) R.string.new_danger else R.string.new_alert)) { edit(null) }, top = 16)
    }

    private fun LinearLayout.alertCard(a: MyAlert) = card(onClick = { edit(a.id) }) {
        val weather = Messages.summary(this@MyAlertsActivity, a)
        val title = if (Dangers.isReadyMade(a.id)) getString(Messages.title(a)) else a.message.ifEmpty { weather }
        val place = a.placeId?.let(store::place)?.let { Messages.name(this@MyAlertsActivity, it) } ?: getString(R.string.all_places)
        addView(row {
            addView(column {
                addView(label(title, 17f, bold = true))
                // "Thunderstorm" needs no explanation, "Extreme heat" does.
                if (title != weather && !(Dangers.isReadyMade(a.id) && a.uses(Measure.WEATHER))) addView(label(weather, 15f))
                if (store.places().size > 1) addView(label(place, 14f, soft = true))
                if (risk) {
                    val every = getString(if (a.everyMinutes == 30) R.string.every_30 else R.string.every_60)
                    addView(label("${getString(R.string.lead)}: ${a.hoursBefore} · $every", 14f, soft = true))
                }
                if (a.on) when (val next = next(a)) {
                    null -> addView(label(noNext(a), 14f, soft = true))
                    else -> addView(label(next, 14f).apply { setTextColor(getColor(if (risk) R.color.danger else R.color.accent)) })
                }
                setPadding(0, 0, dp(12), 0)
            }, weight())
            addView(Switch(context).apply {
                isChecked = a.on
                contentDescription = title
                setOnCheckedChangeListener { _, on ->
                    save(a.copy(on = on))
                    draw()
                }
            })
        })
    }

    private fun edit(id: String?) =
        startActivity(Intent(this, AlertActivity::class.java).putExtra(AlertActivity.ID, id).putExtra(RISK, risk))

    companion object { const val RISK = "risk" }
}
