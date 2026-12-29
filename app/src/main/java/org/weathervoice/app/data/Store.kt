package org.weathervoice.app.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.weathervoice.app.core.Ledger
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.Told

/** Everything the app remembers. It stays on the phone. */
class Store(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("weather_voice", Context.MODE_PRIVATE)

    var languageChosen: Boolean by bool("languageChosen", false)
    var language: Lang
        get() = Lang.of(prefs.getString("language", null))
        set(v) = prefs.edit().putString("language", v.code).apply()

    var readAloud: Boolean by bool("readAloud", true)
    var quietOn: Boolean by bool("quietOn", true)
    var quietFrom: Int by int("quietFrom", 22 * 60)
    var quietTo: Int by int("quietTo", 6 * 60)
    var respectSilent: Boolean by bool("respectSilent", true)
    var severeOverride: Boolean by bool("severeOverride", true)
    var speedPercent: Int by int("speedPercent", 100)

    fun places(): List<Place> {
        val a = JSONArray(prefs.getString("places", "[]"))
        return List(a.length()) { Place.from(a.getJSONObject(it)) }
    }

    fun place(id: String) = places().firstOrNull { it.id == id }

    fun add(p: Place) = synchronized(LOCK) {
        write(places() + p)
        setLastDaily(p.id, System.currentTimeMillis()) // daily times count from now on
    }

    /** Reads, changes and writes one place in a single step, so a check and the screen cannot undo each other. */
    fun update(id: String, change: (Place) -> Place) =
        synchronized(LOCK) { write(places().map { if (it.id == id) change(it) else it }) }

    /** Removes a place with everything about it, including the user's alerts for that place alone. */
    fun remove(id: String) = synchronized(LOCK) {
        write(places().filter { it.id != id })
        writeAlerts(alerts().filter { it.placeId != id })
        prefs.edit().remove("ledger:$id").remove("daily:$id").remove("weather:$id").apply()
        forgetTold { it.endsWith(":$id") }
    }

    fun alerts(): List<MyAlert> {
        val a = JSONArray(prefs.getString("alerts", "[]"))
        return List(a.length()) { MyAlert.from(a.getJSONObject(it)) }
    }

    fun alert(id: String) = alerts().firstOrNull { it.id == id }

    /** Adds or replaces an alert. What it has said before is forgotten, as it may now mean something else. */
    fun saveAlert(a: MyAlert) = synchronized(LOCK) {
        val all = alerts()
        writeAlerts(if (all.any { it.id == a.id }) all.map { if (it.id == a.id) a else it } else all + a)
        forgetTold { it.startsWith("told:${a.id}:") }
    }

    fun removeAlert(id: String) = synchronized(LOCK) {
        writeAlerts(alerts().filter { it.id != id })
        forgetTold { it.startsWith("told:$id:") }
    }

    private fun writeAlerts(all: List<MyAlert>) =
        prefs.edit().putString("alerts", JSONArray(all.map { it.toJson() }).toString()).apply()

    fun told(alert: String, place: String) = Told.decode(prefs.getString("told:$alert:$place", null))
    fun saveTold(alert: String, place: String, t: Told) = prefs.edit().putString("told:$alert:$place", t.encode()).apply()

    private fun forgetTold(which: (String) -> Boolean) {
        val edit = prefs.edit()
        prefs.all.keys.filter { it.startsWith("told:") && which(it) }.forEach { edit.remove(it) }
        edit.apply()
    }

    private fun write(all: List<Place>) =
        prefs.edit().putString("places", JSONArray(all.map { it.toJson() }).toString()).apply()

    fun ledger(id: String) = Ledger.decode(prefs.getString("ledger:$id", "").orEmpty())
    fun saveLedger(id: String, l: Ledger) = prefs.edit().putString("ledger:$id", l.encode()).apply()
    fun clearLedger(id: String) = prefs.edit().remove("ledger:$id").apply()
    fun forgetWeather(id: String) = prefs.edit().remove("ledger:$id").remove("weather:$id").apply()

    fun lastDaily(id: String, default: Long) = prefs.getLong("daily:$id", default)
    fun setLastDaily(id: String, ms: Long) = prefs.edit().putLong("daily:$id", ms).apply()

    /** The service's raw answers for a place, kept so the app can show and read them offline. */
    fun saveWeather(id: String, w: RawWeather) = prefs.edit().putString(
        "weather:$id", JSONObject().put("at", w.fetchedMs).put("forecast", w.forecast).put("air", w.air).toString(),
    ).apply()

    fun weather(id: String): RawWeather? = prefs.getString("weather:$id", null)?.let {
        val o = JSONObject(it)
        RawWeather(o.getLong("at"), o.getString("forecast"), if (o.has("air")) o.getString("air") else null)
    }

    /** Calls [changed] on the main thread whenever weather is stored, until the returned function is called. */
    fun onNewWeather(changed: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("weather:") == true) changed()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener) // Android itself would forget it; the result keeps it
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun bool(key: String, default: Boolean) = Pref({ prefs.getBoolean(key, default) }) { prefs.edit().putBoolean(key, it).apply() }
    private fun int(key: String, default: Int) = Pref({ prefs.getInt(key, default) }) { prefs.edit().putInt(key, it).apply() }

    private class Pref<T>(val read: () -> T, val save: (T) -> Unit) {
        operator fun getValue(o: Any?, p: kotlin.reflect.KProperty<*>) = read()
        operator fun setValue(o: Any?, p: kotlin.reflect.KProperty<*>, v: T) = save(v)
    }

    private companion object { val LOCK = Any() }
}

class RawWeather(val fetchedMs: Long, val forecast: String, val air: String?)
