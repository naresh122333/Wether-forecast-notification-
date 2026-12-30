package org.weathervoice.app.core

import kotlin.math.ceil

/** [value] is what is spoken: percent, degrees, km/h or index. [time] is when it starts, epoch seconds. */
data class Alert(val type: AlertType, val value: Double, val time: Long, val severe: Boolean)

fun Alert.isAloud(r: Rules) = r.limit(type).aloud && (type != AlertType.RAIN || severe || value >= r.likelyAt)

/**
 * How bad the weather of an alert is said to be. If it becomes worse than that, it is news again. Likely rain stands out from
 * slighter rain, which is told as well; it deserves an alert of its own, but no way around quiet hours.
 */
enum class Level { USUAL, LIKELY, SEVERE }

/** An alert with how long its weather lasts: all of it, and the part that is as bad as [level] says. */
data class Found(val alert: Alert, val level: Level, val whole: Period, val worst: Period)

object AlertRules {
    /** The highest chance of rain in these hours, NaN if none is known. */
    fun peak(hours: List<Hour>) = hours.map { it.rainChance }.filterNot { it.isNaN() }.maxOrNull() ?: Double.NaN

    /**
     * From what chance on an hour counts as rainy, in a time in which the chance goes up to [peak]. The time that is told has to
     * fit the percentage that is told: with a low limit, 5 percent in an hour and 75 percent in five hours would otherwise
     * become "in an hour, 75 percent". Limits from 50 percent on count as they are.
     */
    fun rainFrom(peak: Double, limits: List<Int>): Int {
        val reached = limits.filter { it <= peak }.maxOrNull() ?: return limits.min()
        return maxOf(reached, ceil(peak / 2).toInt())
    }

    const val HEAVY_RAIN_MM = 20.0
    private const val SEVERE_GUST = 75.0
    private const val SEVERE_HEAT = 45.0
    private const val STORM_CODE = 95

    /** Rain stands for storms, too: they are the same weather. */
    private val KINDS = listOf(AlertType.RAIN, AlertType.HOT, AlertType.WIND, AlertType.UV, AlertType.AQI, AlertType.COLD)

    private fun reading(t: AlertType, h: Hour) = when (t) {
        AlertType.STORM, AlertType.RAIN -> h.rainChance
        AlertType.HOT, AlertType.COLD -> h.temp
        AlertType.WIND -> h.gust
        AlertType.UV -> h.uv
        AlertType.AQI -> h.aqi
    }

    private fun holds(h: Hour, t: AlertType, r: Rules) = when (t) {
        AlertType.COLD -> h.temp <= r.cold.value
        AlertType.STORM, AlertType.RAIN -> h.rainChance >= r.rain.value || h.rainMm >= HEAVY_RAIN_MM || h.code >= STORM_CODE
        else -> reading(t, h) >= r.limit(t).value
    }

    /** What is worse than usual in some weather, the worst first. */
    private class Worse(val level: Level, val type: AlertType, val holds: (Hour) -> Boolean)

    private fun worse(t: AlertType, r: Rules): List<Worse> = when (t) {
        AlertType.STORM, AlertType.RAIN -> listOfNotNull(
            Worse(Level.SEVERE, AlertType.STORM) { it.code >= STORM_CODE },
            Worse(Level.SEVERE, AlertType.RAIN) { it.rainMm >= HEAVY_RAIN_MM },
            if (r.tellsSlightRain) Worse(Level.LIKELY, AlertType.RAIN) { it.rainChance >= r.likelyAt } else null,
        )
        AlertType.HOT -> listOf(Worse(Level.SEVERE, t) { it.temp >= SEVERE_HEAT })
        AlertType.WIND -> listOf(Worse(Level.SEVERE, t) { it.gust >= SEVERE_GUST })
        else -> emptyList()
    }

    private fun period(run: List<Hour>) = Period(run.first().time, run.last().time + 3600)

    /** What there is within the hours ahead, whether it has been told or not. Two showers are two alerts. */
    fun find(f: Forecast, r: Rules, nowSec: Long): List<Found> {
        fun near(run: List<Hour>) = run.filter { it.time + 3600 > nowSec && it.time <= nowSec + r.leadHours * 3600L }
        val out = ArrayList<Found>()
        for (t in KINDS) if (r.limit(t).on) for (run in f.hours.runs { holds(it, t, r) }) {
            val hours = near(run)
            if (hours.isEmpty()) continue
            // Only the worst of it is told.
            val parts = worse(t, r).firstNotNullOfOrNull { w -> run.runs(w.holds).filter { near(it).isNotEmpty() }.map { w to it }.ifEmpty { null } }
            if (parts == null) out += Found(alert(t, Level.USUAL, hours, hours, r), Level.USUAL, period(run), period(run))
            else parts.mapTo(out) { (w, part) -> Found(alert(w.type, w.level, hours, near(part), r), w.level, period(run), period(part)) }
        }
        return out
    }

