package org.weathervoice.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.Voices
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Locator
import org.weathervoice.app.data.Store

/** The phone settings that alerts depend on, and how to reach each one. */
object Setup {
    class Step(val title: String, val fix: () -> Unit)

    /** What is still missing. [voiceMissing] comes from [voiceInstalled]. */
    fun missing(a: Activity, store: Store, voiceMissing: Boolean): List<Step> {
        val out = ArrayList<Step>()
        fun step(title: String, fix: () -> Unit) { out += Step(title, fix) }

        if (!a.getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            step(a.getString(R.string.setup_notifications)) { askNotifications(a) }
        }
        if (voiceMissing && store.readAloud) {
            step(a.getString(R.string.setup_voice, store.language.label)) { installVoice(a) }
        }
        if (!a.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(a.packageName)) {
            step(a.getString(R.string.setup_battery)) { unlimitedBattery(a) }
        }
        if (Build.VERSION.SDK_INT >= 31 && !Scheduler.canBeExact(a)) {
            step(a.getString(R.string.setup_alarms)) {
                open(a, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, packageUri(a)))
            }
        }
        if (store.places().any { it.isCurrent }) {
            if (!Locator.switchedOn(a)) {
                step(a.getString(R.string.setup_location_on)) { open(a, Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
            }
            if (!Locator.allowedInBackground(a)) step(a.getString(R.string.setup_location)) { askLocation(a) }
        }
        return out
    }

    private fun packageUri(c: Context) = Uri.fromParts("package", c.packageName, null)

    @SuppressLint("InlinedApi") // the permission is only asked for on Android 13 and later
    private fun askNotifications(a: Activity) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val prefs = a.getSharedPreferences("setup", Context.MODE_PRIVATE)
        // Android shows its own question only until it is refused; after that only settings help.
        if (Build.VERSION.SDK_INT >= 33 && (!prefs.getBoolean("asked", false) || a.shouldShowRequestPermissionRationale(permission))) {
            prefs.edit().putBoolean("asked", true).apply()
            a.requestPermissions(arrayOf(permission), 1)
        } else {
            open(a, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName))
        }
    }

    @SuppressLint("BatteryLife") // prompt spoken alerts are what the app is for
    private fun unlimitedBattery(a: Activity) =
        open(a, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, packageUri(a)))

    /** Explains first, then asks for the background step, which Android wants asked separately. */
    fun askLocation(a: Activity) {
        val background = Locator.allowed(a)
        val body = a.getString(R.string.location_body) + if (background) " " + a.getString(R.string.location_always) else ""
        android.app.AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.location_title))
            .setMessage(body)
            .setNegativeButton(a.getString(R.string.cancel), null)
            .setPositiveButton(a.getString(R.string.continue_label)) { _, _ ->
                val prefs = a.getSharedPreferences("setup", Context.MODE_PRIVATE)
                val next = when {
                    !background -> Manifest.permission.ACCESS_COARSE_LOCATION
                    Build.VERSION.SDK_INT >= 29 -> Manifest.permission.ACCESS_BACKGROUND_LOCATION
                    else -> return@setPositiveButton
                }
                if (!prefs.getBoolean(next, false) || a.shouldShowRequestPermissionRationale(next)) {
                    prefs.edit().putBoolean(next, true).apply()
                    a.requestPermissions(arrayOf(next), LOCATION)
                } else {
                    openAppSettings(a)
                }
            }.show()
    }

    fun openAppSettings(a: Activity) = open(a, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri(a)))

    /** Android's page for one kind of notification, where its sound is chosen. */
    fun openSound(a: Activity, channel: String) {
        Notifier.createChannels(a) // or there may be no such page yet
        open(a, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, a.packageName)
            .putExtra(Settings.EXTRA_CHANNEL_ID, channel))
    }

    /** Google's engine has all the languages offered here, so it is where a missing voice comes from. */
    fun installVoice(a: Activity) {
        val installed = try {
            a.packageManager.getPackageInfo(Voices.GOOGLE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }
        val choices = if (installed) {
            listOf(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA).setPackage(Voices.GOOGLE))
        } else {
            listOf(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${Voices.GOOGLE}")))
        } + Intent("com.android.settings.TTS_SETTINGS") + Intent(Settings.ACTION_SETTINGS)
        for (i in choices) {
            try {
                a.startActivity(i)
                return
            } catch (e: ActivityNotFoundException) {
                continue
            }
        }
    }

    /** Opens the phone's settings if nothing can handle [i]. */
    fun open(a: Activity, i: Intent) = try {
        a.startActivity(i)
    } catch (e: ActivityNotFoundException) {
        a.startActivity(Intent(Settings.ACTION_SETTINGS))
    }

    /** Whether the voice for [lang] is on this phone. Call from a background thread. */
    fun voiceInstalled(c: Context, lang: Lang): Boolean {
        val opened = Voices.open(c, lang) ?: return false
        opened.tts.shutdown()
        return opened.fit == Voices.Fit.INSTALLED
    }

    const val LOCATION = 2
}
