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
        val label: String = "",
        /** Further timers running or paused on the same device besides this one. */
        val others: Int = 0
    ) {
        /** Wall-clock time at which a running timer reaches zero. */
        val endEpochMs: Long get() = computedAtEpochMs + remainingMs
    }

    private val GONE_STATUSES = setOf("notification_removed", "finished", "stopped", "cancelled")
    private val CLOCK_TEXT = Regex("""^\d{1,2}(:\d{2}){1,2}$""")

    /**
     * A set duration such as "33 min", "1 Std. 5 Min." or "5 m 30 s": Samsung's title of
     * a timer without a name. It is not a name and, shown as a title, looks like a
     * remaining time that does not update.
     */
    private val DURATION_TEXT = Regex(
        """^(\d+\s*(h|hr|hrs|hour|hours|std|stunde|stunden|m|min|mins|minute|minuten|minutes|s|sec|secs|sek|second|seconds|sekunde|sekunden)\.?[\s,]*)+$""",
        RegexOption.IGNORE_CASE
    )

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
            label = labelOf(state),
            others = state.optInt("otherTimers", 0).coerceAtLeast(0)
        )
    }

    /**
     * Which of several timers of one device to show: the running one that ends
     * first, like Samsung's own Now Bar; without a running one, the first paused.
     * Returns -1 if none of [views] is running or paused.
     */
    fun primaryIndex(views: List<View>): Int {
        val running = views.withIndex().filter { it.value.kind == Kind.RUNNING }
        if (running.isNotEmpty()) return running.minByOrNull { it.value.endEpochMs }!!.index
        return views.indexOfFirst { it.kind == Kind.PAUSED }
    }

    /**
     * Whether a timer last seen as [previous] and now gone has run out, rather
     * than been cancelled: it was running and its end time is (about) now. The
     * sending device decides this from its own clock, at the moment Samsung's
     * countdown notification or screen ends, so the alert follows the real end.
     */
    fun endedNaturally(
        previous: View?,
        nowEpochMs: Long,
        earlyToleranceMs: Long = 5_000L,
        lateToleranceMs: Long = 180_000L
    ): Boolean {
        if (previous == null || previous.kind != Kind.RUNNING) return false
        val end = previous.endEpochMs
        return nowEpochMs >= end - earlyToleranceMs && nowEpochMs <= end + lateToleranceMs
    }

    /** Payload of [SyncProtocol.PATH_TIMER_ENDED]. */
    fun endedPayload(previous: View, source: String, nowEpochMs: Long): String = JSONObject()
        .put("source", source)
        .put("label", previous.label)
        .put("endEpochMs", previous.endEpochMs)
        .put("detectedAtEpochMs", nowEpochMs)
        .toString()

    /**
     * Whether an ended message repeats one already shown (the watch can report
     * the same end from its notification and from the timer screen).
     */
    fun isSameEnd(previousPayload: String?, payload: String, toleranceMs: Long = 10_000L): Boolean {
        val a = previousPayload?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        val b = runCatching { JSONObject(payload) }.getOrNull() ?: return false
        return a.optString("label") == b.optString("label") &&
            kotlin.math.abs(a.optLong("endEpochMs") - b.optLong("endEpochMs")) <= toleranceMs
    }

    /**
     * Whether [next] differs enough from the notification currently shown to repost
     * it. Small drifts of a running end time come from clock offsets between the
     * devices; reposting for them would only make the countdown jitter.
     */
    fun needsUpdate(previous: View?, next: View, toleranceMs: Long = 1_500L): Boolean {
        if (previous == null || previous.kind != next.kind || previous.label != next.label ||
            previous.others != next.others
        ) return true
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

    /**
     * Remaining time in whole minutes, rounded up, for the notification title: the
     * Now Bar on Samsung's lock screen shows the title, not the ticking clock.
     */
    fun minutesLeftText(remainingMs: Long): String {
        val minutes = (remainingMs + 59_999L) / 60_000L
        if (minutes < 1L) return Lang.t("Noch < 1 Min.", "< 1 min left")
        val hours = minutes / 60L
        val rest = minutes % 60L
        return when {
            hours == 0L -> Lang.t("Noch $rest Min.", "$rest min left")
            rest == 0L -> Lang.t("Noch $hours Std.", "$hours h left")
            else -> Lang.t("Noch $hours Std. $rest Min.", "$hours h $rest min left")
        }
    }

    /** Short form of [minutesLeftText] for Samsung's status bar chip: "28 Min." / "28 min". */
    fun minutesLeftShort(remainingMs: Long): String {
        val minutes = (remainingMs + 59_999L) / 60_000L
        if (minutes < 1L) return Lang.t("< 1 Min.", "< 1 min")
        val hours = minutes / 60L
        val rest = minutes % 60L
        return when {
            hours == 0L -> Lang.t("$rest Min.", "$rest min")
            rest == 0L -> Lang.t("$hours Std.", "$hours h")
            else -> Lang.t("$hours Std. $rest Min.", "$hours h $rest min")
        }
    }

    /** Delay until [minutesLeftText] changes, a moment after the minute flips. */
    fun nextMinuteChangeInMs(remainingMs: Long): Long {
        if (remainingMs <= 0L) return -1L
        val minutes = (remainingMs + 59_999L) / 60_000L
        return remainingMs - (minutes - 1L) * 60_000L + 200L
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
            .firstOrNull { it.isNotEmpty() && !CLOCK_TEXT.matches(it) && !DURATION_TEXT.matches(it) }
            ?.take(40)
            .orEmpty()
    }
}