    /** What to say about the [hours] of some weather that are near, or about the [part] of them that is worse. */
    private fun alert(t: AlertType, l: Level, hours: List<Hour>, part: List<Hour>, r: Rules): Alert {
        val severe = l == Level.SEVERE
        if (t != AlertType.RAIN && t != AlertType.STORM) {
            val readings = part.map { reading(t, it) }
            return Alert(t, if (t == AlertType.COLD) readings.min() else readings.max(), hours.first().time, severe)
        }
        if (severe) return Alert(t, peak(hours), part.first().time, true)
        val chance = peak(part)
        val from = rainFrom(chance, listOf(if (l == Level.LIKELY) r.likelyAt else r.rain.value))
        return Alert(t, chance, part.first { it.rainChance >= from }.time, false)
    }

    /** When there is next something new, if the forecast stays as it is: in a minute if there is now. */
    fun next(f: Forecast, r: Rules, told: Ledger, nowSec: Long): Long? {
        fun news(at: Long) = find(f, r, at).any { told.isNew(it, at) }
        if (news(nowSec)) return nowSec + 60
        val beginnings = KINDS.filter { r.limit(it).on }.flatMap { t ->
            f.hours.runs { holds(it, t, r) }.flatMap { run -> listOf(run) + worse(t, r).flatMap { run.runs(it.holds) } }
        }.map { it.first().time - r.leadHours * 3600L }
        return (beginnings + told.again()).filter { it > nowSec }.distinct().sorted().firstOrNull(::news)
    }
}

/**
 * What was already told for one place, so that the same weather is not repeated at every check. Weather that goes on is
 * told again after some hours; worse weather, or another shower, at any time.
 */
data class Ledger(private val told: List<Entry> = emptyList()) {
    /** Told at [at] to be as bad as [level] during [worst], and to last for [whole]. */
    data class Entry(val type: AlertType, val at: Long, val level: Level, val whole: Period, val worst: Period)

    fun isNew(x: Found, nowSec: Long): Boolean {
        val type = x.alert.type
        return told.none { e ->
            nowSec - e.at in 0 until pause(e.type) && e.whole.meets(x.whole) && when {
                type == AlertType.RAIN && e.type == AlertType.STORM -> true // rain left over after a storm that was told
                type != e.type -> false
                x.level == e.level -> e.worst.meets(x.worst)
                else -> x.level < e.level
            }
        }
    }

    fun after(x: Found, nowSec: Long) =
        Ledger(told.filter { nowSec - it.at < pause(it.type) } + Entry(x.alert.type, nowSec, x.level, x.whole, x.worst))

    /** With other limits, the same weather deserves a fresh look. */
    fun without(types: Collection<AlertType>) = Ledger(told.filter { it.type !in types })

    /** When weather that goes on may be told again. */
    fun again() = told.map { it.at + pause(it.type) }

    fun encode() = told.joinToString(";") { "${it.type},${it.at},${it.level},${it.whole.start},${it.whole.end},${it.worst.start},${it.worst.end}" }

    companion object {
        private fun pause(t: AlertType) = 3600L * when (t) {
            AlertType.STORM, AlertType.RAIN, AlertType.WIND -> 6
            else -> 12
        }

        fun decode(s: String) = Ledger(s.split(';').mapNotNull { part ->
            val p = part.split(',')
            val type = AlertType.entries.firstOrNull { it.name == p[0] } ?: return@mapNotNull null
            val at = p.getOrNull(1)?.toLongOrNull() ?: return@mapNotNull null
            if (p.size < 7) { // up to version 1.7: whether it was severe, whether it was likely, and nothing about how long
                val level = if (p.getOrNull(2) == "true") Level.SEVERE else if (p.getOrNull(3) == "true") Level.LIKELY else Level.USUAL
                return@mapNotNull Period(0, at + pause(type)).let { Entry(type, at, level, it, it) }
            }
            val n = p.drop(3).map { it.toLongOrNull() ?: return@mapNotNull null }
            Entry(type, at, Level.entries.firstOrNull { it.name == p[2] } ?: return@mapNotNull null, Period(n[0], n[1]), Period(n[2], n[3]))
        })
    }
}
