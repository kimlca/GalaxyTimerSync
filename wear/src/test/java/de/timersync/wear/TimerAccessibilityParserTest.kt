package de.timersync.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimerAccessibilityParserTest {
    @Test
    fun parsesGermanSamsungCountdownDescription() {
        assertEquals(
            24L * 60_000L + 47L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("24 Minute 47 Sekunde")
        )
    }

    @Test
    fun parsesGermanHoursMinutesAndSeconds() {
        assertEquals(
            1L * 3_600_000L + 2L * 60_000L + 3L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("1 Stunde 2 Minuten 3 Sekunden")
        )
    }

    @Test
    fun parsesEnglishCountdownDescription() {
        assertEquals(
            5L * 60_000L + 9L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("5 minutes 9 seconds")
        )
    }

    @Test
    fun zeroIsAValidFinishedCountdown() {
        assertEquals(0L, TimerAccessibilityParser.parseRemainingDurationMs("0 Minuten 0 Sekunden"))
    }

    @Test
    fun fallsBackToSamsungSeparateDigitViews() {
        val parts = mapOf(
            "timer_minute_prefix" to "2",
            "timer_minute_postfix" to "4",
            "timer_second_prefix" to "4",
            "timer_second_postfix" to "7"
        )
        assertEquals(24L * 60_000L + 47L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("", parts))
    }

    @Test
    fun returnsUnavailableWhenNoTimeCanBeRead() {
        assertEquals(-1L, TimerAccessibilityParser.parseRemainingDurationMs("Timer läuft"))
    }

    @Test
    fun detectsRunningStateFromPauseButton() {
        assertEquals(true, TimerAccessibilityParser.parseRunningState(
            listOf("com.samsung.android.watch.timer:id/pause_btn", "cancel_btn")
        ))
    }

    @Test
    fun detectsPausedStateFromResumeButton() {
        assertEquals(false, TimerAccessibilityParser.parseRunningState(
            listOf("com.samsung.android.watch.timer:id/resume_btn", "cancel_btn")
        ))
    }

    @Test
    fun returnsUnknownWhenRunningControlsAreAmbiguousOrMissing() {
        assertNull(TimerAccessibilityParser.parseRunningState(emptyList()))
        assertNull(TimerAccessibilityParser.parseRunningState(listOf("pause_btn", "resume_btn")))
    }
}
