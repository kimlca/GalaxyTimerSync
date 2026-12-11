package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerStateLogicTest {
    @Test
    fun chronometerRemainingUsesWallClockTarget() {
        val now = 1_765_000_000_000L
        assertEquals(90_000L, TimerStateLogic.chronometerRemainingMs(now + 90_000L, now))
    }

    @Test
    fun chronometerRemainingNeverNegativeAndUnknownWithoutTarget() {
        val now = 1_765_000_000_000L
        assertEquals(0L, TimerStateLogic.chronometerRemainingMs(now - 5_000L, now))
        assertEquals(-1L, TimerStateLogic.chronometerRemainingMs(0L, now))
    }

    @Test
    fun parsesGermanSamsungSecondaryInfoWithAbbreviations() {
        assertEquals(
            24L * 60_000L + 47L * 1_000L,
            TimerStateLogic.parseRemainingDurationMs("24 Min. 47 Sek.")
        )
        assertEquals(
            1L * 3_600_000L + 5L * 60_000L,
            TimerStateLogic.parseRemainingDurationMs("1 Std. 5 Min.")
        )
    }

    @Test
    fun parsesOnlyRemainingPartBeforeSlash() {
        assertEquals(
            3L * 60_000L,
            TimerStateLogic.parseRemainingDurationMs("3 Minuten / 10 Minuten")
        )
    }

    @Test
    fun parsesEnglishSecondaryInfo() {
        assertEquals(
            2L * 3_600_000L + 9L * 1_000L,
            TimerStateLogic.parseRemainingDurationMs("2 hours 9 seconds")
        )
    }

    @Test
    fun unreadableSecondaryInfoIsUnavailable() {
        assertEquals(-1L, TimerStateLogic.parseRemainingDurationMs(""))
        assertEquals(-1L, TimerStateLogic.parseRemainingDurationMs("Timer"))
        assertEquals(-1L, TimerStateLogic.parseRemainingDurationMs("0 Sek."))
    }

    @Test
    fun runningStateFromGermanAndEnglishActionLabels() {
        assertEquals(true, TimerStateLogic.runningStateFromActionLabels(listOf("Pause", "Abbrechen")))
        assertEquals(false, TimerStateLogic.runningStateFromActionLabels(listOf("Fortsetzen", "Abbrechen")))
        assertEquals(false, TimerStateLogic.runningStateFromActionLabels(listOf("Resume", "Cancel")))
    }

    @Test
    fun runningStateUnknownWhenControlsMissingOrAmbiguous() {
        assertNull(TimerStateLogic.runningStateFromActionLabels(emptyList()))
        assertNull(TimerStateLogic.runningStateFromActionLabels(listOf("Abbrechen")))
        assertNull(TimerStateLogic.runningStateFromActionLabels(listOf("Pause", "Fortsetzen")))
    }

    @Test
    fun splitsStoredActionLabels() {
        assertEquals(listOf("Pause", "Abbrechen"), TimerStateLogic.splitActionLabels(" Pause | Abbrechen "))
        assertEquals(emptyList<String>(), TimerStateLogic.splitActionLabels(""))
    }

    @Test
    fun commandMatchingIsLimitedToKnownCommands() {
        assertTrue(TimerStateLogic.matchesCommand("pause", "Pausieren"))
        assertTrue(TimerStateLogic.matchesCommand("resume", "Weiter"))
        assertTrue(TimerStateLogic.matchesCommand("cancel", "Abbrechen"))
        assertTrue(TimerStateLogic.matchesCommand("CANCEL", "Stop"))
        assertFalse(TimerStateLogic.matchesCommand("pause", "Abbrechen"))
        assertFalse(TimerStateLogic.matchesCommand("start", "Start"))
    }

    @Test
    fun watchNotificationStatusIsUsedWhenGenericStatusMissing() {
        assertEquals("finished", TimerStateLogic.effectiveStatus("", "finished"))
        assertEquals("paused", TimerStateLogic.effectiveStatus("paused", "running"))
        assertEquals("notification_removed", TimerStateLogic.effectiveStatus("notification_removed", ""))
    }

    @Test
    fun pausedWhenStatusSaysSoOrRunningFlagIsFalse() {
        assertTrue(TimerStateLogic.isPaused("paused", runningKnown = false, running = false))
        assertTrue(TimerStateLogic.isPaused("", runningKnown = true, running = false))
        assertFalse(TimerStateLogic.isPaused("", runningKnown = true, running = true))
        assertFalse(TimerStateLogic.isPaused("", runningKnown = false, running = false))
    }

    @Test
    fun pausedCountdownStaysFrozen() {
        val captured = 1_765_000_000_000L
        assertEquals(
            60_000L,
            TimerStateLogic.remainingNowMs(60_000L, captured, paused = true, nowEpochMs = captured + 30_000L)
        )
    }

    @Test
    fun runningCountdownDecreasesAndStopsAtZero() {
        val captured = 1_765_000_000_000L
        assertEquals(
            30_000L,
            TimerStateLogic.remainingNowMs(60_000L, captured, paused = false, nowEpochMs = captured + 30_000L)
        )
        assertEquals(
            0L,
            TimerStateLogic.remainingNowMs(60_000L, captured, paused = false, nowEpochMs = captured + 90_000L)
        )
    }

    @Test
    fun countdownUnavailableWithoutCapture() {
        assertEquals(-1L, TimerStateLogic.remainingNowMs(-1L, 1L, paused = false, nowEpochMs = 2L))
        assertEquals(-1L, TimerStateLogic.remainingNowMs(5_000L, 0L, paused = false, nowEpochMs = 2L))
    }

    @Test
    fun formatsDurations() {
        assertEquals("24:47", TimerStateLogic.formatDuration(24L * 60_000L + 47_999L))
        assertEquals("1:02:03", TimerStateLogic.formatDuration(3_723_000L))
        assertEquals("00:00", TimerStateLogic.formatDuration(-5L))
    }

    @Test
    fun ignoresOnlyGroupSummariesWithoutActions() {
        assertEquals(true, TimerStateLogic.isEmptyGroupSummary(isGroupSummary = true, actionCount = 0))
        assertEquals(false, TimerStateLogic.isEmptyGroupSummary(isGroupSummary = true, actionCount = 2))
        assertEquals(false, TimerStateLogic.isEmptyGroupSummary(isGroupSummary = false, actionCount = 0))
    }

    @Test
    fun recognisesOnlyNotificationsThatDescribeATimer() {
        // Running timer: Pause action.
        assertEquals(true, TimerStateLogic.carriesTimerState(listOf("Abbrechen", "Pause"), false, -1L))
        // Countdown chronometer or readable remaining time without known actions.
        assertEquals(true, TimerStateLogic.carriesTimerState(emptyList(), true, -1L))
        assertEquals(true, TimerStateLogic.carriesTimerState(emptyList(), false, 65_000L))
        // Leftover summary or ringing/finished notification: no timer state any more.
        assertEquals(false, TimerStateLogic.carriesTimerState(emptyList(), false, -1L))
        assertEquals(false, TimerStateLogic.carriesTimerState(listOf("Verwerfen"), false, -1L))
    }

    @Test
    fun dismissMatchesTheButtonsOfARingingTimer() {
        listOf("Verwerfen", "Schließen", "Stopp", "Beenden", "Dismiss", "Stop", "Close").forEach {
            assertTrue(it, TimerStateLogic.matchesCommand("dismiss", it))
        }
        listOf("Pause", "Fortsetzen", "+1 Min.").forEach {
            assertFalse(it, TimerStateLogic.matchesCommand("dismiss", it))
        }
        assertTrue("dismiss" in TimerStateLogic.SUPPORTED_COMMANDS)
    }
}
