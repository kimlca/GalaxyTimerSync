package de.timersync.phone

import de.timersync.common.TimerStateLogic
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds the compact shared diagnostic report ("DIAGNOSE KOMPAKT v2") that the
 * phone app copies to the clipboard. It merges the phone's session events with
 * the Watch report into one timeline aligned to the phone clock.
 *
 * Kept free of Android APIs (apart from org.json) so it can be unit tested.
 * The format is described in docs/DIAGNOSTICS.md.
 */
object DiagnosticReport {
    const val MAX_EVENTS = 40

    /** Clock alignment measured when the Watch confirmed the session start. */
    data class ClockSync(
        val phoneAnchorEpochMs: Long = 0L,
        val phoneAnchorElapsedMs: Long = 0L,
        val watchAnchorElapsedMs: Long = 0L,
        val offsetPhoneMinusWatchMs: Long = 0L,
        /** Negative when no clock sync is available. */
        val uncertaintyMs: Long = -1L
    )

    data class Input(
        val sessionId: String,
        val phoneEvents: JSONArray,
        val watchReport: JSONObject?,
        val phoneDevice: String,
        val phoneAndroid: String,
        val phoneAppVersion: String,
        val phoneNotificationAccess: Boolean,
        val phoneEventsDropped: Int,
        val phoneTimerState: String?,
        val watchTimerState: String?,
        val clockSync: ClockSync,
        val nowEpochMs: Long,
        /** Formats an epoch timestamp as wall-clock time, e.g. "14:03:27". */
        val formatTime: (Long) -> String,
        /** e.g. `connected`, `not connected`; empty if unknown. */
        val phoneListenerBinding: String = "",
        /** BackgroundHealth.describe(), e.g. `battery=unrestricted, pauseIfUnused=off`. */
        val phoneBackground: String = ""
    )

    private val FAILURE_RESULTS = setOf(
        "error", "no_action", "no_state_change_observed", "stale_action",
        "timer_launch_failed", "timer_window_open_timeout",
        "accessibility_control_not_found", "accessibility_control_not_clickable",
        "session_mismatch", "sent_partial"
    )
    private val FAILURE_WORDS = listOf("fehlgeschlagen", "nicht gesendet", "getrennt", "fehler")

