package de.timersync.common

import org.json.JSONObject

/**
 * Decides what the mirror notification shows for a timer state received from
 * the other device: the phone mirrors the watch timer and vice versa.
 *
 * Kept free of notification APIs so it can be unit-tested on the JVM.
 */
object TimerMirror {
    enum class Kind {
        /** Counting down: show a live count-down chronometer. */
        RUNNING,

        /** Paused: show the frozen remaining time. */
        PAUSED,

        /** No timer any more (ended, cancelled, notification removed): remove the mirror. */
        GONE,

        /** Not enough information (e.g. a transient unknown state): keep what is shown. */
        UNCHANGED
    }

    data class View(
        val kind: Kind,
        /** Remaining time at [View.computedAtEpochMs], -1 if unknown. */
        val remainingMs: Long = -1L,
        val computedAtEpochMs: Long = 0L,
        /** Timer name from Samsung, empty if none is known. */
        val label: String = ""
    ) {
        /** Wall-clock time at which a running timer reaches zero. */
        val endEpochMs: Long get() = computedAtEpochMs + remainingMs
    }

    private val GONE_STATUSES = setOf("notification_removed", "finished", "stopped", "cancelled")
    private val CLOCK_TEXT = Regex("""^\d{1,2}(:\d{2}){1,2}$""")

    fun evaluate(state: JSONObject?, nowEpochMs: Long): View {
        if (state == null) return View(Kind.GONE)
        val status = TimerStateLogic.effectiveStatus(state.optString("status"), state.optString("timerStatus"))
        if (status in GONE_STATUSES) return View(Kind.GONE)

        val runningKnown = state.has("timerChronometerRunning") && !state.isNull("timerChronometerRunning")
        val paused = TimerStateLogic.isPaused(status, runningKnown, state.optBoolean("timerChronometerRunning"))
        val remaining = TimerStateLogic.remainingNowMs(
            state.optLong("remainingAtCaptureMs", -1L),
            state.optLong("capturedAtEpochMs", 0L),
            paused,
            nowEpochMs
        )
        if (remaining < 0L) return View(Kind.UNCHANGED)
        // A running timer that reached zero is ringing on the other device; the mirror is done.
        if (remaining == 0L && !paused) return View(Kind.GONE)

        return View(
            kind = if (paused) Kind.PAUSED else Kind.RUNNING,
            remainingMs = remaining,
            computedAtEpochMs = nowEpochMs,
            label = labelOf(state)
        )
    }

    /**
     * Whether [next] differs enough from the notification currently shown to repost
     * it. Small drifts of a running end time come from clock offsets between the
     * devices; reposting for them would only make the countdown jitter.
     */
    fun needsUpdate(previous: View?, next: View, toleranceMs: Long = 1_500L): Boolean {
        if (previous == null || previous.kind != next.kind || previous.label != next.label) return true
        return when (next.kind) {
            Kind.RUNNING -> kotlin.math.abs(previous.endEpochMs - next.endEpochMs) > toleranceMs
            Kind.PAUSED -> previous.remainingMs / 1_000L != next.remainingMs / 1_000L
            Kind.GONE, Kind.UNCHANGED -> false
        }
    }

    /** Short German status line, e.g. `läuft · 06:44 (Pizza)`. */
    fun describe(view: View): String {
        val name = if (view.label.isNotEmpty()) " (${view.label})" else ""
        return when (view.kind) {
            Kind.RUNNING -> "läuft · ${TimerStateLogic.formatDuration(view.remainingMs)}$name"
            Kind.PAUSED -> "pausiert · ${TimerStateLogic.formatDuration(view.remainingMs)}$name"
            Kind.GONE -> "kein Timer"
            Kind.UNCHANGED -> "Timer erkannt, Restzeit unbekannt"
        }
    }

    /** Samsung's timer name, if the state carries one that is not just the time. */
    private fun labelOf(state: JSONObject): String {
        val candidates = listOf(
            state.optJSONObject("accessibilityTimerUi")?.optString("timerName").orEmpty(),
            state.optString("timerDisplayText"),
            state.optString("title")
        )
        return candidates
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() && !CLOCK_TEXT.matches(it) }
            ?.take(40)
            .orEmpty()
    }
}
