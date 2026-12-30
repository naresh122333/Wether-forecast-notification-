package org.weathervoice.app.core

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

object DailySchedule {
    /** A daily forecast missed by more than this (phone off, no network) is skipped, not read late. */
    private const val MAX_LATE_MS = 3 * 3600_000L

    private fun at(day: LocalDate, minutes: Int, zone: ZoneId) =
        day.atTime(LocalTime.of(minutes / 60, minutes % 60)).atZone(zone).toInstant().toEpochMilli()

    fun next(times: List<Int>, nowMs: Long, zone: ZoneId): Long? {
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return times.flatMap { t -> (0L..1L).map { at(today.plusDays(it), t, zone) } }.filter { it > nowMs }.minOrNull()
    }

    fun isDue(times: List<Int>, lastMs: Long, nowMs: Long, zone: ZoneId): Boolean {
        // After the clock was set back, the last check lies in the future and says nothing.
        val from = if (lastMs > nowMs) nowMs - 60_000 else maxOf(lastMs, nowMs - MAX_LATE_MS)
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return times.any { t -> (-1L..0L).any { at(today.plusDays(it), t, zone) in (from + 1)..nowMs } }
    }
}

/** Whether the phone lets the closed app work. */
object Heartbeat {
    private const val HOUR_MS = 3600_000L

    /**
     * There is a check every half hour, but phones hold it back while they lie unused. They let an alarm through, so one takes
     * its place an hour after the check at [lastMs]. If that is long past, not at once: the app may be busy with it.
     */
    fun next(lastMs: Long, nowMs: Long) = (lastMs + HOUR_MS).coerceIn(nowMs + HOUR_MS / 4, nowMs + HOUR_MS)

    /**
     * If there was no check for hours, neither since [lastMs] nor since they began at [sinceMs], although the phone was on, then
     * something stops the closed app.
     */
    fun isStopped(lastMs: Long, sinceMs: Long, nowMs: Long, uptimeMs: Long) =
        sinceMs > 0 && nowMs - maxOf(lastMs, sinceMs) > 3 * HOUR_MS && uptimeMs > 3 * HOUR_MS
}

object QuietHours {
    /** Minutes after midnight. The range may cross midnight; equal ends mean no quiet time. */
    fun contains(from: Int, to: Int, now: Int) = when {
        from == to -> false
        from < to -> now in from until to
        else -> now >= from || now < to
    }
}

enum class Gate { SPEAK, SPEAK_LOUD, HOLD, MUTE }

object SpeechGate {
    /** Calls always win. SPEAK_LOUD uses the alarm channel, which silent mode does not mute. */
    fun decide(
        severe: Boolean, inCall: Boolean, quietNow: Boolean, phoneSilent: Boolean,
        respectSilent: Boolean, severeOverride: Boolean,
    ): Gate = when {
        inCall -> Gate.HOLD
        severe && severeOverride -> Gate.SPEAK_LOUD
        quietNow || (phoneSilent && respectSilent) -> Gate.MUTE
        else -> Gate.SPEAK
    }
}
