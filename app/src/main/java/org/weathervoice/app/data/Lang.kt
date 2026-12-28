package org.weathervoice.app.data

import android.content.Context
import android.content.res.Configuration
import java.util.Locale

/** Languages offered for both text and voice. The choice is separate from the phone's language. */
enum class Lang(val code: String, val label: String) {
    ENGLISH("en", "English"),
    HINDI("hi", "हिन्दी"),
    TELUGU("te", "తెలుగు"),
    TAMIL("ta", "தமிழ்"),
    KANNADA("kn", "ಕನ್ನಡ"),
    MALAYALAM("ml", "മലയാളം"),
    MARATHI("mr", "मराठी"),
    BENGALI("bn", "বাংলা");

    val locale: Locale get() = Locale(code, "IN")

    /** A context whose strings come from this language. */
    fun wrap(base: Context): Context {
        val config = Configuration(base.resources.configuration)
        config.setLocale(locale)
        return base.createConfigurationContext(config)
    }

    companion object {
        fun of(code: String?) = entries.firstOrNull { it.code == code } ?: ENGLISH
    }
}
