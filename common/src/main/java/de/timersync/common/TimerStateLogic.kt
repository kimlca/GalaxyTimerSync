package de.timersync.common

import java.util.Locale

/**
 * Pure timer-state helpers without Android dependencies, so that the decisions
 * behind the timer cards, the command matching and the remaining-time parsing
 * can be covered by JVM unit tests.
 */
object TimerStateLogic {
    /** `dismiss` stops a timer that has run out and is ringing. */
    val SUPPORTED_COMMANDS = setOf("pause", "resume", "cancel", "dismiss")

    private val DISMISS_WORDS = listOf("verwerf", "schließ", "schliess", "beend", "stop", "dismiss", "close")

    /** Heuristic match of a Samsung action/control label for a timer command. */
    fun matchesCommand(command: String, label: String): Boolean = when (command.lowercase()) {
        "pause" -> label.contains("pause", true) || label.contains("paus", true)
        "resume" -> label.contains("resume", true) || label.contains("fortsetz", true) ||
            label.contains("weiter", true)
        "cancel" -> label.contains("cancel", true) || label.contains("abbrech", true) ||
            label.contains("stop", true)
        "dismiss" -> DISMISS_WORDS.any { label.contains(it, true) }
        else -> false
    }

    /**
     * Samsung Clock posts a group summary next to the actual timer notification.
     * The summary carries neither actions nor a countdown, so treating it as a
     * timer would publish a bogus "unknown" state. Summaries that do carry
     * actions are kept, in case an app posts its only notification as a summary.
     */
    fun isEmptyGroupSummary(isGroupSummary: Boolean, actionCount: Int): Boolean =
        isGroupSummary && actionCount == 0

    /**
     * Whether a Samsung Clock notification on the phone describes a timer at all:
     * it offers Pause or Resume, counts down with a chronometer, or shows a
     * readable remaining time. Samsung Clock also posts other notifications (group
     * summaries, alarms, a ringing timer); treating those as "timer still active"
     * kept the watch mirror counting after the timer had been cancelled.
     */
    fun carriesTimerState(
        actionLabels: Collection<String>,
        countdownChronometer: Boolean,
        readableRemainingMs: Long,
    ): Boolean =
        runningStateFromActionLabels(actionLabels) != null ||
            countdownChronometer ||
            readableRemainingMs >= 0L

    /**
     * Infers whether the Samsung timer is running from its mutually exclusive
     * notification actions: a Pause action means running, a Resume action means
     * paused. Returns null if neither or both are present.
     */
    fun runningStateFromActionLabels(labels: Collection<String>): Boolean? {
        val cleaned = labels.map { it.trim() }.filter { it.isNotEmpty() }
        val hasPause = cleaned.any { matchesCommand("pause", it) }
        val hasResume = cleaned.any { matchesCommand("resume", it) }
        return when {
            hasPause && !hasResume -> true
            hasResume && !hasPause -> false
            else -> null
        }
    }

    /** Splits the stored `actions` string ("Pause | Abbrechen") back into labels. */
    fun splitActionLabels(actions: String): List<String> =
        actions.split('|').map { it.trim() }.filter { it.isNotEmpty() }

    /**
     * Remaining time of a count-down notification chronometer. Android stores
     * the chronometer target in `Notification.when` as wall-clock epoch time,
     * so it has to be compared with `System.currentTimeMillis()`, not with
     * `SystemClock.elapsedRealtime()`. Returns -1 when no target is known.
     */
    fun chronometerRemainingMs(whenEpochMs: Long, nowEpochMs: Long): Long =
        if (whenEpochMs <= 0L) -1L else (whenEpochMs - nowEpochMs).coerceAtLeast(0L)

    /**
     * Parses the duration in Samsung's secondary info such as "24 Min. 47 Sek." or
     * "21 min, 10 s / 16:22". Only the part before a slash is used. On current
     * One UI this is the timer's set duration, not its remaining time; see
     * PhoneRemainingTracker. Returns -1 when no positive duration can be read.
     */
    fun parseRemainingDurationMs(value: String): Long {
        val durationText = value.substringBefore('/').trim()
        if (durationText.isBlank()) return -1L

        fun amount(pattern: String): Long =
            Regex(pattern, RegexOption.IGNORE_CASE)
                .find(durationText)
                ?.groupValues
                ?.getOrNull(1)
                ?.toLongOrNull() ?: 0L

        val hours = amount("""(\d+)\s*(?:h|hr|hrs|hour|hours|std\.?|stunde|stunden)(?=\s|$|[,;/])""")
        val minutes = amount("""(\d+)\s*(?:min(?:ute)?s?\.?|minuten?)(?=\s|$|[,;/])""")
        val seconds = amount("""(\d+)\s*(?:s|sec(?:ond)?s?|sek(?:unde)?n?\.?|seconds?|sekunden?)(?=\s|$|[,;/])""")

        val totalSeconds = hours * 3600L + minutes * 60L + seconds
        return if (totalSeconds > 0L) totalSeconds * 1000L else -1L
    }

    /**
     * Phone states carry `status`; Watch notification states carry `timerStatus`.
     * Returns the first non-blank value.
     */
    fun effectiveStatus(status: String, timerStatus: String): String =
        status.ifBlank { timerStatus }

    /**
     * A timer state counts as paused if its status says so, or if its running
     * flag is explicitly known to be false.
     */
    fun isPaused(status: String, runningKnown: Boolean, running: Boolean): Boolean =
        status == "paused" || (runningKnown && !running)

    /**
     * Remaining time to display now. A paused timer stays frozen at the value
     * captured from Samsung; a running timer counts down from that value.
     */
    fun remainingNowMs(
        remainingAtCaptureMs: Long,
        capturedAtEpochMs: Long,
        paused: Boolean,
        nowEpochMs: Long
    ): Long {
        if (remainingAtCaptureMs < 0L || capturedAtEpochMs <= 0L) return -1L
        val elapsedSinceCapture = if (paused) 0L else (nowEpochMs - capturedAtEpochMs).coerceAtLeast(0L)
        return (remainingAtCaptureMs - elapsedSinceCapture).coerceAtLeast(0L)
    }

    /** Formats milliseconds as "mm:ss" or "h:mm:ss". */
    fun formatDuration(milliseconds: Long): String {
        val totalSeconds = (milliseconds / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(Locale.GERMANY, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.GERMANY, "%02d:%02d", minutes, seconds)
        }
    }
}
