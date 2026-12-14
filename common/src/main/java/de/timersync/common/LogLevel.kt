package de.timersync.common

/**
 * Severity of a diagnostic event, derived from its type, result and text, so the call sites
 * need no extra argument. Used by the permanent log for the error counter and the markers
 * in the copied log.
 */
enum class LogLevel(val key: String, val marker: String) {
    INFO("info", " "),
    WARNING("warning", "?"),
    ERROR("error", "!");

    companion object {
        private val ERROR_PARTS = listOf(
            "fail", "error", "crash", "exception", "timeout", "invalid", "not_found",
            "not_clickable", "rejected", "denied"
        )
        private val WARNING_PARTS = listOf(
            "unavailable", "missing", "mismatch", "no_timer", "no_action", "stale", "retry",
            "disconnected", "interrupted", "partial", "unknown", "no_state_change"
        )
        private val ERROR_WORDS = listOf("fehlgeschlagen", "fehler", "absturz")
        private val WARNING_WORDS = listOf("getrennt", "nicht gesendet", "nicht verbunden", "nicht gefunden")

        fun of(type: String, result: String, message: String = ""): LogLevel {
            val codes = "${type.lowercase()} ${result.lowercase()}"
            val text = message.lowercase()
            return when {
                ERROR_PARTS.any { it in codes } || ERROR_WORDS.any { it in text } -> ERROR
                WARNING_PARTS.any { it in codes } || WARNING_WORDS.any { it in text } -> WARNING
                else -> INFO
            }
        }

        fun fromKey(key: String?): LogLevel = entries.firstOrNull { it.key == key } ?: INFO
    }
}
