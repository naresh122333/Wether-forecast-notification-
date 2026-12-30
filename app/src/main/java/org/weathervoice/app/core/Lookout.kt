package org.weathervoice.app.core

import java.time.Instant
import java.time.ZoneId

/** What has been told about one place: about its limits, by own alert, and by danger as long as one is ahead or going on. */
data class Memory(
    val ledger: Ledger = Ledger(),
    val told: Map<String, Told> = emptyMap(),
    val risks: Map<String, RiskState> = emptyMap(),
)

/** One thing to tell about a place. */
sealed interface News {
    data class OfDanger(val danger: MyAlert, val step: RiskStep) : News
    data class OfMine(val alert: MyAlert, val due: Due) : News
    data class OfLimit(val found: Found) : News
}

/**
 * Everything that is switched on for one place: its limits, and the dangers and own alerts that apply to it. Only here is
 * decided what is told and when, so that the closed app wakes up for it and the screen can say what comes next.
 */
class Lookout(private val rules: Rules, private val dangers: List<MyAlert>, private val mine: List<MyAlert>) {

    /** What to tell now, and what is remembered from then on. */
    fun look(f: Forecast, m: Memory, nowSec: Long, zone: ZoneId): Pair<List<News>, Memory> {
        val news = ArrayList<News>()
        // Dangers that are ahead or going on, and own alerts told right now, each with its time.
        val known = ArrayList<Pair<MyAlert, Period>>()

        val risks = m.risks.toMutableMap()
        for (d in dangers) {
            val step = RiskRules.step(d, f, m.risks[d.id], nowSec)
            if (step.word != null) news += News.OfDanger(d, step)
            if (step.state == null) risks -= d.id else risks[d.id] = step.state
            if (step.state != null && step.event != null) known += d to Period(step.event.start, step.event.end)
        }

        val told = m.told.toMutableMap()
        for (a in mine) {
            val before = m.told[a.id] ?: Told()
            val due = MyAlertRules.due(a, f, before, nowSec, minutes(nowSec, zone)) ?: continue
            news += News.OfMine(a, due)
            told[a.id] = before.after(due, f.localEpochDay(nowSec))
            known += a to Period(due.event.start, due.event.end)
        }

        var ledger = m.ledger
        for (x in AlertRules.find(f, rules, nowSec)) {
            if (!ledger.isNew(x, nowSec)) continue
            ledger = ledger.after(x, nowSec)
            if (known.none { (a, time) -> a.replaces(x, time) }) news += News.OfLimit(x)
        }
        return news to Memory(ledger, told, risks)
    }

    /** One notification for the same weather, unless that of the limit would be heard and the other not. */
    private fun MyAlert.replaces(x: Found, time: Period) = covers(x.alert.type) && time.meets(x.worst) &&
        (aloud || !x.alert.isAloud(rules)) && (highRisk || important || !x.alert.severe)

    /**
     * The checks that are worth their while if the forecast stays as it is: when, and what each will tell, which can be
     * nothing. What is due already comes in a minute.
     */
    fun ahead(f: Forecast, m: Memory, nowSec: Long, zone: ZoneId): Sequence<Pair<Long, List<News>>> = sequence {
        val end = f.hours.lastOrNull()?.time ?: return@sequence
        var memory = m
        var now = nowSec
        while (true) {
            now = next(f, memory, now, zone)?.takeIf { it <= end + 3600 } ?: break
            val (news, after) = look(f, memory, now, zone)
            yield(now to news)
            memory = after
        }
    }

    private fun next(f: Forecast, m: Memory, nowSec: Long, zone: ZoneId): Long? {
        val evenings = mine.filter { it.eveningBefore }.map { it.eveningAt }
        val moments = dangers.map { RiskRules.next(it, f, m.risks[it.id], nowSec) } +
            mine.map { MyAlertRules.next(it, f, m.told[it.id] ?: Told(), nowSec, minutes(nowSec, zone)) } +
            AlertRules.next(f, rules, m.ledger, nowSec) + DailySchedule.next(evenings, nowSec * 1000, zone)?.div(1000)
        return moments.filterNotNull().minOrNull()
    }

    private fun minutes(sec: Long, zone: ZoneId) = Instant.ofEpochSecond(sec).atZone(zone).run { hour * 60 + minute }
}
