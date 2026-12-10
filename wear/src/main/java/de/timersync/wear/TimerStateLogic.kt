package de.timersync.wear

import java.util.Locale

/**
 * Pure timer-state helpers without Android dependencies (kept in line with the
 * phone module's TimerStateLogic) so the display decisions can be unit tested.
 */
object TimerStateLogic {
    val SUPPORTED_COMMANDS = setOf("pause", "resume", "cancel")

    /** Heuristic match of a Samsung action/control label for a timer command. */
    fun matchesCommand(command: String, label: String): Boolean = when (command.lowercase()) {
        "pause" -> label.contains("pause", true) || label.contains("paus", true)
        "resume" -> label.contains("resume", true) || label.contains("fortsetz", true) ||
            label.contains("weiter", true)
        "cancel" -> label.contains("cancel", true) || label.contains("abbrech", true) ||
            label.contains("stop", true)
        else -> false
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
