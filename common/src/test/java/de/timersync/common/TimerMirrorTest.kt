package de.timersync.common

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerMirrorTest {
    private val now = 1_000_000L

    private fun state(status: String, remaining: Long, capturedAt: Long = now, running: Boolean? = null) =
        JSONObject()
            .put("status", status)
            .put("remainingAtCaptureMs", remaining)
            .put("capturedAtEpochMs", capturedAt)
            .apply { if (running != null) put("timerChronometerRunning", running) }

    @Test
    fun runningTimerCountsDownFromCapture() {
        val view = TimerMirror.evaluate(state("running", 60_000L, capturedAt = now - 5_000L, running = true), now)
        assertEquals(TimerMirror.Kind.RUNNING, view.kind)
        assertEquals(55_000L, view.remainingMs)
        assertEquals(now + 55_000L, view.endEpochMs)
    }

    @Test
    fun pausedTimerStaysFrozen() {
        val view = TimerMirror.evaluate(state("paused", 60_000L, capturedAt = now - 5_000L, running = false), now)
        assertEquals(TimerMirror.Kind.PAUSED, view.kind)
        assertEquals(60_000L, view.remainingMs)
    }

    @Test
    fun watchNotificationStateUsesTimerStatus() {
        val watchState = JSONObject()
            .put("timerStatus", "paused")
            .put("remainingAtCaptureMs", 30_000L)
            .put("capturedAtEpochMs", now)
        assertEquals(TimerMirror.Kind.PAUSED, TimerMirror.evaluate(watchState, now).kind)
    }

    @Test
    fun endedOrRemovedTimersRemoveTheMirror() {
        assertEquals(TimerMirror.Kind.GONE, TimerMirror.evaluate(JSONObject().put("status", "notification_removed"), now).kind)
        assertEquals(TimerMirror.Kind.GONE, TimerMirror.evaluate(state("finished", 0L), now).kind)
        assertEquals(TimerMirror.Kind.GONE, TimerMirror.evaluate(state("running", 1_000L, capturedAt = now - 5_000L), now).kind)
        assertEquals(TimerMirror.Kind.GONE, TimerMirror.evaluate(null, now).kind)
    }

    @Test
    fun keepsCurrentMirrorWithoutRemainingTime() {
        val unknown = JSONObject().put("status", "unknown")
        assertEquals(TimerMirror.Kind.UNCHANGED, TimerMirror.evaluate(unknown, now).kind)
    }

    @Test
    fun unknownStatusWithRemainingTimeCountsAsRunning() {
        assertEquals(TimerMirror.Kind.RUNNING, TimerMirror.evaluate(state("unknown", 10_000L), now).kind)
    }

    @Test
    fun repostsOnlyOnRealChanges() {
        val running = TimerMirror.View(TimerMirror.Kind.RUNNING, 60_000L, now)
        assertEquals(true, TimerMirror.needsUpdate(null, running))
        // Same end time give or take clock jitter: keep the notification.
        assertEquals(false, TimerMirror.needsUpdate(running, running.copy(remainingMs = 59_200L, computedAtEpochMs = now + 1_000L)))
        // End time moved (e.g. timer changed): repost.
        assertEquals(true, TimerMirror.needsUpdate(running, running.copy(remainingMs = 90_000L)))
        // Running -> paused: repost.
        val paused = TimerMirror.View(TimerMirror.Kind.PAUSED, 59_000L, now)
        assertEquals(true, TimerMirror.needsUpdate(running, paused))
        assertEquals(false, TimerMirror.needsUpdate(paused, paused.copy(remainingMs = 59_400L)))
    }

    @Test
    fun describesStatesInShortGerman() {
        assertEquals("läuft · 01:05 (Pizza)", TimerMirror.describe(TimerMirror.View(TimerMirror.Kind.RUNNING, 65_000L, now, "Pizza")))
        assertEquals("pausiert · 00:30", TimerMirror.describe(TimerMirror.View(TimerMirror.Kind.PAUSED, 30_000L, now)))
        assertEquals("kein Timer", TimerMirror.describe(TimerMirror.View(TimerMirror.Kind.GONE)))
    }

    @Test
    fun labelSkipsPlainClockTexts() {
        val named = state("running", 10_000L).put("title", "Pizza")
        assertEquals("Pizza", TimerMirror.evaluate(named, now).label)
        val clockOnly = state("running", 10_000L).put("timerDisplayText", "06:44")
        assertEquals("", TimerMirror.evaluate(clockOnly, now).label)
        val watchUi = state("running", 10_000L)
            .put("accessibilityTimerUi", JSONObject().put("timerName", "Tee"))
        assertEquals("Tee", TimerMirror.evaluate(watchUi, now).label)
    }

    @Test
    fun minutesLeftTitle() {
        try {
            Lang.forceGerman = true
            assertEquals("Noch 28 Min.", TimerMirror.minutesLeftText(27 * 60_000L + 3_000L))
            assertEquals("Noch 1 Std. 5 Min.", TimerMirror.minutesLeftText(65 * 60_000L))
            assertEquals("Noch < 1 Min.", TimerMirror.minutesLeftText(0L))
            assertEquals("28 Min.", TimerMirror.minutesLeftShort(27 * 60_000L + 3_000L))
            Lang.forceGerman = false
            assertEquals("28 min left", TimerMirror.minutesLeftText(27 * 60_000L + 3_000L))
            assertEquals("2 h left", TimerMirror.minutesLeftText(120 * 60_000L))
            assertEquals("1 h 5 min", TimerMirror.minutesLeftShort(65 * 60_000L))
        } finally {
            Lang.forceGerman = null
        }
        // 27:03 left: the title changes to 27 min after 3 s.
        assertEquals(3_200L, TimerMirror.nextMinuteChangeInMs(27 * 60_000L + 3_000L))
        assertEquals(60_200L, TimerMirror.nextMinuteChangeInMs(28 * 60_000L))
        assertEquals(-1L, TimerMirror.nextMinuteChangeInMs(0L))
    }

    @Test
    fun labelSkipsSetDurations() {
        for (duration in listOf("33 min", "33 Min.", "1 Std. 5 Min.", "5 m 30 s", "1 h, 5 min")) {
            val unnamed = state("running", 10_000L).put("title", duration)
            assertEquals(duration, "", TimerMirror.evaluate(unnamed, now).label)
        }
        val named = state("running", 10_000L).put("title", "5 min Eier")
        assertEquals("5 min Eier", TimerMirror.evaluate(named, now).label)
    }

    private fun running(endIn: Long, label: String = "") =
        TimerMirror.View(TimerMirror.Kind.RUNNING, remainingMs = endIn, computedAtEpochMs = now, label = label)

    @Test
    fun timerGoneAtItsEndHasRunOut() {
        val view = running(60_000L)
        assertTrue(TimerMirror.endedNaturally(view, now + 60_000L))
        assertTrue(TimerMirror.endedNaturally(view, now + 57_000L))
        assertTrue(TimerMirror.endedNaturally(view, now + 90_000L))
    }

    @Test
    fun timerGoneEarlyOrPausedWasCancelled() {
        assertFalse(TimerMirror.endedNaturally(running(60_000L), now + 30_000L))
        assertFalse(TimerMirror.endedNaturally(running(60_000L), now + 60_000L + 10 * 60_000L))
        val paused = TimerMirror.View(TimerMirror.Kind.PAUSED, 60_000L, now)
        assertFalse(TimerMirror.endedNaturally(paused, now + 60_000L))
        assertFalse(TimerMirror.endedNaturally(null, now))
    }

    @Test
    fun primaryTimerIsTheRunningOneEndingFirst() {
        val paused = TimerMirror.View(TimerMirror.Kind.PAUSED, 5_000L, now)
        val views = listOf(paused, running(120_000L), running(30_000L))
        assertEquals(2, TimerMirror.primaryIndex(views))
        assertEquals(0, TimerMirror.primaryIndex(listOf(paused)))
        assertEquals(-1, TimerMirror.primaryIndex(listOf(TimerMirror.View(TimerMirror.Kind.GONE))))
    }

    @Test
    fun countOfOtherTimersIsPartOfTheView() {
        val state = state("running", 60_000L, running = true).put("otherTimers", 2)
        val view = TimerMirror.evaluate(state, now)
        assertEquals(2, view.others)
        assertTrue(TimerMirror.needsUpdate(view.copy(others = 1), view))
    }

    @Test
    fun repeatedEndIsRecognised() {
        val first = TimerMirror.endedPayload(running(0L, "Pizza"), "watch", now)
        val again = TimerMirror.endedPayload(running(2_000L, "Pizza"), "watch", now + 2_000L)
        val other = TimerMirror.endedPayload(running(0L, "Tee"), "watch", now)
        assertTrue(TimerMirror.isSameEnd(first, again))
        assertFalse(TimerMirror.isSameEnd(first, other))
        assertFalse(TimerMirror.isSameEnd(null, first))
    }
}
