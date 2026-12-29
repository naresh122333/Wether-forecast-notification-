package org.weathervoice.app.ui

import android.content.Intent
import android.widget.LinearLayout
import android.widget.Switch
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Messages
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.core.MyAlert

/** The alerts the user made: switch on and off, open to change, or make a new one. */
class MyAlertsActivity : BaseActivity() {
    override fun onResume() {
        super.onResume()
        draw()
    }

    private fun draw() = screen(getString(R.string.my_alerts), back = true) {
        val alerts = store.alerts()
        if (alerts.isEmpty()) card { addView(label(getString(R.string.my_alerts_empty))) }
        alerts.forEach { alertCard(it) }
        wide(button(getString(R.string.new_alert)) { edit(null) }, top = 16)
    }

    private fun LinearLayout.alertCard(a: MyAlert) = card(onClick = { edit(a.id) }) {
        val weather = Messages.summary(this@MyAlertsActivity, a)
        val title = a.message.ifEmpty { weather }
        val place = a.placeId?.let(store::place)?.let { Messages.name(this@MyAlertsActivity, it) } ?: getString(R.string.all_places)
        addView(row {
            addView(column {
                addView(label(title, 17f, bold = true))
                if (a.message.isNotEmpty()) addView(label(weather, 15f))
                addView(label(place, 14f, soft = true))
                setPadding(0, 0, dp(12), 0)
            }, weight())
            addView(Switch(context).apply {
                isChecked = a.on
                contentDescription = title
                setOnCheckedChangeListener { _, on ->
                    store.saveAlert(a.copy(on = on))
                    Scheduler.scheduleNext(context)
                }
            })
        })
    }

    private fun edit(id: String?) = startActivity(Intent(this, AlertActivity::class.java).putExtra(AlertActivity.ID, id))
}
