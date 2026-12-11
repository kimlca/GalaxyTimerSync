package de.timersync.common

import java.util.Calendar
import java.util.TimeZone

/**
 * Works out the remaining time of Samsung Clock timers on the phone.
 *
 * Samsung's notification text, e.g. `21 min, 10 s / 16:22`, holds the timer's
 * set duration and its end time (to the minute), not the remaining time. The
 * remaining time therefore comes from, in this order:
 *
 * 1. a ticking count-down chronometer, if the notification has one;
 * 2. the timer's own history: started at its first post with the full duration,
 *    paused at the post that offers "Fortsetzen" (remaining = end − pause time),
 *    resumed at the post that offers "Pause" again (end = resume time + remaining);
 * 3. the end time in the text, accurate to ±30 s.
 *
 * Results of 1 and 2 are checked against the end time in the text while the
 * timer runs; if they disagree (e.g. a missed update), 3 is used.
 * Pure Kotlin, so it is unit-tested without Android.
 */
class PhoneRemainingTracker(private val timeZone: () -> TimeZone = { TimeZone.getDefault() }) {

    data class Estimate(val remainingMs: Long, val source: String)

    private class Entry(
        var running: Boolean,
        var endEpochMs: Long = -1L,
        var pausedRemainingMs: Long = -1L,
        var durationMs: Long = -1L
    )

    private val entries = mutableMapOf<String, Entry>()

    /**
     * @param key notification key of the timer
     * @param running true for "Pause" offered, false for "Fortsetzen", null if unknown
     * @param postTimeEpochMs when this notification update was posted
     * @param secondaryInfo Samsung's text `<duration> / <end time>`
     * @param chronometerRemainingMs remaining time read from a count-down chronometer, -1 if none
     */
    fun estimate(
        key: String,
        running: Boolean?,
        postTimeEpochMs: Long,
        nowEpochMs: Long,
        secondaryInfo: String,
        chronometerRemainingMs: Long = -1L
    ): Estimate {
        if (running == null) return Estimate(-1L, "unavailable")
        val duration = TimerStateLogic.parseRemainingDurationMs(secondaryInfo)
        val endClock = if (running) endClockEpochMs(secondaryInfo, nowEpochMs) else -1L
        val previous = entries[key]

        if (running) {
            val (candidateEnd, source) = when {
                chronometerRemainingMs >= 0L -> (nowEpochMs + chronometerRemainingMs) to "notification_chronometer"
                previous != null && !previous.running && previous.pausedRemainingMs >= 0L ->
                    (postTimeEpochMs + previous.pausedRemainingMs) to "resumed_after_pause"
                previous != null && previous.running && previous.endEpochMs > 0L -> {
                    // Time added while running ("+1 min") lengthens the set duration.
                    val added = if (duration > 0L && previous.durationMs > 0L) duration - previous.durationMs else 0L
                    (previous.endEpochMs + added) to "running_since_last_update"
                }
                previous == null && duration > 0L -> (postTimeEpochMs + duration) to "started_with_duration"
                else -> -1L to "unavailable"
            }
            val (end, finalSource) = when {
                candidateEnd > 0L && (endClock < 0L || matchesEndClock(candidateEnd, endClock)) -> candidateEnd to source
                endClock > 0L -> (endClock + 30_000L) to "samsung_end_time"
                else -> -1L to "unavailable"
            }
            entries[key] = Entry(running = true, endEpochMs = end, durationMs = duration)
            return Estimate(if (end > 0L) (end - nowEpochMs).coerceAtLeast(0L) else -1L, finalSource)
        }

        val (remaining, source) = when {
            chronometerRemainingMs >= 0L -> chronometerRemainingMs to "notification_chronometer"
            previous != null && previous.running && previous.endEpochMs > 0L ->
                (previous.endEpochMs - postTimeEpochMs).coerceAtLeast(0L) to "paused_from_running"
            previous != null && !previous.running && previous.pausedRemainingMs >= 0L ->
                previous.pausedRemainingMs to "paused_unchanged"
            else -> -1L to "unavailable"
        }
        entries[key] = Entry(running = false, pausedRemainingMs = remaining, durationMs = duration)
        return Estimate(remaining, source)
    }

    /** The timer is gone; a new one with the same key starts from scratch. */
    fun forget(key: String) {
        entries.remove(key)
    }

    fun clear() = entries.clear()

    /**
     * Samsung shows the end to the minute: the real end lies within that minute,
     * or within 30 s before it if Samsung rounds instead of truncating.
     */
    private fun matchesEndClock(endEpochMs: Long, endClockEpochMs: Long): Boolean =
        endEpochMs >= endClockEpochMs - 32_000L && endEpochMs <= endClockEpochMs + 62_000L

    /**
     * The end time after the slash (`16:22`, `4:22 PM`) as epoch ms on the next
     * occurrence of that clock time, or -1 if there is none.
     */
    fun endClockEpochMs(secondaryInfo: String, nowEpochMs: Long): Long {
        if (!secondaryInfo.contains('/')) return -1L
        val text = secondaryInfo.substringAfterLast('/').trim()
        val match = END_CLOCK.find(text) ?: return -1L
        var hour = match.groupValues[1].toIntOrNull() ?: return -1L
        val minute = match.groupValues[2].toIntOrNull() ?: return -1L
        val marker = match.groupValues[3].lowercase()
        if (marker.startsWith("p") && hour < 12) hour += 12
        if (marker.startsWith("a") && hour == 12) hour = 0
        if (hour > 23 || minute > 59) return -1L
        val calendar = Calendar.getInstance(timeZone()).apply {
            timeInMillis = nowEpochMs
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        // A running timer ends in the future; allow the current minute.
        if (calendar.timeInMillis < nowEpochMs - 90_000L) calendar.add(Calendar.DAY_OF_MONTH, 1)
        return calendar.timeInMillis
    }

    private companion object {
        val END_CLOCK = Regex("""(\d{1,2}):(\d{2})\s*([AaPp]\.?\s?[Mm]\.?)?""")
    }
}
