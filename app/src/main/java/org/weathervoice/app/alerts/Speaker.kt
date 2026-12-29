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
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Reads texts aloud with the phone's own voices. Blocking: use from a background thread. */
class Speaker(private val context: Context) {
    private val store = Store(context)
    private val audio = context.getSystemService(AudioManager::class.java)
    private val cancelled = AtomicBoolean()

    /** Whether the chosen language can be spoken, as far as is known. */
    private var native = true
    private var count = 0
    @Volatile private var answering = false

    fun cancel() = cancelled.set(true)

    /**
     * [asked] means the user pressed a button, so only a phone call can keep it quiet.
     * [holdMs] is how long to wait for a call to end before leaving it to the written notification.
     * Returns how many texts were spoken to the end.
     */
    fun speak(texts: List<Utterance>, asked: Boolean, holdMs: Long): Int {
        if (texts.isEmpty() || (!asked && !store.readAloud)) return 0
        val deadline = SystemClock.elapsedRealtime() + holdMs
        answering = asked
        setCurrent(this)
        try {
            return speak(Voices.open(context, store.language) ?: return 0, texts, asked, deadline)
        } finally {
            setCurrent(null)
        }
    }

    private fun speak(opened: Voices.Opened, texts: List<Utterance>, asked: Boolean, deadline: Long): Int {
        val tts = opened.tts
        try {
            native = opened.fit != Voices.Fit.NONE
            if (!native) Voices.use(tts, Lang.ENGLISH)
            tts.setSpeechRate(store.speedPercent / 100f)
            if (!asked) SystemClock.sleep(1000) // let the notification sound finish
            val spoken = texts.count { u -> speakOne(tts, u, asked, deadline) }
            Log.i(TAG, "Spoke $spoken of ${texts.size} in ${if (native) store.language.code else "en (fallback)"}")
            return spoken
        } finally {
            tts.stop()
            tts.shutdown()
        }
    }

    private fun speakOne(tts: TextToSpeech, u: Utterance, asked: Boolean, deadline: Long): Boolean {
        while (!cancelled.get()) {
            // Decided again after every wait: quiet hours may have begun during the call.
            val gate = gate(u, asked)
            when (gate) {
                Gate.MUTE -> return false
                Gate.HOLD -> {
                    if (SystemClock.elapsedRealtime() >= deadline) return false
                    SystemClock.sleep(3000)
                }
                // A voice may stumble over the spaces that keep a time in one piece on the screen.
                Gate.SPEAK, Gate.SPEAK_LOUD -> when (play(tts, (if (native) u.text else u.english).replace('\u00A0', ' '), gate == Gate.SPEAK_LOUD)) {
                    Played.DONE -> return true
                    Played.CALL_STARTED -> Unit // go round again and wait for it to end
                    Played.FAILED -> {
                        if (cancelled.get()) return false
                        // An online voice without a connection, or one still downloading: English beats silence.
                        if (!native || Voices.use(tts, Lang.ENGLISH) == Voices.Fit.NONE) return false
                        native = false
                    }
                }
            }
        }
        return false
    }

    private fun gate(u: Utterance, asked: Boolean): Gate {
        if (asked) return if (inCall()) Gate.HOLD else Gate.SPEAK
        val filter = context.getSystemService(NotificationManager::class.java).currentInterruptionFilter
        val dnd = filter != NotificationManager.INTERRUPTION_FILTER_ALL && filter != NotificationManager.INTERRUPTION_FILTER_UNKNOWN
        return SpeechGate.decide(
            u.severe || u.always, inCall(), Notifier.quietNow(store),
            phoneSilent = dnd || audio.ringerMode != AudioManager.RINGER_MODE_NORMAL,
            respectSilent = store.respectSilent, severeOverride = u.always || store.severeOverride,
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
            val current = "alert-${++count}"
            fun end(id: String?, done: Boolean) {
                if (id != current) return // a late word about an earlier, interrupted text
                ok.set(done)
                finished.countDown()
            }
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) = end(id, true)
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) = end(id, false)
                override fun onError(id: String?, code: Int) {
                    Log.w(TAG, "Speech failed with code $code")
                    end(id, false)
                }
                override fun onStop(id: String?, interrupted: Boolean) = end(id, false)
            })
            if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, current) != TextToSpeech.SUCCESS) return Played.FAILED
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

    companion object {
        private const val TAG = "Speaker"
        @Volatile private var current: Speaker? = null
        private val watchers = CopyOnWriteArraySet<() -> Unit>()

        val isSpeaking get() = current != null

        /** Ends what is being read now. */
        fun stop() { current?.cancel() }

        /** Ends it only if the user had asked for it, so not a warning. */
        fun stopAnswer() { current?.let { if (it.answering) it.cancel() } }

        /** Calls [changed] on some thread when reading begins or ends, until the returned function is called. */
        fun watch(changed: () -> Unit): () -> Unit {
            watchers += changed
            return { watchers -= changed }
        }

        private fun setCurrent(s: Speaker?) {
            current = s
            watchers.forEach { it() }
        }
    }
}