    fun build(input: Input): String {
        val watchReport = input.watchReport
        val watchEvents = watchReport?.optJSONArray("events") ?: JSONArray()
        val shown = compactTimeline(timeline(input.phoneEvents, watchEvents, input.clockSync))
        val omitted = maxOf(0, shown.size - MAX_EVENTS)
        val watchSnapshot = watchReport?.optJSONObject("accessibilityObserverSnapshot")
        val clock = input.clockSync

        return buildString {
            appendLine("GALAXY TIMER SYNC | DIAGNOSE KOMPAKT v2")
            appendLine("Session: ${input.sessionId.ifBlank { "?" }} | Events: H${input.phoneEvents.length()}/W${watchEvents.length()}")
            appendLine("Phone: ${input.phoneDevice} | Android ${input.phoneAndroid} | App ${input.phoneAppVersion}")
            appendLine(
                "Phone notification access: ${okOrMissing(input.phoneNotificationAccess)}" +
                    (if (input.phoneListenerBinding.isNotBlank()) " (${input.phoneListenerBinding})" else "")
            )
            if (input.phoneBackground.isNotBlank()) appendLine("Phone background: ${input.phoneBackground}")
            appendLine("Watch report: ${if (watchReport != null) "OK" else "MISSING"} | Session match: ${watchReport?.optBoolean("watchSessionMatched", false) ?: false}")
            appendLine(
                "Watch: ${watchReport?.optString("device", "?") ?: "?"} | " +
                    "Android ${watchReport?.optString("android", "?") ?: "?"} | " +
                    "App ${watchReport?.optString("appVersion", "?") ?: "?"} (${watchReport?.optLong("appVersionCode", -1L) ?: -1L})"
            )
            appendLine(
                "Watch permissions: notification=${okOrMissing(watchReport?.optBoolean("notificationListenerAccess") == true)}, " +
                    "accessibility=${okOrMissing(watchReport?.optBoolean("accessibilityObserverEnabled") == true)}" +
                    watchReport?.optString("notificationListenerBinding").orEmpty()
                        .takeIf { it.isNotBlank() }?.let { " (listener $it)" }.orEmpty()
            )
            watchReport?.optString("background").orEmpty().takeIf { it.isNotBlank() }?.let {
                appendLine("Watch background: $it")
            }
            appendLine("Clock sync: ${if (clock.uncertaintyMs >= 0L) "${clock.offsetPhoneMinusWatchMs}ms +/- ${clock.uncertaintyMs}ms" else "unavailable"}")
            // Dropped = lost because the session buffer overflowed. Events the watch left
            // out of the size-limited report are not lost and are listed separately.
            val watchDropped = watchReport?.optInt("eventsDropped", 0) ?: 0
            val watchNotSent = watchReport?.optInt("eventsTruncatedForTransfer", 0) ?: 0
            appendLine(
                "Dropped: phone=${input.phoneEventsDropped}, watch=$watchDropped" +
                    if (watchNotSent > 0) " | Watch: $watchNotSent older events not sent" else ""
            )
            appendLine()
            appendLine("TIMERS")
            appendLine(timerSummary(input.phoneTimerState, "Phone", input.nowEpochMs))
            appendLine(timerSummary(input.watchTimerState, "Watch", input.nowEpochMs))
            val timerUi = watchSnapshot?.optJSONObject("timerUi")
                ?: watchSnapshot?.optJSONObject("accessibilityTimerUi")
            when {
                timerUi != null -> appendLine(
                    "Watch UI: ${timerUi.optString("countdownDescription", "?")} | " +
                        "controls=${timerUi.optJSONArray("controlCandidates")?.length() ?: 0} | " +
                        "nodes=${watchSnapshot?.optInt("nodeCount", 0) ?: 0}"
                )
                watchSnapshot != null -> appendLine(
                    "Watch UI: ${watchSnapshot.optString("eventType", "?")} | " +
                        "nodes=${watchSnapshot.optInt("nodeCount", 0)} | root=${watchSnapshot.optBoolean("rootAvailable", false)}"
                )
                else -> appendLine("Watch UI: no snapshot")
            }
            appendLine()
            appendLine("EVENTS (max $MAX_EVENTS; UI countdown ticks omitted)")
            val last = shown.takeLast(MAX_EVENTS)
            if (last.isEmpty()) appendLine("No relevant events.")
            last.forEach { appendLine(formatEvent(it, input.formatTime)) }
            if (omitted > 0) appendLine("... $omitted older event groups omitted.")
            appendLine()
            appendLine("Compact report: duplicate raw JSON and Accessibility view trees are intentionally excluded.")
        }
    }

    /** Merges both event lists, adding `alignedTime` on the phone clock, sorted by time. */
    fun timeline(phoneEvents: JSONArray, watchEvents: JSONArray, clock: ClockSync): List<JSONObject> {
        val result = mutableListOf<JSONObject>()
        fun add(events: JSONArray, isWatch: Boolean) {
            for (index in 0 until events.length()) {
                val copy = JSONObject((events.optJSONObject(index) ?: continue).toString())
                val elapsed = copy.optLong("elapsedRealtimeMs", 0L)
                val anchor = if (isWatch) clock.watchAnchorElapsedMs else clock.phoneAnchorElapsedMs
                val aligned = if (clock.phoneAnchorEpochMs > 0L && anchor > 0L && elapsed > 0L) {
                    clock.phoneAnchorEpochMs + elapsed - anchor
                } else copy.optLong("time")
                result += copy.put("alignedTime", aligned)
            }
        }
        add(phoneEvents, isWatch = false)
        add(watchEvents, isWatch = true)
        return result.sortedBy { it.optLong("alignedTime") }
    }

