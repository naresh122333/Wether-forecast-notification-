package org.weathervoice.app.alerts

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import java.util.concurrent.Executors

/** Keeps the app alive while it checks a due forecast and speaks. */
class VoiceService : Service() {
    private val worker = Executors.newSingleThreadExecutor()
    @Volatile private var speaker: Speaker? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            speaker?.cancel()
        } else {
            val n = Notifier.serviceNotification(this)
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(Notifier.SERVICE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(Notifier.SERVICE_ID, n)
            }
        }
        val action = intent?.action
        val texts = intent?.getStringArrayExtra(TEXTS).orEmpty().map(Utterance::decode)
        worker.execute {
            try {
                when (action) {
                    CHECK -> awake {
                        val result = Checker.run(this)
                        Scheduler.scheduleNextDaily(this)
                        if (result.needsRetry) Scheduler.checkSoon(this)
                        say(result.speech, asked = false)
                    }
                    SPEAK -> awake { say(texts, asked = false) }
                    SPEAK_NOW -> awake { say(texts, asked = true) }
                }
            } catch (e: RuntimeException) {
                Log.e(TAG, "Task $action failed", e)
            } finally {
                stopSelf(startId) // only ends the service once the newest request is done
            }
        }
        return START_NOT_STICKY
    }

    private fun say(texts: List<Utterance>, asked: Boolean) {
        val s = Speaker(this)
        speaker = s
        s.speak(texts, asked, HOLD_MS)
        speaker = null
    }

    private fun awake(work: () -> Unit) {
        val lock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WeatherVoice:speak")
        lock.acquire(HOLD_MS + 5 * 60_000)
        try { work() } finally { if (lock.isHeld) lock.release() }
    }

    override fun onDestroy() {
        speaker?.cancel()
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        /** Check all places, then speak what is new. */
        const val CHECK = "check"
        /** Speak texts, subject to the quiet rules. */
        const val SPEAK = "speak"
        /** Speak texts because the user asked. */
        const val SPEAK_NOW = "speak_now"
        const val STOP = "stop"
        const val TEXTS = "texts"
        private const val HOLD_MS = 20 * 60_000L
        private const val TAG = "VoiceService"

        /** False if Android does not let the app start speaking from the background right now. */
        fun start(c: Context, action: String, texts: List<Utterance> = emptyList()): Boolean = try {
            c.startForegroundService(
                Intent(c, VoiceService::class.java).setAction(action)
                    .putExtra(TEXTS, texts.map { it.encode() }.toTypedArray()),
            )
            true
        } catch (e: IllegalStateException) { // ForegroundServiceStartNotAllowedException on Android 12+
            Log.w(TAG, "Foreground start refused", e)
            false
        }
    }
}
