package de.timersync.phone

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermanentLogReportTest {
    private fun event(time: Long, text: String, result: String = "", level: String = "info", repeat: Int = 1) =
        JSONObject().put("time", time).put("event", text).put("type", "timer_control")
            .put("result", result).put("level", level)
            .apply { if (repeat > 1) put("repeat", repeat).put("lastTime", time + 30_000) }

    private fun input(watch: JSONObject?) = PermanentLogReport.Input(
        phoneInfo = "SM-S948B | Android 17/37 | App 1.2.0 (29)",
        phoneEvents = JSONArray()
            .put(event(1_000, "Handy-Befehl gesendet: cancel", "sent"))
            .put(event(5_000, "Befehl fehlgeschlagen: pause", "failed", "error")),
        watchLog = watch,
        watchMissingReason = "keine Verbindung",
        retentionDays = 7,
        createdAt = "14.12.2026 21:40",
        formatDateTime = { "T$it" },
        formatTime = { "t$it" },
    )

    @Test
    fun mergesBothDevicesByTimeAndListsProblemsFirst() {
        val watch = JSONObject().put("device", "samsung SM-L715F").put("android", "16 (API 36)")
            .put("appVersion", "1.2.0").put("appVersionCode", 29).put("notificationListenerAccess", true)
            .put("events", JSONArray()
                .put(event(3_000, "Handy-Befehl empfangen: cancel", "received"))
                .put(event(4_000, "Timer-App nicht erreichbar", "accessibility_window_unavailable", "warning", repeat = 3)))
        val text = PermanentLogReport.build(input(watch))
        assertTrue(text, "Handy-Protokoll: 2 Einträge, 1 Fehler, 0 Warnungen" in text)
        assertTrue(text, "Uhr-Protokoll: 2 Einträge, 0 Fehler, 3 Warnungen" in text)

        val problems = text.substringAfter("PROBLEME").substringBefore("VERLAUF").lines().filter { it.startsWith("T") }
        assertEquals(listOf("T5000 H !", "T4000 W ?"), problems.map { it.take(9) })
        assertTrue(text, "×3 bis t34000" in text)

        val timeline = text.substringAfter("VERLAUF").lines().filter { it.startsWith("T") }.map { it.substringBefore(" ") }
        assertEquals(listOf("T1000", "T3000", "T4000", "T5000"), timeline)
    }

    @Test
    fun saysWhenTheWatchDidNotAnswer() {
        val text = PermanentLogReport.build(input(null))
        assertTrue(text, "Uhr-Protokoll: FEHLT (keine Verbindung)" in text)
        assertTrue(text, "[timer_control/failed]" in text)
    }
}
