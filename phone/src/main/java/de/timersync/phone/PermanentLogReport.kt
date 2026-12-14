package de.timersync.phone

import de.timersync.common.LogLevel
import org.json.JSONArray
import org.json.JSONObject

/**
 * The permanent log as text for the clipboard ("Protokoll kopieren"): both devices' logs
 * of the last days in one timeline, problems listed first. Free of Android APIs apart
 * from org.json, so it can be unit tested. Format: docs/DIAGNOSTICS.md.
 */
object PermanentLogReport {
    const val MAX_PROBLEMS = 30
    private const val MAX_DETAIL = 200

    data class Input(
        val phoneInfo: String,
        val phoneEvents: JSONArray,
        /** The watch's answer (LogTransfer.unpack), or null if it did not answer. */
        val watchLog: JSONObject?,
        /** Why the watch log is missing, e.g. "keine Verbindung". */
        val watchMissingReason: String,
        val retentionDays: Int,
        val createdAt: String,
        /** Formats an epoch timestamp as date and time, e.g. "14.12. 21:32:05". */
        val formatDateTime: (Long) -> String,
        /** Formats an epoch timestamp as time, e.g. "21:32:05". */
        val formatTime: (Long) -> String,
    )

    private data class Line(val time: Long, val device: String, val event: JSONObject)

    fun build(input: Input): String {
        val watchEvents = input.watchLog?.optJSONArray("events") ?: JSONArray()
        val lines = (entries(input.phoneEvents, "H") + entries(watchEvents, "W")).sortedBy { it.time }
        val problems = lines.filter { level(it.event) != LogLevel.INFO }
        return buildString {
            appendLine("GALAXY TIMER SYNC | DAUERPROTOKOLL v1")
            appendLine("Erstellt: ${input.createdAt} | Zeitraum: letzte ${input.retentionDays} Tage")
            appendLine("Handy: ${input.phoneInfo}")
            appendLine("Handy-Protokoll: ${summary(input.phoneEvents)}")
            val watch = input.watchLog
            if (watch == null) {
                appendLine("Uhr-Protokoll: FEHLT (${input.watchMissingReason})")
            } else {
                appendLine(
                    "Uhr: ${watch.optString("device", "?")} | Android ${watch.optString("android", "?")} | " +
                        "App ${watch.optString("appVersion", "?")} (${watch.optLong("appVersionCode", -1L)}) | " +
                        "Benachrichtigungszugriff ${if (watch.optBoolean("notificationListenerAccess")) "OK" else "FEHLT"} | " +
                        "Bedienungshilfe ${if (watch.optBoolean("accessibilityObserverEnabled")) "an" else "aus"}"
                )
                watch.optString("background").takeIf { it.isNotBlank() }?.let { appendLine("Uhr Hintergrund: $it") }
                val omitted = watch.optInt("eventsOmitted")
                appendLine("Uhr-Protokoll: ${summary(watchEvents)}" + if (omitted > 0) " | $omitted ältere für die Übertragung weggelassen" else "")
            }
            appendLine("Zeichen: H Handy, W Uhr, ! Fehler, ? Warnung, ×n wiederholt. Uhrzeiten der Uhr nach ihrer eigenen Uhr.")
            appendLine()
            appendLine("PROBLEME (neueste zuerst${if (problems.size > MAX_PROBLEMS) ", $MAX_PROBLEMS von ${problems.size}" else ""}):")
            if (problems.isEmpty()) appendLine("  keine")
            problems.asReversed().take(MAX_PROBLEMS).forEach { appendLine(format(it, input)) }
            appendLine()
            appendLine("VERLAUF (alt → neu, ${lines.size} Einträge):")
            lines.forEach { appendLine(format(it, input)) }
        }
    }

    private fun entries(events: JSONArray, device: String): List<Line> =
        (0 until events.length()).mapNotNull { i ->
            events.optJSONObject(i)?.let { Line(it.optLong("time"), device, it) }
        }

    private fun level(event: JSONObject): LogLevel = event.optString("level").let { key ->
        if (key.isBlank()) LogLevel.of(event.optString("type"), event.optString("result"), event.optString("event"))
        else LogLevel.fromKey(key)
    }

    private fun summary(events: JSONArray): String {
        var errors = 0
        var warnings = 0
        for (i in 0 until events.length()) {
            val event = events.optJSONObject(i) ?: continue
            val count = event.optInt("repeat", 1)
            when (level(event)) {
                LogLevel.ERROR -> errors += count
                LogLevel.WARNING -> warnings += count
                LogLevel.INFO -> Unit
            }
        }
        return "${events.length()} Einträge, $errors Fehler, $warnings Warnungen"
    }

    private fun format(line: Line, input: Input): String {
        val e = line.event
        val codes = listOf(e.optString("type"), e.optString("action"), e.optString("result"))
            .filter { it.isNotBlank() && it != "event" }
            .joinToString("/")
        return buildString {
            append(input.formatDateTime(line.time)).append(' ').append(line.device).append(' ')
            append(level(e).marker).append(' ').append(e.optString("event"))
            if (codes.isNotEmpty()) append(" [").append(codes).append(']')
            e.optString("detail").takeIf { it.isNotBlank() }?.let { append(" – ").append(it.take(MAX_DETAIL)) }
            val repeats = e.optInt("repeat", 1)
            if (repeats > 1) {
                append(" ×").append(repeats)
                e.optLong("lastTime").takeIf { it > 0 }?.let { append(" bis ").append(input.formatTime(it)) }
            }
        }
    }
}
