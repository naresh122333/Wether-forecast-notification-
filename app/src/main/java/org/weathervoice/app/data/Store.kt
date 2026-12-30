package org.weathervoice.app.data

import android.content.Context
import android.content.SharedPreferences
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject
import org.weathervoice.app.core.AlertType
import org.weathervoice.app.core.Dangers
import org.weathervoice.app.core.Forecast
import org.weathervoice.app.core.Ledger
import org.weathervoice.app.core.Lookout
import org.weathervoice.app.core.Memory
import org.weathervoice.app.core.MyAlert
import org.weathervoice.app.core.OpenMeteo
import org.weathervoice.app.core.Outlook
import org.weathervoice.app.core.Place
import org.weathervoice.app.core.RiskState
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

    /** When the app last checked by itself, and since when it should have done so. */
    var lastCheck: Long by long("lastCheck")
    var watchedFrom: Long by long("watchedFrom")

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
        writeAlerts(saved().mapNotNull { a ->
            when {
                a.placeId != id -> a
                Dangers.isReadyMade(a.id) -> a.copy(placeId = null, on = false) // not suddenly for all other places
                else -> null
            }
        })
        prefs.edit().remove("ledger:$id").remove("daily:$id").remove("weather:$id").apply()
        forget { it.endsWith(":$id") }
    }

    private fun saved(): List<MyAlert> {
        val a = JSONArray(prefs.getString("alerts", "[]"))
        return List(a.length()) { MyAlert.from(a.getJSONObject(it)) }
    }

    /** The alerts the user made, without the dangers. */
    fun alerts(): List<MyAlert> = saved().filter { !it.highRisk }

    /** The high-risk list: the ready-made dangers the way the user has set them, then the user's own. */
    fun dangers(): List<MyAlert> {
        val changed = saved().filter { it.highRisk }
        return Dangers.all.map { d -> changed.firstOrNull { it.id == d.id } ?: d } + changed.filter { !Dangers.isReadyMade(it.id) }
    }

    fun alert(id: String) = (alerts() + dangers()).firstOrNull { it.id == id }

    /** Everything that is switched on for a place: built-in alerts, the user's own and dangers. */
    fun switchedOn(p: Place): List<MyAlert> =
        Outlook.builtIn(p.rules) + (alerts() + dangers()).filter { it.on && it.appliesTo(p.id) }

    /**
     * Adds or replaces an alert. What it has said before is forgotten if it now means something else.
     * Returns whether it is.
     */
    fun saveAlert(a: MyAlert): Boolean = synchronized(LOCK) {
        val before = alert(a.id)
        val all = saved()
        writeAlerts(if (all.any { it.id == a.id }) all.map { if (it.id == a.id) a else it } else all + a)
        val new = before == null || !a.onlySoundsDifferent(before)
        if (new) forget { it.startsWith("${a.id}:") }
        new
    }

    fun removeAlert(id: String) = synchronized(LOCK) {
        writeAlerts(saved().filter { it.id != id })
        forget { it.startsWith("$id:") }
    }

    private fun writeAlerts(all: List<MyAlert>) =
        prefs.edit().putString("alerts", JSONArray(all.map { it.toJson() }).toString()).apply()

    fun risk(danger: String, place: String) = RiskState.decode(prefs.getString(riskKey(danger, place), null))

    /** No more reminders about the event that [key] is about at present. */
    fun stopRisk(key: String) = synchronized(LOCK) {
        RiskState.decode(prefs.getString(key, null))?.let { prefs.edit().putString(key, it.copy(stopped = true).encode()).apply() }
    }

    /** Forgets what was said by the alerts and at the places whose "alert:place" matches. */
    private fun forget(matches: (String) -> Boolean) {
        val edit = prefs.edit()
        prefs.all.keys.filter { (it.startsWith("told:") || it.startsWith(RISK)) && matches(it.substringAfter(':')) }.forEach { edit.remove(it) }
        edit.apply()
    }

    private fun write(all: List<Place>) =
        prefs.edit().putString("places", JSONArray(all.map { it.toJson() }).toString()).apply()

    fun lookout(p: Place): Lookout {
        fun List<MyAlert>.here() = filter { it.on && it.appliesTo(p.id) }
        return Lookout(p.rules, dangers().here(), alerts().here())
    }

    /** What has been told about a place. */
    fun memory(id: String) = Memory(
        Ledger.decode(prefs.getString("ledger:$id", "").orEmpty()),
        alerts().associate { it.id to Told.decode(prefs.getString("told:${it.id}:$id", null)) },
        dangers().mapNotNull { d -> risk(d.id, id)?.let { d.id to it } }.toMap(),
    )

    /** Reads, decides and writes in a single step, so that a check cannot undo a press on "Stop reminders". */
    fun <T> remember(id: String, decide: (Memory) -> Pair<T, Memory>): T = synchronized(LOCK) {
        val (result, m) = decide(memory(id))
        val edit = prefs.edit().putString("ledger:$id", m.ledger.encode())
        for ((alert, t) in m.told) edit.putString("told:$alert:$id", t.encode())
        for (d in dangers()) edit.putString(riskKey(d.id, id), m.risks[d.id]?.encode())
        edit.apply()
        result
    }

    /** Forgets what was told about some kinds of weather, because the limits for them have changed. */
    fun forgetTold(id: String, vararg types: AlertType) = remember(id) { Unit to it.copy(ledger = it.ledger.without(types.toList())) }
    fun forgetWeather(id: String) = prefs.edit().remove("ledger:$id").remove("weather:$id").apply()

    fun lastDaily(id: String, default: Long) = prefs.getLong("daily:$id", default)
    fun setLastDaily(id: String, ms: Long) = prefs.edit().putLong("daily:$id", ms).apply()

    /** The service's raw answers for a place, kept so the app can show and read them offline. */
    fun saveWeather(id: String, w: RawWeather) = prefs.edit().putString(
        "weather:$id", JSONObject().put("at", w.fetchedMs).put("forecast", w.forecast).put("air", w.air).toString(),
    ).apply()

    fun weather(id: String): RawWeather? {
        val saved = prefs.getString("weather:$id", null) ?: return null
        READ[id]?.let { (text, weather) -> if (text === saved) return weather } // the screens ask at every touch
        val o = JSONObject(saved)
        return RawWeather(o.getLong("at"), o.getString("forecast"), if (o.has("air")) o.getString("air") else null)
            .also { READ[id] = saved to it }
    }

    /** Calls [changed] on the main thread whenever weather or reminders change, until the returned function is called. */
    fun watch(changed: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("weather:") == true || key?.startsWith(RISK) == true) changed()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener) // Android itself would forget it; the result keeps it
        return { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    private fun bool(key: String, default: Boolean) = Pref({ prefs.getBoolean(key, default) }) { prefs.edit().putBoolean(key, it).apply() }
    private fun int(key: String, default: Int) = Pref({ prefs.getInt(key, default) }) { prefs.edit().putInt(key, it).apply() }

    private fun long(key: String) = Pref({ prefs.getLong(key, 0) }) { prefs.edit().putLong(key, it).apply() }

    private class Pref<T>(val read: () -> T, val save: (T) -> Unit) {
        operator fun getValue(o: Any?, p: kotlin.reflect.KProperty<*>) = read()
        operator fun setValue(o: Any?, p: kotlin.reflect.KProperty<*>, v: T) = save(v)
    }

    companion object {
        private val LOCK = Any()
        private val READ = ConcurrentHashMap<String, Pair<String, RawWeather>>()
        private const val RISK = "risk:"

        /** Names the reminders about one danger at one place, here and in the notification. */
        fun riskKey(danger: String, place: String) = "$RISK$danger:$place"
    }
}

class RawWeather(val fetchedMs: Long, val forecast: String, val air: String?) {
    val parsed: Forecast by lazy { OpenMeteo.parseForecast(forecast, air) }
}
