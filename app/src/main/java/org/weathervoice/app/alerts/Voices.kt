package org.weathervoice.app.alerts

import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.util.Log
import org.weathervoice.app.data.Lang
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Finds a speech engine and a voice for a language. Blocking: use from a background thread. */
object Voices {
    const val GOOGLE = "com.google.android.tts"
    private const val TAG = "Voices"

    /** How well an engine can speak a language. ONLINE voices need a connection while speaking. */
    enum class Fit { NONE, ONLINE, INSTALLED }

    class Opened(val tts: TextToSpeech, val fit: Fit)

    /**
     * Opens the phone's default engine, or Google's if that one speaks the language better: phones
     * often default to an engine with few Indian languages. Close the result with shutdown().
     */
    fun open(context: Context, lang: Lang): Opened? {
        val main = start(context, null) ?: return null
        val fit = use(main, lang)
        if (fit != Fit.INSTALLED && main.defaultEngine != GOOGLE && main.engines.any { it.name == GOOGLE }) {
            val google = start(context, GOOGLE)
            if (google != null) {
                val googleFit = use(google, lang)
                if (googleFit > fit) {
                    main.shutdown()
                    return Opened(google, googleFit)
                }
                google.shutdown()
            }
        }
        return Opened(main, fit)
    }

    private fun start(context: Context, engine: String?): TextToSpeech? {
        val ready = CountDownLatch(1)
        var status = TextToSpeech.ERROR
        val tts = TextToSpeech(context.applicationContext, { status = it; ready.countDown() }, engine)
        if (ready.await(20, TimeUnit.SECONDS) && status == TextToSpeech.SUCCESS) return tts
        Log.w(TAG, "Speech engine ${engine ?: "(default)"} did not start")
        tts.shutdown()
        return null
    }

    /** Switches the engine to the best voice it has for the language. */
    fun use(tts: TextToSpeech, lang: Lang): Fit {
        if (tts.setLanguage(lang.locale) < TextToSpeech.LANG_AVAILABLE) return Fit.NONE
        val voices = try {
            tts.voices?.filter { it.locale.language == lang.code || it.locale.isO3Language == lang.locale.isO3Language }
        } catch (e: RuntimeException) { // some engines fail here instead of returning nothing
            Log.w(TAG, "No voice list", e)
            null
        }
        // An engine without a voice list has already said all it can: the language is available.
        if (voices.isNullOrEmpty()) return Fit.INSTALLED

        val default = tts.voice
        fun best(from: List<Voice>) = from.firstOrNull { it == default } ?: from.maxByOrNull { it.quality }
        val present = voices.filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
        best(present.filter { !it.isNetworkConnectionRequired })?.let { tts.voice = it; return Fit.INSTALLED }
        best(present)?.let { tts.voice = it; return Fit.ONLINE }
        return Fit.NONE
    }
}
