package de.timersync.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportTest {
    private fun event(
        device: String,
        elapsed: Long,
        message: String,
        type: String = "event",
        result: String = "",
        time: Long = 0L
    ) = JSONObject()
        .put("device", device)
        .put("elapsedRealtimeMs", elapsed)
        .put("time", time)
        .put("event", message)
        .put("type", type)
        .put("action", "")
        .put("result", result)
        .put("detail", "")

    @Test
    fun alignsWatchEventsOnPhoneClock() {
        val clock = DiagnosticReport.ClockSync(
            phoneAnchorEpochMs = 1_000_000L,
            phoneAnchorElapsedMs = 5_000L,
            watchAnchorElapsedMs = 90_000L
        )
        val phone = JSONArray().put(event("phone", 6_000L, "phone later"))
        val watch = JSONArray().put(event("watch", 90_500L, "watch earlier"))

        val timeline = DiagnosticReport.timeline(phone, watch, clock)

        assertEquals(listOf("watch earlier", "phone later"), timeline.map { it.optString("event") })
        assertEquals(1_000_500L, timeline[0].optLong("alignedTime"))
        assertEquals(1_001_000L, timeline[1].optLong("alignedTime"))
    }

    @Test
    fun fallsBackToWallClockWithoutClockSync() {
        val phone = JSONArray().put(event("phone", 6_000L, "a", time = 42L))
        val timeline = DiagnosticReport.timeline(phone, JSONArray(), DiagnosticReport.ClockSync())
        assertEquals(42L, timeline.single().optLong("alignedTime"))
    }

    @Test
    fun dropsPlainSnapshotsAndFoldsRepeats() {
        val timeline = listOf(
            event("watch", 1, "tick", type = "accessibility_observation", result = "snapshot_captured"),
            event("watch", 2, "Status=paused", type = "accessibility_observation", result = "ui_state_changed"),
            event("phone", 3, "same"),
            event("phone", 4, "same"),
            event("phone", 5, "Übertragung fehlgeschlagen", type = "accessibility_observation")
        )

        val compact = DiagnosticReport.compactTimeline(timeline)

        assertEquals(listOf("Status=paused", "same", "Übertragung fehlgeschlagen"), compact.map { it.optString("event") })
        assertEquals(2, compact[1].optInt("repeat"))
    }

    @Test
    fun timerSummaryShowsFrozenPausedCountdown() {
        val state = JSONObject()
            .put("status", "paused")
            .put("timerChronometerRunning", false)
            .put("remainingAtCaptureMs", 90_000L)
            .put("capturedAtEpochMs", 1_000L)
            .put("secondaryInfo", "1 Min. 30 Sek.")
            .toString()
        assertEquals(
            "Phone: pausiert 01:30 | 1 Min. 30 Sek.",
            DiagnosticReport.timerSummary(state, "Phone", nowEpochMs = 600_000L)
        )
    }

    @Test
    fun timerSummaryTreatsUnreportedWatchFlagAsUnknown() {
        val state = JSONObject()
            .put("timerStatus", "unknown")
            .put("timerChronometerRunning", false)
            .put("remainingAtCaptureMs", -1L)
            .toString()
        assertEquals("Watch: unknown", DiagnosticReport.timerSummary(state, "Watch", 0L))
        assertEquals("Watch: -", DiagnosticReport.timerSummary(null, "Watch", 0L))
        assertEquals("Watch: unlesbar", DiagnosticReport.timerSummary("{kaputt", "Watch", 0L))
    }

    @Test
    fun reportWithoutWatchReportFlagsItAsMissing() {
        val report = DiagnosticReport.build(
            DiagnosticReport.Input(
                sessionId = "phone-1",
                phoneEvents = JSONArray().put(event("phone", 1, "Diagnose gestartet", time = 10L)),
                watchReport = null,
                phoneDevice = "SM-S000",
                phoneAndroid = "15/35",
                phoneAppVersion = "0.1.10 (11)",
                phoneNotificationAccess = true,
                phoneEventsDropped = 0,
                phoneTimerState = null,
                watchTimerState = null,
                clockSync = DiagnosticReport.ClockSync(),
                nowEpochMs = 0L,
                formatTime = { "12:00:00" }
            )
        )

        assertTrue(report.startsWith("GALAXY TIMER SYNC | DIAGNOSE KOMPAKT v2"))
        assertTrue(report.contains("Watch report: MISSING"))
        assertTrue(report.contains("Clock sync: unavailable"))
        assertTrue(report.contains("12:00:00 H/event - - | Diagnose gestartet"))
        assertFalse(report.contains("older event groups omitted"))
    }

    @Test
    fun droppedCountsOnlyLostEventsAndNamesUnsentOnesSeparately() {
        val watchReport = JSONObject()
            .put("sessionId", "phone-1")
            .put("eventsDropped", 0)
            .put("eventsTruncatedForTransfer", 7)
            .put("events", JSONArray())
        val report = DiagnosticReport.build(
            DiagnosticReport.Input(
                sessionId = "phone-1",
                phoneEvents = JSONArray(),
                watchReport = watchReport,
                phoneDevice = "SM-S000",
                phoneAndroid = "15/35",
                phoneAppVersion = "0.1.10 (11)",
                phoneNotificationAccess = true,
                phoneEventsDropped = 0,
                phoneTimerState = null,
                watchTimerState = null,
                clockSync = DiagnosticReport.ClockSync(),
                nowEpochMs = 0L,
                formatTime = { "12:00:00" }
            )
        )

        assertTrue(report.contains("Dropped: phone=0, watch=0 | Watch: 7 older events not sent"))
    }

    @Test
    fun reportKeepsOnlyTheNewestEvents() {
        val events = JSONArray()
        repeat(DiagnosticReport.MAX_EVENTS + 5) { events.put(event("phone", it + 1L, "event $it", time = it + 1L)) }
        val report = DiagnosticReport.build(
            DiagnosticReport.Input(
                "s", events, null, "d", "a", "v", false, 0, null, null,
                DiagnosticReport.ClockSync(), 0L, { "t" }
            )
        )
        assertTrue(report.contains("... 5 older event groups omitted."))
        assertFalse(report.contains("| event 4\n"))
        assertTrue(report.contains("| event 44"))
    }

    @Test
    fun reportShowsListenerBindingAndBackgroundOfBothDevices() {
        val watchReport = JSONObject()
            .put("sessionId", "phone-1")
            .put("notificationListenerAccess", true)
            .put("notificationListenerBinding", "not connected")
            .put("background", "battery=optimized, pauseIfUnused=n/a")
            .put("events", JSONArray())
        val report = DiagnosticReport.build(
            DiagnosticReport.Input(
                sessionId = "phone-1",
                phoneEvents = JSONArray(),
                watchReport = watchReport,
                phoneDevice = "SM-S000",
                phoneAndroid = "17/37",
                phoneAppVersion = "0.1.13 (14)",
                phoneNotificationAccess = true,
                phoneEventsDropped = 0,
                phoneTimerState = null,
                watchTimerState = null,
                clockSync = DiagnosticReport.ClockSync(),
                nowEpochMs = 0L,
                formatTime = { "12:00:00" },
                phoneListenerBinding = "connected",
                phoneBackground = "battery=unrestricted, pauseIfUnused=off"
            )
        )
        assertTrue(report.contains("Phone notification access: OK (connected)"))
        assertTrue(report.contains("Phone background: battery=unrestricted, pauseIfUnused=off"))
        assertTrue(report.contains("(listener not connected)"))
        assertTrue(report.contains("Watch background: battery=optimized, pauseIfUnused=n/a"))
    }
}
