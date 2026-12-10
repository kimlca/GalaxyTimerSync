package de.timersync.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerStateLogicTest {
    @Test
    fun watchNotificationStatusIsUsedWhenGenericStatusMissing() {
        assertEquals("paused", TimerStateLogic.effectiveStatus("", "paused"))
        assertEquals("notification_removed", TimerStateLogic.effectiveStatus("notification_removed", ""))
        assertEquals("running", TimerStateLogic.effectiveStatus("running", "unknown"))
    }

    @Test
    fun pausedWhenStatusSaysSoOrRunningFlagIsFalse() {
        assertTrue(TimerStateLogic.isPaused("paused", runningKnown = false, running = false))
        assertTrue(TimerStateLogic.isPaused("", runningKnown = true, running = false))
        assertFalse(TimerStateLogic.isPaused("running", runningKnown = true, running = true))
        assertFalse(TimerStateLogic.isPaused("", runningKnown = false, running = false))
    }

    @Test
    fun pausedCountdownStaysFrozen() {
        val captured = 1_765_000_000_000L
        assertEquals(
            45_000L,
            TimerStateLogic.remainingNowMs(45_000L, captured, paused = true, nowEpochMs = captured + 600_000L)
        )
    }

    @Test
    fun runningCountdownDecreasesAndStopsAtZero() {
        val captured = 1_765_000_000_000L
        assertEquals(
            15_000L,
            TimerStateLogic.remainingNowMs(45_000L, captured, paused = false, nowEpochMs = captured + 30_000L)
        )
        assertEquals(
            0L,
            TimerStateLogic.remainingNowMs(45_000L, captured, paused = false, nowEpochMs = captured + 60_000L)
        )
    }

    @Test
    fun countdownUnavailableWithoutCapture() {
        assertEquals(-1L, TimerStateLogic.remainingNowMs(-1L, 1L, paused = true, nowEpochMs = 2L))
        assertEquals(-1L, TimerStateLogic.remainingNowMs(1_000L, 0L, paused = false, nowEpochMs = 2L))
    }

    @Test
    fun commandMatchingIsLimitedToKnownCommands() {
        assertTrue(TimerStateLogic.matchesCommand("pause", "RemoteViews card pause (pause_btn)"))
        assertTrue(TimerStateLogic.matchesCommand("resume", "Fortsetzen"))
        assertTrue(TimerStateLogic.matchesCommand("cancel", "Abbrechen"))
        assertFalse(TimerStateLogic.matchesCommand("resume", "Abbrechen"))
        assertFalse(TimerStateLogic.matchesCommand("reset", "Reset"))
    }

    @Test
    fun formatsDurations() {
        assertEquals("00:45", TimerStateLogic.formatDuration(45_000L))
        assertEquals("2:00:00", TimerStateLogic.formatDuration(7_200_000L))
    }
}
