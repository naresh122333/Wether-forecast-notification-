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
import org.weathervoice.app.R
import org.weathervoice.app.core.Heartbeat
import org.weathervoice.app.data.Store

object Scheduler {
    private const val REGULAR = 3
    const val WHEN_ONLINE = 2
    const val TEST = "test"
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

    /** Sets the alarm for whatever comes next, but not for anything before [notBeforeMs]. */
    fun scheduleNext(context: Context, notBeforeMs: Long = 0) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        val intent = PendingIntent.getBroadcast(
            context, 0, Intent(context, AlarmReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val store = Store(context)
        if (store.places().isEmpty()) {
            alarms.cancel(intent)
            return
        }
        val now = System.currentTimeMillis()
        setAlarm(context, listOfNotNull(Planner.wakeUp(store, now), Heartbeat.next(store.lastCheck, now)).min().coerceAtLeast(notBeforeMs), intent)
    }

    private fun setAlarm(context: Context, atMs: Long, intent: PendingIntent) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        try {
            if (canBeExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, intent)
                return
            }
        } catch (e: SecurityException) { // permission withdrawn in between
            Log.w("Scheduler", "Exact alarm refused", e)
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMs, intent)
    }

    /** Tells something in a minute, the way alerts are told, so that the user can close the app and see whether the phone lets it. */
    fun test(context: Context, said: Utterance) = setAlarm(
        context, System.currentTimeMillis() + 60_000,
        PendingIntent.getBroadcast(
            context, 2, Intent(context, AlarmReceiver::class.java).putExtra(VoiceService.TEXTS, Utterance.encode(listOf(said))).putExtra(TEST, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
    )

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

/** It is time for a check, or something is waiting to be spoken. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val waiting = Utterance.decode(intent?.getStringArrayExtra(VoiceService.TEXTS))
        if (waiting.isNotEmpty()) {
            if (intent?.hasExtra(Scheduler.TEST) == true) {
                Log.i("Scheduler", "Time for the test")
                Notifier.show(context, Scheduler.TEST, Notifier.Kind.MINE, R.string.test_closed, waiting.first())
            }
            VoiceService.start(context, VoiceService.SPEAK, waiting)
            return
        }
        Log.i("Scheduler", "Time for a check")
        // The check plans anew when it is done. If it should fail, the same alert must not wake the phone every minute.
        Scheduler.scheduleNext(context, System.currentTimeMillis() + 10 * 60_000L)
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
