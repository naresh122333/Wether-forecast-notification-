package org.weathervoice.app.ui

import android.os.Bundle
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Utterance
import org.weathervoice.app.alerts.VoiceService
import org.weathervoice.app.data.Lang

class SettingsActivity : BaseActivity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        draw()
    }

    private fun draw(): Unit = screen(getString(R.string.settings), back = true) {
        card {
            addView(label(getString(R.string.language), bold = true))
            addView(choices(Lang.entries.map { it.label }, Lang.entries.indexOf(store.language)) { i ->
                store.language = Lang.entries[i]
                Notifier.createChannels(context)
                recreate()
            })
        }
        card {
            addView(toggle(getString(R.string.read_aloud), getString(R.string.read_aloud_desc), store.readAloud) { store.readAloud = it })
            addView(label(getString(R.string.speed), bold = true).apply { setPadding(0, dp(14), 0, 0) })
            val speeds = listOf(80, 100, 125)
            val names = listOf(R.string.slow, R.string.normal, R.string.fast).map { getString(it) }
            addView(choices(names, speeds.indexOf(store.speedPercent)) { store.speedPercent = speeds[it] })
            wide(button(getString(R.string.test_voice), primary = false) { test() })
        }
        card {
            addView(toggle(getString(R.string.quiet_hours), null, store.quietOn) { store.quietOn = it; draw() })
            if (store.quietOn) {
                addView(timeRow(R.string.quiet_from, store.quietFrom) { store.quietFrom = it; draw() })
                addView(timeRow(R.string.quiet_to, store.quietTo) { store.quietTo = it; draw() })
            }
        }
        card { addView(toggle(getString(R.string.respect_silent), null, store.respectSilent) { store.respectSilent = it }) }
        card {
            addView(toggle(getString(R.string.severe_override), getString(R.string.severe_desc), store.severeOverride) { store.severeOverride = it })
        }
        card(onClick = { Setup.openAppSettings(this@SettingsActivity) }) {
            addView(label(getString(R.string.phone_help), bold = true))
            addView(label(getString(R.string.phone_help_desc), 14f, soft = true))
        }
    }

    private fun test() {
        val english = Lang.ENGLISH.wrap(this).getString(R.string.test_message)
        VoiceService.start(this, VoiceService.SPEAK_NOW, listOf(Utterance(getString(R.string.test_message), english)))
        background({ Setup.voiceInstalled(this, store.language) }) { installed -> if (!installed) Setup.installVoice(this) }
    }
}
