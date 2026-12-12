package de.timersync.common

/**
 * Reads the timer screen of Samsung Clock on the phone from its accessibility
 * tree. While Clock is in front, Samsung removes its timer notifications, so
 * this is the only source of the remaining time then.
 *
 * Samsung does not document the screen, so the parser uses general features
 * rather than fixed view IDs: the largest clock text (`21:06`, `1:05:00`) is the
 * countdown, the Pause/Fortsetzen buttons give the running state, and the
 * selected tab or the stopwatch's own buttons (Runde, Zurücksetzen) rule out
 * the stopwatch. Pure Kotlin, so it is unit-tested without Android.
 */
object ClockScreenParser {

    /** One accessibility node, reduced to what the parser needs. */
    data class Node(
        val text: String = "",
        val description: String = "",
        val viewId: String = "",
        val clickable: Boolean = false,
        val selected: Boolean = false,
        val heightPx: Int = 0
    ) {
        val label: String get() = text.ifBlank { description }.trim()
    }

    enum class Kind {
        /** A timer counting down. */
        RUNNING,
        /** A paused timer. */
        PAUSED,
        /** The timer tab with no timer (after Abbrechen or at the end). */
        IDLE,
        /** Several countdowns at once: Samsung's list of timers. */
        SEVERAL,
        /** Another tab, or a screen the parser does not understand. */
        OTHER
    }

    data class Screen(val kind: Kind, val remainingMs: Long = -1L) {
        /** Short text for the diagnostic log. */
        fun describe(): String = when (kind) {
            Kind.RUNNING -> "läuft ${TimerStateLogic.formatDuration(remainingMs)}"
            Kind.PAUSED -> "pausiert ${TimerStateLogic.formatDuration(remainingMs)}"
            Kind.IDLE -> "kein Timer"
            Kind.SEVERAL -> "mehrere Timer"
            Kind.OTHER -> "anderer Bildschirm"
        }
    }

    private val CLOCK_TEXT = Regex("""^(\d{1,2}):(\d{2})(?::(\d{2}))?$""")
    private val TABS = mapOf(
        "timer" to "timer",
        "alarm" to "other", "wecker" to "other",
        "weltuhr" to "other", "world clock" to "other",
        "stoppuhr" to "other", "stopwatch" to "other"
    )
    private val PAUSE = listOf("pause", "anhalten")
    private val RESUME = listOf("fortsetzen", "resume", "weiter")
    private val START = listOf("starten", "start")
    private val STOPWATCH = listOf("runde", "lap", "zurücksetzen", "reset")

    fun parse(nodes: List<Node>): Screen {
        val selectedTab = nodes.filter { it.selected }
            .firstNotNullOfOrNull { TABS[it.label.lowercase()] }
        if (selectedTab == "other") return Screen(Kind.OTHER)

        val buttons = nodes.filter { it.clickable }.map { it.label.lowercase() }
        fun has(words: List<String>) = buttons.any { label -> words.any { label == it || label.startsWith("$it ") } }
        if (selectedTab == null && has(STOPWATCH)) return Screen(Kind.OTHER)
        val pause = has(PAUSE)
        val resume = has(RESUME)

        // Countdown candidates: clock texts that are not buttons. Presets are
        // clickable rows, but their texts often are plain, non-clickable views.
        val clocks = nodes.filter { !it.clickable && CLOCK_TEXT.matches(it.text.trim()) }
        if (clocks.isEmpty()) {
            val idle = selectedTab == "timer" && !pause && !resume && has(START)
            return Screen(if (idle) Kind.IDLE else Kind.OTHER)
        }
        // The countdown is the largest; the end time ("16:22") is smaller.
        val tallest = clocks.maxOf { it.heightPx }
        val big = clocks.filter { it.heightPx >= tallest * 0.8 }.map { it.text.trim() }.distinct()
        if (big.size > 1) {
            // Several times without Pause or Resume, but with Start: the preset list of
            // the empty timer tab. Running timers always offer Pause or Resume.
            val presets = !pause && !resume && has(START)
            return Screen(if (presets) Kind.IDLE else Kind.SEVERAL)
        }
        val remaining = clockTextMs(big.single())
        return when {
            pause && !resume -> Screen(Kind.RUNNING, remaining)
            resume && !pause -> Screen(Kind.PAUSED, remaining)
            else -> Screen(Kind.OTHER)
        }
    }

    /** `21:06` → 21 min 6 s, `1:05:00` → 1 h 5 min. */
    fun clockTextMs(text: String): Long {
        val match = CLOCK_TEXT.matchEntire(text.trim()) ?: return -1L
        val (a, b, c) = match.destructured
        return if (c.isEmpty()) {
            (a.toLong() * 60L + b.toLong()) * 1_000L
        } else {
            (a.toLong() * 3_600L + b.toLong() * 60L + c.toLong()) * 1_000L
        }
    }
}
