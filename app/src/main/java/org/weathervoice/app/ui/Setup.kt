package org.weathervoice.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.speech.tts.TextToSpeech
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Locator
import org.weathervoice.app.data.Store

/** The phone settings that alerts depend on, and how to reach each one. */
object Setup {
    class Step(val title: String, val fix: () -> Unit)

    /** What is still missing. [voiceMissing] comes from [checkVoice]. */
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
        if (store.places().any { it.isCurrent } && !Locator.allowedInBackground(a)) {
            step(a.getString(R.string.setup_location)) { askLocation(a) }
        }
        return out
    }

    private fun packageUri(c: Context) = Uri.fromParts("package", c.packageName, null)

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
        android.app.AlertDialog.Builder(a)
            .setTitle(a.getString(R.string.location_title))
            .setMessage(a.getString(R.string.location_body))
            .setNegativeButton(a.getString(R.string.cancel), null)
            .setPositiveButton(a.getString(R.string.continue_label)) { _, _ ->
                val prefs = a.getSharedPreferences("setup", Context.MODE_PRIVATE)
                val next = when {
                    !Locator.allowed(a) -> Manifest.permission.ACCESS_COARSE_LOCATION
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

    fun installVoice(a: Activity) {
        try {
            a.startActivity(Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA))
        } catch (e: ActivityNotFoundException) {
            open(a, Intent("com.android.settings.TTS_SETTINGS"))
        }
    }

    private fun open(a: Activity, i: Intent) = try {
        a.startActivity(i)
    } catch (e: ActivityNotFoundException) {
        a.startActivity(Intent(Settings.ACTION_SETTINGS))
    }

    /** Calls back on the main thread with whether [lang] can be spoken on this phone. */
    fun checkVoice(c: Context, lang: Lang, done: (Boolean) -> Unit) {
        var tts: TextToSpeech? = null
        tts = TextToSpeech(c.applicationContext) { status ->
            // Posted so that tts is assigned even if the engine answers immediately.
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                val t = tts
                done(status == TextToSpeech.SUCCESS && t != null && t.isLanguageAvailable(lang.locale) >= TextToSpeech.LANG_AVAILABLE)
                t?.shutdown()
            }
        }
    }

    const val LOCATION = 2
}
