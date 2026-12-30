package org.weathervoice.app.ui

import android.app.AlertDialog
import android.os.Bundle
import android.widget.LinearLayout
import android.widget.RadioButton
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.Utterance
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.data.Lang

class SettingsActivity : BaseActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        draw()
    }

    private fun draw(): Unit = screen(getString(R.string.settings), back = true) {
        card { languages() }
        card(tight = true) {
            addView(toggle(getString(R.string.read_aloud), getString(R.string.read_aloud_desc), store.readAloud, R.drawable.ic_listen) { store.readAloud = it })
        }
        card {
            addView(heading(getString(R.string.speed), R.drawable.ic_speed))
            val speeds = listOf(80, 100, 125)
            val names = listOf(R.string.slow, R.string.normal, R.string.fast).map { getString(it) }
            wide(choices(names, speeds.indexOf(store.speedPercent), beside = true) { store.speedPercent = speeds[it] }, top = 8)
            wide(button(getString(R.string.test_voice), R.drawable.ic_listen, primary = false) { test() })
            wide(button(getString(R.string.test_closed), R.drawable.ic_clock, primary = false) { testClosed() }, top = 8)
        }
        card(tight = true) {
            addView(toggle(getString(R.string.quiet_hours), null, store.quietOn, R.drawable.ic_night) { store.quietOn = it; draw() })
            if (store.quietOn) {
                addView(timeRow(R.string.quiet_from, store.quietFrom) { store.quietFrom = it; draw() })
                addView(timeRow(R.string.quiet_to, store.quietTo) { store.quietTo = it; draw() })
            }
        }
        card(tight = true) {
            addView(toggle(getString(R.string.respect_silent), null, store.respectSilent, R.drawable.ic_silent) { store.respectSilent = it })
        }
        card(tight = true) {
            addView(toggle(getString(R.string.severe_override), getString(R.string.severe_desc), store.severeOverride, R.drawable.ic_risk) { store.severeOverride = it })
        }
        card(onClick = { Setup.openAppSettings(this@SettingsActivity) }) {
            addView(row {
                addView(icon(R.drawable.ic_help))
                space(12)
                addView(column {
                    addView(label(getString(R.string.phone_help), bold = true))
                    addView(label(getString(R.string.phone_help_desc), 14f, soft = true))
                }, weight())
                space(8)
                addView(icon(R.drawable.ic_open, R.color.ink_soft))
            })
        }
    }

    /** In two columns, so that the other settings are in sight as well. */
    private fun LinearLayout.languages() {
        addView(heading(getString(R.string.language), R.drawable.ic_language))
        var now: RadioButton? = null
        for (some in Lang.entries.chunked(if (enlarged) 1 else 2)) addView(row {
            for (lang in some) addView(radio(lang.label).apply {
                isChecked = lang == store.language
                if (isChecked) now = this
                setOnClickListener {
                    if (lang == store.language) return@setOnClickListener
                    now?.isChecked = false
                    store.language = lang
                    Notifier.createChannels(context)
                    recreate()
                }
            }, weight())
        })
    }

    private fun testMessage() = Utterance(getString(R.string.test_message), Lang.ENGLISH.wrap(this).getString(R.string.test_message), always = true)

    private fun test() {
        VoiceService.start(this, VoiceService.SPEAK_NOW, listOf(testMessage()))
        background({ Setup.voiceInstalled(this, store.language) }) { installed -> if (!installed) Setup.installVoice(this) }
    }

    /** Nobody has to wait for rain to find out whether the phone stops the closed app. */
    private fun testClosed() {
        Scheduler.test(this, testMessage())
        AlertDialog.Builder(this).setMessage(whole(getString(R.string.test_closed_how))).setPositiveButton(getString(R.string.ok), null).show()
    }
}
