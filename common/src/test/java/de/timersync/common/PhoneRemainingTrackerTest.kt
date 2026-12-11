package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class PhoneRemainingTrackerTest {
    private val zone = TimeZone.getTimeZone("Europe/Berlin")
    private val tracker = PhoneRemainingTracker { zone }

    /** 2026-12-11 16:01:00.000 in Berlin, plus [seconds]. */
    private fun at(hour: Int, minute: Int, seconds: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(2026, Calendar.DECEMBER, 11, hour, minute, 0)
        }.timeInMillis + seconds * 1_000L

    private val text = "21 min, 10 s / 16:22"

    @Test
    fun durationIsNotTheRemainingTimeAfterPauseAndResume() {
        // Started at 16:00:50 with 21:10 → ends 16:22:00.
        val start = at(16, 0, 50)
        val started = tracker.estimate("k", true, start, start, text)
        assertEquals(21 * 60_000L + 10_000L, started.remainingMs)
        assertEquals("started_with_duration", started.source)

        // Paused at 16:01:00 (10 s later): 21:00 left, not 21:10.
        val pauseAt = at(16, 1, 0)
        val paused = tracker.estimate("k", false, pauseAt, pauseAt + 500L, text)
        assertEquals(21 * 60_000L, paused.remainingMs)
        assertEquals("paused_from_running", paused.source)

        // Samsung reposts while paused: unchanged.
        assertEquals(21 * 60_000L, tracker.estimate("k", false, pauseAt + 2_000L, pauseAt + 2_000L, text).remainingMs)

        // Resumed at 16:01:30: ends 16:22:30; the text now says 16:22.
        val resumeAt = at(16, 1, 30)
        val resumed = tracker.estimate("k", true, resumeAt, resumeAt, "21 min, 10 s / 16:22")
        assertEquals(21 * 60_000L, resumed.remainingMs)
        assertEquals("resumed_after_pause", resumed.source)

        // Paused again 10 s later: 20:50 left.
        val pause2 = at(16, 1, 40)
        assertEquals(20 * 60_000L + 50_000L, tracker.estimate("k", false, pause2, pause2, text).remainingMs)
    }

    @Test
    fun runningUpdatesKeepTheEnd() {
        val start = at(16, 0, 50)
        tracker.estimate("k", true, start, start, text)
        val later = at(16, 5, 0)
        val update = tracker.estimate("k", true, later, later, text)
        assertEquals(at(16, 22, 0) - later, update.remainingMs)
        assertEquals("running_since_last_update", update.source)
    }

    @Test
    fun addedMinuteMovesTheEnd() {
        val start = at(16, 0, 50)
        tracker.estimate("k", true, start, start, text)
        val later = at(16, 2, 0)
        val update = tracker.estimate("k", true, later, later, "22 min, 10 s / 16:23")
        assertEquals(at(16, 23, 0) - later, update.remainingMs)
    }

    @Test
    fun joiningARunningTimerUsesTheEndTime() {
        // First seen mid-run: postTime + duration would say 16:26, the text says 16:22.
        val seen = at(16, 5, 0)
        val estimate = tracker.estimate("k", true, seen, seen, text)
        assertEquals("samsung_end_time", estimate.source)
        assertEquals(at(16, 22, 30) - seen, estimate.remainingMs)
    }

    @Test
    fun chronometerWinsWhenItMatches() {
        val now = at(16, 5, 0)
        val estimate = tracker.estimate("k", true, now, now, text, chronometerRemainingMs = 17 * 60_000L + 40_000L)
        assertEquals("notification_chronometer", estimate.source)
        assertEquals(17 * 60_000L + 40_000L, estimate.remainingMs)
    }

    @Test
    fun pausedWithoutHistoryIsUnknown() {
        val now = at(16, 5, 0)
        assertEquals(-1L, tracker.estimate("k", false, now, now, text).remainingMs)
        assertEquals(-1L, tracker.estimate("k2", null, now, now, text).remainingMs)
    }

    @Test
    fun endClockFormats() {
        val now = at(16, 5, 0)
        assertEquals(at(16, 22, 0), tracker.endClockEpochMs("21 min, 10 s / 16:22", now))
        assertEquals(at(16, 22, 0), tracker.endClockEpochMs("21 min / 4:22 PM", now))
        assertTrue(tracker.endClockEpochMs("24 Min. 47 Sek.", now) < 0L)
        // After midnight.
        assertEquals(at(16, 0, 0) + 24 * 3_600_000L - 16 * 3_600_000L + 30 * 60_000L,
            tracker.endClockEpochMs("1 h / 0:30", at(23, 50, 0)))
    }
}
