package org.weathervoice.app.alerts

import android.app.AlarmManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.util.Log
import org.weathervoice.app.core.DailySchedule
import org.weathervoice.app.core.MyAlertRules
import org.weathervoice.app.core.RiskRules
import org.weathervoice.app.data.Store
import org.weathervoice.app.data.Weather
import java.time.ZoneId

object Scheduler {
    private const val REGULAR = 3
    const val WHEN_ONLINE = 2
    private const val OLD_REGULAR = 1 // in version 1.0 it ran only with a connection

    /** Call when the app opens, after a restart and after settings change. */
    fun ensure(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        jobs.cancel(OLD_REGULAR)
        if (Store(context).places().isEmpty()) {
            jobs.cancelAll()
        } else if (jobs.getPendingJob(REGULAR) == null) {
            // Without a connection it still warns from the saved forecast: storms are when networks fail.
            jobs.schedule(job(context, REGULAR).setPeriodic(30 * 60_000L).build())
        }
        scheduleNext(context)
    }

    /** One check as soon as there is a connection, to replace a forecast that could not be refreshed. */
    fun checkWhenOnline(context: Context) {
        context.getSystemService(JobScheduler::class.java)
            .schedule(job(context, WHEN_ONLINE).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).build())
    }

    private fun job(c: Context, id: Int) = JobInfo.Builder(id, ComponentName(c, CheckJob::class.java)).setPersisted(true)

    fun canBeExact(c: Context) =
        Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    /** Sets the alarm for the next daily forecast, reminder or moment of the user's own alerts, whichever comes first. */
    fun scheduleNext(context: Context) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val store = Store(context)
        val now = System.currentTimeMillis()
        val nowSec = now / 1000
        val places = store.places()
        val alerts = store.alerts().filter { a -> a.on && places.any { a.appliesTo(it.id) } }
        val dangers = store.dangers().filter { it.on }
        val times = places.filter { it.rules.dailyOn }.flatMap { it.rules.dailyTimes } +
            alerts.filter { it.eveningBefore }.map { it.eveningAt }
        val moments = places.flatMap { p ->
            val forecast = Weather.cached(store, p.id, Checker.USABLE_AGE_MS) ?: return@flatMap emptyList()
            alerts.filter { it.appliesTo(p.id) }.mapNotNull { MyAlertRules.nextMoment(it, forecast, nowSec) } +
                dangers.filter { it.appliesTo(p.id) }.mapNotNull { RiskRules.next(it, forecast, store.risk(it.id, p.id), nowSec) }
        }.map { it * 1000 }
        val next = (moments + listOfNotNull(DailySchedule.next(times, now, ZoneId.systemDefault()))).minOrNull()
        if (next == null) {
            alarms.cancel(intent)
            return
        }
        try {
            if (canBeExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
                return
            }
        } catch (e: SecurityException) { // permission withdrawn in between
            Log.w("Scheduler", "Exact alarm refused", e)
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, intent)
    }

    /**
     * Hands texts found by the regular check to [VoiceService]. From Android 17 only a foreground
     * service is heard in the background, and Android lets one start from there only if the app has no
     * battery limits or an exact alarm has just gone off. False if neither is allowed.
     */
    fun speak(context: Context, texts: List<Utterance>): Boolean {
        if (VoiceService.start(context, VoiceService.SPEAK, texts)) return true
        if (!canBeExact(context)) return false
        val intent = PendingIntent.getBroadcast(
            context, 1, Intent(context, AlarmReceiver::class.java).putExtra(VoiceService.TEXTS, Utterance.encode(texts)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return try {
            context.getSystemService(AlarmManager::class.java)
                .setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime(), intent)
            true
        } catch (e: SecurityException) { // permission withdrawn in between
            false
        }
    }
}

/** A daily forecast, a reminder or a moment of the user's own alerts is due, or a warning is waiting to be spoken. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val waiting = Utterance.decode(intent?.getStringArrayExtra(VoiceService.TEXTS))
        if (waiting.isNotEmpty()) {
            VoiceService.start(context, VoiceService.SPEAK, waiting)
            return
        }
        Log.i("Scheduler", "Time for a check")
        Scheduler.scheduleNext(context)
        if (!VoiceService.start(context, VoiceService.CHECK)) Scheduler.checkWhenOnline(context)
    }
}

/** "Stop reminders" on the notification of a danger. */
class StopReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        intent?.data?.schemeSpecificPart?.let { stopReminders(context, it) }
    }

    companion object {
        /** Silence about this danger until it is over. A later one is announced again. */
        fun stopReminders(context: Context, key: String) {
            Store(context).stopRisk(key)
            Speaker.stop()
            Notifier.clear(context) { it == key }
            Scheduler.scheduleNext(context)
        }
    }
}

/** Restart, app update, clock change, or exact alarms just allowed: set the alarm again. */
class SystemReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != null) Scheduler.ensure(context)
    }
}

/** The regular half-hourly check, and the extra one when a connection returns. */
class CheckJob : JobService() {
    @Volatile private var speaker: Speaker? = null

    override fun onStartJob(params: JobParameters): Boolean {
        Thread {
            var again = false
            try {
                val result = Checker.run(this, Checker.REGULAR_MAX_AGE_MS)
                if (result.stale) {
                    // Repeating the extra check itself leaves growing pauses while the service is down.
                    if (params.jobId == Scheduler.WHEN_ONLINE) again = true else Scheduler.checkWhenOnline(this)
                }
                Scheduler.scheduleNext(this)
                if (result.speech.isNotEmpty() && !Scheduler.speak(this, result.speech)) {
                    // Heard only up to Android 16, and a job lasts 10 minutes at most.
                    val s = Speaker(this)
                    speaker = s
                    s.speak(result.speech, asked = false, holdMs = 5 * 60_000L)
                }
            } catch (e: RuntimeException) {
                Log.e("CheckJob", "Check failed", e)
            } finally {
                jobFinished(params, again)
            }
        }.start()
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        speaker?.cancel()
        return true
    }
}
