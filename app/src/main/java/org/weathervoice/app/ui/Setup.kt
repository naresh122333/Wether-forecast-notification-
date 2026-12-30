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
import android.os.SystemClock
import android.provider.Settings
import android.speech.tts.TextToSpeech
import org.weathervoice.app.R
import org.weathervoice.app.alerts.Notifier
import org.weathervoice.app.alerts.Scheduler
import org.weathervoice.app.alerts.Voices
import org.weathervoice.app.core.Heartbeat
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
        if (hasBatteryLimits(a)) {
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
        if (needsAutoStart(a, store)) {
            step(a.getString(R.string.setup_autostart)) {
                a.getSharedPreferences("setup", Context.MODE_PRIVATE).edit()
                    .putBoolean("autoStart", true).putBoolean("stopped", false).putLong("since", System.currentTimeMillis()).apply()
                openAutoStart(a)
            }
        }
        return out
    }

    /** These makers' phones stop every closed app unless its user allows otherwise. No app can see whether that is so. */
    private val STRICT = listOf("Xiaomi", "Oppo", "Realme", "OnePlus", "Vivo", "Huawei", "Honor", "Tecno", "Infinix", "itel")

    private fun hasBatteryLimits(a: Activity) = !a.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(a.packageName)

    /** Asked for once on phones that are known for it, and on any phone that has kept the closed app from working. */
    private fun needsAutoStart(a: Activity, store: Store): Boolean {
        val prefs = a.getSharedPreferences("setup", Context.MODE_PRIVATE)
        val since = prefs.getLong("since", 0) // when the closed app should have begun to check
        val now = System.currentTimeMillis()
        when {
            // Battery limits come first, and may be all there is.
            hasBatteryLimits(a) || store.places().isEmpty() -> if (since != 0L) prefs.edit().remove("since").apply()
            since == 0L -> prefs.edit().putLong("since", now).apply()
            // Remembered, because now that the app is open, the next check may come at any moment.
            Heartbeat.isStopped(store.lastCheck, since, now, SystemClock.elapsedRealtime()) -> prefs.edit().putBoolean("stopped", true).apply()
        }
        val strict = STRICT.any { Build.MANUFACTURER.startsWith(it, ignoreCase = true) } // some add "Mobile Limited"
        return prefs.getBoolean("stopped", false) || (strict && !prefs.getBoolean("autoStart", false))
    }

    /** Where makers keep the switch for it. None of these pages is part of Android, so each may be missing or closed to other apps. */
    private val AUTO_START = listOf(
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity", // Xiaomi, Redmi, Poco
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity", // Oppo, Realme
        "com.coloros.safecenter" to "com.coloros.safecenter.startupapp.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity", // Vivo, iQOO
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity", // Huawei, Honor
        "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
        "com.transsion.phonemaster" to "com.cyin.himgr.autostart.AutoStartActivity", // Tecno, Infinix, itel
        "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity",
        "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
    )

    private fun openAutoStart(a: Activity) {
        val opened = AUTO_START.any { (app, page) ->
            try {
                a.startActivity(Intent().setClassName(app, page))
                true
            } catch (e: ActivityNotFoundException) {
                false
            } catch (e: SecurityException) {
                false
            }
        }
        if (!opened) openAppSettings(a)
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
