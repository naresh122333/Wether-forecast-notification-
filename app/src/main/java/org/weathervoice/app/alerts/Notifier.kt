package org.weathervoice.app.alerts

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import org.weathervoice.app.R
import org.weathervoice.app.core.QuietHours
import org.weathervoice.app.data.Store
import org.weathervoice.app.ui.MainActivity
import java.time.LocalTime

object Notifier {
    enum class Kind { DAILY, ALERT, LIKELY, SEVERE, MINE, RISK }

    /** Likely rain, so that it can have a sound of its own. */
    const val LIKELY = "likely"

    const val SERVICE_ID = 1
    private const val ALERT_ID = 2

    fun quietNow(s: Store): Boolean {
        val t = LocalTime.now()
        return s.quietOn && QuietHours.contains(s.quietFrom, s.quietTo, t.hour * 60 + t.minute)
    }

    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)

    /** Safe to repeat; it also renames the channels after a language change. */
    fun createChannels(context: Context) {
        val c = Store(context).language.wrap(context)
        fun channel(id: String, name: Int, importance: Int) = NotificationChannel(id, c.getString(name), importance)
        manager(context).createNotificationChannels(
            listOf(
                channel("risk", R.string.high_risk, NotificationManager.IMPORTANCE_HIGH),
                channel("severe", R.string.ch_severe, NotificationManager.IMPORTANCE_HIGH),
                channel(LIKELY, R.string.likely_rain, NotificationManager.IMPORTANCE_HIGH),
                channel("alerts", R.string.ch_alerts, NotificationManager.IMPORTANCE_HIGH),
                channel("mine", R.string.my_alerts, NotificationManager.IMPORTANCE_HIGH),
                channel("daily", R.string.ch_daily, NotificationManager.IMPORTANCE_DEFAULT),
                channel("quiet", R.string.ch_quiet, NotificationManager.IMPORTANCE_LOW),
                channel("service", R.string.ch_service, NotificationManager.IMPORTANCE_LOW),
            ),
        )
    }

    /**
     * The text already names the place, so the title says what it is about. A second one with the same [tag]
     * replaces the first. [reminds] adds a button that ends the reminders, for which the tag is their key.
     */
    fun show(context: Context, tag: String, kind: Kind, title: Int, said: Utterance, reminds: Boolean = false) {
        createChannels(context)
        val store = Store(context)
        val c = store.language.wrap(context)
        val overrides = said.always || (kind == Kind.SEVERE && store.severeOverride)
        val channel = when {
            quietNow(store) && !overrides -> "quiet"
            kind == Kind.SEVERE -> "severe"
            kind == Kind.LIKELY -> LIKELY
            kind == Kind.ALERT -> "alerts"
            kind == Kind.MINE -> "mine"
            kind == Kind.RISK -> "risk"
            else -> "daily"
        }
        val address = Uri.fromParts("alert", tag, null) // makes each notification's buttons its own
        val listen = Intent(context, VoiceService::class.java).setAction(VoiceService.SPEAK_NOW).setData(address)
            .putExtra(VoiceService.TEXTS, Utterance.encode(listOf(said)))
        val listenIntent = PendingIntent.getForegroundService(context, 0, listen, FLAGS)
        val n = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notify)
            .setColor(context.getColor(R.color.icon_bg))
            .setContentTitle(c.getString(title))
            .setContentText(said.text)
            .setStyle(Notification.BigTextStyle().bigText(said.text))
            .setCategory(if (overrides) Notification.CATEGORY_ALARM else Notification.CATEGORY_RECOMMENDATION)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(openApp(context))
            .addAction(Notification.Action.Builder(null, c.getString(R.string.action_listen), listenIntent).build())
        if (reminds) {
            val stop = PendingIntent.getBroadcast(context, 0, Intent(context, StopReceiver::class.java).setData(address), FLAGS)
            n.addAction(Notification.Action.Builder(null, c.getString(R.string.stop_reminders), stop).build())
        }
        manager(context).notify(tag, ALERT_ID, n.build()) // a no-op without the notification permission
    }

    /** Takes down the notifications whose tag matches. */
    fun clear(context: Context, matches: (String) -> Boolean) = manager(context).run {
        activeNotifications.forEach { n -> n.tag?.let { if (matches(it)) cancel(it, n.id) } }
    }

    fun serviceNotification(context: Context): Notification {
        createChannels(context)
        val c = Store(context).language.wrap(context)
        val stop = PendingIntent.getService(
            context, 0, Intent(context, VoiceService::class.java).setAction(VoiceService.STOP), FLAGS,
        )
        return Notification.Builder(context, "service")
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(c.getString(R.string.service_running))
            .setContentIntent(openApp(context))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, c.getString(R.string.action_stop), stop).build())
            .build()
    }

    private fun openApp(c: Context) = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), FLAGS)

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
}