    /**
     * Drops plain Accessibility snapshots (older Watch versions logged one per
     * countdown second) and folds consecutive identical events into `repeat`.
     */
    fun compactTimeline(timeline: List<JSONObject>): List<JSONObject> {
        val compact = mutableListOf<JSONObject>()
        var previousKey = ""
        timeline.filter {
            it.optString("type") != "accessibility_observation" ||
                it.optString("result") == "ui_state_changed" || isFailure(it)
        }.forEach { event ->
            val key = listOf("device", "type", "action", "result", "event", "detail")
                .joinToString("|") { event.optString(it) }
            if (key == previousKey && compact.isNotEmpty()) {
                compact.last().put("repeat", compact.last().optInt("repeat", 1) + 1)
            } else {
                previousKey = key
                compact += event
            }
        }
        return compact
    }

    fun isFailure(event: JSONObject): Boolean {
        val result = event.optString("result").lowercase()
        val message = event.optString("event").lowercase()
        return result.contains("fail") || result in FAILURE_RESULTS ||
            FAILURE_WORDS.any { message.contains(it) }
    }

    /** One line per timer: running state, current countdown and Samsung display text. */
    fun timerSummary(raw: String?, label: String, nowEpochMs: Long): String {
        if (raw.isNullOrBlank()) return "$label: -"
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return "$label: unlesbar"
        val runningFlag = json.optBoolean("timerChronometerRunning")
        // Watch notification states always carry the flag; "false" without a
        // readable remaining time only means "not reported".
        val runningKnown = json.has("timerChronometerRunning") && !json.isNull("timerChronometerRunning") &&
            (runningFlag || json.optLong("remainingAtCaptureMs", -1L) >= 0L)
        val status = TimerStateLogic.effectiveStatus(json.optString("status"), json.optString("timerStatus"))
        val paused = TimerStateLogic.isPaused(status, runningKnown, runningFlag)
        val running = when {
            paused -> "pausiert"
            runningKnown -> "läuft"
            else -> status.ifBlank { "unbekannt" }
        }
        val remainingNow = TimerStateLogic.remainingNowMs(
            json.optLong("remainingAtCaptureMs", -1L),
            json.optLong("capturedAtEpochMs", 0L),
            paused,
            nowEpochMs
        )
        val countdown = if (remainingNow >= 0L) " ${TimerStateLogic.formatDuration(remainingNow)}" else ""
        val display = listOf("timerDisplayText", "secondaryInfo", "text", "title")
            .map { json.optString(it) }
            .firstOrNull { it.isNotBlank() }.orEmpty().take(75)
        return "$label: $running$countdown" + if (display.isNotBlank()) " | $display" else ""
    }

    private fun formatEvent(event: JSONObject, formatTime: (Long) -> String): String {
        val time = event.optLong("alignedTime", event.optLong("time"))
        val clock = if (time > 0L) formatTime(time) else "??:??:??"
        val device = if (event.optString("device") == "watch") "W" else "H"
        val type = event.optString("type").ifBlank { "event" }
        val action = event.optString("action").ifBlank { "-" }
        val result = event.optString("result").ifBlank { "-" }
        // Long enough for the capture line incl. "Status=…"; the compact report stays readable.
        val message = event.optString("event").replace(Regex("\\s+"), " ").take(110)
        val detail = event.optString("detail").replace(Regex("\\s+"), " ").take(100)
        val repeat = event.optInt("repeat", 1)
        return "$clock $device/$type $action $result | $message" +
            (if (detail.isNotBlank()) " | $detail" else "") +
            (if (repeat > 1) " x$repeat" else "")
    }

    private fun okOrMissing(value: Boolean) = if (value) "OK" else "MISSING"
}
