package de.timersync.wear

/**
 * Parses the Samsung Timer accessibility description or the numeric timer digit nodes.
 * Returns -1 when no reliable time could be read; zero is a valid, finished countdown.
 */
object TimerAccessibilityParser {
    fun parseRemainingDurationMs(
        description: String,
        numericParts: Map<String, String> = emptyMap()
    ): Long {
        fun amount(pattern: String): Long? =
            Regex(pattern, RegexOption.IGNORE_CASE).find(description)
                ?.groupValues?.getOrNull(1)?.toLongOrNull()

        val hours = amount("(\\d+)\\s*(?:h|hr|hrs|hour|hours|std|stunde|stunden)\\b")
        val minutes = amount("(\\d+)\\s*(?:m|min|mins|minute|minutes|minuten?)\\b")
        val seconds = amount("(\\d+)\\s*(?:s|sec|secs|second|seconds|sek|sekunde|sekunden)\\b")
        if (hours != null || minutes != null || seconds != null) {
            return (hours ?: 0L) * 3_600_000L +
                (minutes ?: 0L) * 60_000L +
                (seconds ?: 0L) * 1_000L
        }

        fun component(name: String): Long? {
            numericParts[name]?.toLongOrNull()?.let { return it }
            val prefix = numericParts["${name}_prefix"].orEmpty()
            val postfix = numericParts["${name}_postfix"].orEmpty()
            val combined = (prefix + postfix).takeIf { it.isNotBlank() } ?: return null
            return combined.toLongOrNull()
        }

        val digitHours = component("timer_hour")
        val digitMinutes = component("timer_minute")
        val digitSeconds = component("timer_second")
        if (digitHours == null && digitMinutes == null && digitSeconds == null) return -1L
        return (digitHours ?: 0L) * 3_600_000L +
            (digitMinutes ?: 0L) * 60_000L +
            (digitSeconds ?: 0L) * 1_000L
    }
}
