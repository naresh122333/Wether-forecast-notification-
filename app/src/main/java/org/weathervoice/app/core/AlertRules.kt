package org.weathervoice.app.core

/** [value] is what is spoken: percent, degrees, km/h or index. [time] is when it starts, epoch seconds. */
data class Alert(val type: AlertType, val value: Double, val time: Long, val severe: Boolean)

/** A likely shower deserves a second alert without overriding quiet hours. */
fun Alert.highChance(r: Rules) = type == AlertType.RAIN && value >= r.rainVoiceAt
fun Alert.readAloud(r: Rules) = r.limit(type).aloud && (type != AlertType.RAIN || severe || highChance(r))

object AlertRules {
    const val HEAVY_RAIN_MM = 20.0
    private const val SEVERE_GUST = 75.0
    private const val SEVERE_HEAT = 45.0

    fun evaluate(f: Forecast, r: Rules, nowSec: Long): List<Alert> {
        val window = f.hours.filter { it.time + 3600 > nowSec && it.time <= nowSec + r.leadHours * 3600L }
        val out = ArrayList<Alert>()

        if (r.rain.on) {
            val storm = window.firstOrNull { it.code >= 95 }
            val heavy = window.firstOrNull { it.rainMm >= HEAVY_RAIN_MM }
            val rain = window.firstOrNull { it.rainChance >= r.rain.value }
            val chance = window.mapNotNull { it.rainChance.takeUnless(Double::isNaN) }.maxOrNull() ?: Double.NaN
            when {
                storm != null -> out += Alert(AlertType.STORM, chance, storm.time, true)
                heavy != null -> out += Alert(AlertType.RAIN, chance, heavy.time, true)
                rain != null -> out += Alert(AlertType.RAIN, chance, rain.time, false)
            }
        }

        fun above(type: AlertType, limit: Limit, severeAt: Double, read: (Hour) -> Double) {
            if (!limit.on) return
            val hits = window.filter { read(it) >= limit.value }
            if (hits.isEmpty()) return
            val peak = hits.maxOf(read)
            out += Alert(type, peak, hits.first().time, peak >= severeAt)
        }
        above(AlertType.HOT, r.hot, SEVERE_HEAT) { it.temp }
        above(AlertType.WIND, r.wind, SEVERE_GUST) { it.gust }
        above(AlertType.UV, r.uv, Double.MAX_VALUE) { it.uv }
        above(AlertType.AQI, r.aqi, Double.MAX_VALUE) { it.aqi }

        if (r.cold.on) {
            val hits = window.filter { it.temp <= r.cold.value }
            if (hits.isNotEmpty()) out += Alert(AlertType.COLD, hits.minOf { it.temp }, hits.first().time, false)
        }
        return out
    }
}

/** What was already announced for one place, so the same weather is not repeated at every check. */
class Ledger(private val sent: MutableMap<AlertType, Entry> = HashMap()) {
    data class Entry(val at: Long, val severe: Boolean, val high: Boolean = false)

    fun shouldSend(a: Alert, nowSec: Long, high: Boolean = false): Boolean {
        // Rain left over after an announced storm is not news.
        if (a.type == AlertType.RAIN && recent(AlertType.STORM, nowSec) != null) return false
        val last = recent(a.type, nowSec) ?: return true
        return !last.severe && (a.severe || (high && !last.high))
    }

    fun record(a: Alert, nowSec: Long, high: Boolean = false) { sent[a.type] = Entry(nowSec, a.severe, high) }

    private fun recent(t: AlertType, nowSec: Long) = sent[t]?.takeIf { nowSec - it.at in 0 until hours(t) * 3600L }

    private fun hours(t: AlertType) = when (t) {
        AlertType.STORM, AlertType.RAIN, AlertType.WIND -> 6
        else -> 12
    }

    fun encode() = sent.entries.joinToString(";") { "${it.key},${it.value.at},${it.value.severe},${it.value.high}" }

    companion object {
        fun decode(s: String): Ledger {
            val m = HashMap<AlertType, Entry>()
            for (part in s.split(';')) {
                val p = part.split(',')
                val type = AlertType.entries.firstOrNull { it.name == p[0] } ?: continue
                if (p.size in 3..4) m[type] = Entry(p[1].toLongOrNull() ?: continue, p[2] == "true", p.getOrNull(3) == "true")
            }
            return Ledger(m)
        }
    }
}
