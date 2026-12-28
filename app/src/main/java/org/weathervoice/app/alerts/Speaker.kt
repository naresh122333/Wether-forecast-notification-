package org.weathervoice.app.alerts

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import org.weathervoice.app.core.Gate
import org.weathervoice.app.core.SpeechGate
import org.weathervoice.app.data.Lang
import org.weathervoice.app.data.Store
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Reads texts aloud with the phone's own voices. Blocking: use from a background thread. */
class Speaker(private val context: Context) {
    private val store = Store(context)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val cancelled = AtomicBoolean()

    fun cancel() = cancelled.set(true)

    /**
     * [asked] means the user pressed a button, so only a phone call can keep it quiet.
     * [holdMs] is how long to wait for a call to end before leaving it to the written notification.
     * Returns how many texts were spoken to the end.
     */
    fun speak(texts: List<Utterance>, asked: Boolean, holdMs: Long): Int {
        if (texts.isEmpty() || (!asked && !store.readAloud)) return 0
        val deadline = SystemClock.elapsedRealtime() + holdMs
        val ready = CountDownLatch(1)
        var status = TextToSpeech.ERROR
        val tts = TextToSpeech(context.applicationContext) { status = it; ready.countDown() }
        try {
            if (!ready.await(20, TimeUnit.SECONDS) || status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "No text-to-speech engine available")
                return 0
            }
            val native = tts.setLanguage(store.language.locale) >= TextToSpeech.LANG_AVAILABLE
            if (!native) tts.setLanguage(Lang.ENGLISH.locale)
            tts.setSpeechRate(store.speedPercent / 100f)
            val spoken = texts.count { u -> speakOne(tts, u, if (native) u.text else u.english, asked, deadline) }
            Log.i(TAG, "Spoke $spoken of ${texts.size}, chosen voice available: $native")
            return spoken
        } finally {
            tts.stop()
            tts.shutdown()
        }
    }

    private fun speakOne(tts: TextToSpeech, u: Utterance, text: String, asked: Boolean, deadline: Long): Boolean {
        while (!cancelled.get()) {
            // Decided again after every wait: quiet hours may have begun during the call.
            val gate = gate(u.severe, asked)
            when (gate) {
                Gate.MUTE -> return false
                Gate.HOLD -> {
                    if (SystemClock.elapsedRealtime() >= deadline) return false
                    SystemClock.sleep(3000)
                }
                Gate.SPEAK, Gate.SPEAK_LOUD -> when (play(tts, text, gate == Gate.SPEAK_LOUD)) {
                    Played.DONE -> return true
                    Played.FAILED -> return false
                    Played.CALL_STARTED -> Unit // go round again and wait for it to end
                }
            }
        }
        return false
    }

    private fun gate(severe: Boolean, asked: Boolean): Gate {
        if (asked) return if (inCall()) Gate.HOLD else Gate.SPEAK
        val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        val dnd = filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        return SpeechGate.decide(
            severe, inCall(), Notifier.quietNow(store),
            phoneSilent = dnd || audio.ringerMode != AudioManager.RINGER_MODE_NORMAL,
            respectSilent = store.respectSilent, severeOverride = store.severeOverride,
        )
    }

    /** Ringing, phone calls and internet calls. Needs no permission. */
    private fun inCall() = audio.mode != AudioManager.MODE_NORMAL

    private enum class Played { DONE, FAILED, CALL_STARTED }

    private fun play(tts: TextToSpeech, text: String, loud: Boolean): Played {
        val attributes = AudioAttributes.Builder()
            .setUsage(if (loud) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
        tts.setAudioAttributes(attributes)
        // Lowers music while speaking. Android may refuse it in the background; speech works regardless.
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attributes).setOnAudioFocusChangeListener { }.build()
        audio.requestAudioFocus(focus)
        try {
            val finished = CountDownLatch(1)
            val ok = AtomicBoolean()
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) { ok.set(true); finished.countDown() }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = finished.countDown()
                override fun onError(id: String?, code: Int) {
                    Log.w(TAG, "Speech failed with code $code")
                    finished.countDown()
                }
                override fun onStop(id: String?, interrupted: Boolean) = finished.countDown()
            })
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "alert") != TextToSpeech.SUCCESS) return Played.FAILED
            val limit = SystemClock.elapsedRealtime() + 90_000
            while (!finished.await(300, TimeUnit.MILLISECONDS)) {
                if (inCall()) { tts.stop(); return Played.CALL_STARTED }
                if (cancelled.get() || SystemClock.elapsedRealtime() > limit) { tts.stop(); return Played.FAILED }
            }
            return if (ok.get()) Played.DONE else Played.FAILED
        } finally {
            audio.abandonAudioFocusRequest(focus)
        }
    }

    private companion object { const val TAG = "Speaker" }
}
