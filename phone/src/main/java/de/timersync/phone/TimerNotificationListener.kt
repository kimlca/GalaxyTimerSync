package de.timersync.phone

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableStatusCodes
import org.json.JSONArray
import org.json.JSONObject

class TimerNotificationListener : NotificationListenerService() {
    private val tag = "TimerSyncPhone"
    private val actions = mutableMapOf<String, PendingIntent>()
    private var messageListener: MessageClient.OnMessageReceivedListener? = null

    override fun onCreate() {
        super.onCreate()
        recordEvent("Listener-Service erstellt")
        DiagnosticLog.advertiseCapability(this, "phone")
        val listener = MessageClient.OnMessageReceivedListener { message ->
            when (message.path) {
                "/timer/command" -> {
                    val command = String(message.data, Charsets.UTF_8)
                    recordAction("Watch-Befehl empfangen: $command", command, "received")
                    val match = actions.entries.firstOrNull { (label, _) -> matches(command, label) }
                    if (match == null) {
                        recordAction("Kein passender Samsung-Timer-Button für Befehl: $command", command, "no_action")
                        Log.w(tag, "No matching Samsung Timer action for $command")
                    } else {
                        runCatching { match.value.send() }
                            .onSuccess {
                                actions.clear()
                                recordAction(
                                    "Samsung-Timer-PendingIntent gesendet: ${match.key}",
                                    command, "pending_intent_sent",
                                    "Send-Aufruf ohne Exception; tatsächliche Timer-Statusänderung wird separat geprüft"
                                )
                            }
                            .onFailure {
                                recordAction(
                                    "Fehler beim Auslösen der Timer-Aktion: ${it.javaClass.simpleName}",
                                    command, "send_failed", it.message ?: ""
                                )
                                Log.e(tag, "Could not send Samsung Timer action", it)
                            }
                    }
                }
                "/timer/state" -> getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                    .putString("remote_state", String(message.data, Charsets.UTF_8)).apply()
                "/diagnostics/watch" -> {
                    val diagnostic = String(message.data, Charsets.UTF_8)
                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                        .putString("watch_diagnostic", diagnostic)
                        .apply()
                    recordEvent("Watch-Diagnose empfangen")
                }
                "/diagnostics/watch/final" -> {
                    val report = String(message.data, Charsets.UTF_8)
                    val parsed = runCatching { JSONObject(report) }.getOrNull()
                    val reportSessionId = parsed?.optString("sessionId").orEmpty()
                    val currentSessionId = getSharedPreferences("sync", Context.MODE_PRIVATE)
                        .getString("diagnostic_session_id", "").orEmpty()
                    if (reportSessionId == currentSessionId && reportSessionId.isNotBlank() && parsed != null) {
                        val stored = getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                            .putString("watch_session_report", report)
                            .putBoolean("diagnostic_waiting_watch", false)
                            .putBoolean("diagnostic_watch_start_pending", false)
                            .putString("diagnostic_watch_ack_status", "pending")
                            .commit()
                        DiagnosticLog.record(
                            this, "phone", "Watch-Abschlussbericht empfangen",
                            type = "diagnostic_transport", action = "final_report", result = if (stored) "persisted" else "persist_failed",
                            detail = "bytes=" + message.data.size + ", events=" + (parsed.optJSONArray("events")?.length() ?: 0)
                        )
                        if (stored) {
                            val ack = JSONObject()
                                .put("sessionId", reportSessionId)
                                .put("status", "received")
                                .put("phoneReceivedAtEpochMs", System.currentTimeMillis())
                                .put("reportBytes", message.data.size)
                                .toString()
                            Wearable.getMessageClient(this)
                                .sendMessage(message.sourceNodeId, "/diagnostics/watch/ack", ack.toByteArray(Charsets.UTF_8))
                                .addOnSuccessListener {
                                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                                        .putString("diagnostic_watch_ack_status", "sent")
                                        .commit()
                                    DiagnosticLog.record(
                                        this, "phone", "Empfangsbestätigung an Watch übertragen",
                                        type = "diagnostic_transport", action = "final_report_ack", result = "sent"
                                    )
                                }
                                .addOnFailureListener { error ->
                                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                                        .putString("diagnostic_watch_ack_status", "failed")
                                        .commit()
                                    DiagnosticLog.record(
                                        this, "phone", "Empfangsbestätigung an Watch fehlgeschlagen: " + error.javaClass.simpleName,
                                        type = "diagnostic_transport", action = "final_report_ack", result = "failed",
                                        detail = error.message ?: ""
                                    )
                                }
                        } else {
                            recordEvent("Watch-Abschlussbericht konnte nicht dauerhaft gespeichert werden; keine Empfangsbestätigung gesendet")
                        }
                    } else {
                        recordEvent("Veralteter oder ungültiger Watch-Abschlussbericht ignoriert; Sitzung passt nicht")
                    }
                }
                "/diagnostics/watch/ack_confirmed" -> {
                    val confirmation = String(message.data, Charsets.UTF_8)
                    val parsed = runCatching { JSONObject(confirmation) }.getOrNull()
                    val confirmedSession = parsed?.optString("sessionId").orEmpty()
                    val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
                    val currentSession = prefs.getString("diagnostic_session_id", "").orEmpty()
                    if (confirmedSession.isNotBlank() && confirmedSession == currentSession && parsed != null) {
                        prefs.edit()
                            .putString("diagnostic_watch_ack_status", "confirmed")
                            .putBoolean("diagnostic_watch_ack_confirmed", true)
                            .putLong("diagnostic_watch_ack_confirmed_at", parsed.optLong("watchConfirmedAtEpochMs", System.currentTimeMillis()))
                            .commit()
                        DiagnosticLog.record(
                            this, "phone", "Watch hat den Empfangs-ACK für den Abschlussbericht bestätigt",
                            type = "diagnostic_transport", action = "final_report_ack", result = "confirmed",
                            detail = "sessionId=$confirmedSession"
                        )
                    } else {
                        recordEvent("Veraltete oder ungültige ACK-Bestätigung der Watch ignoriert")
                    }
                }
                "/diagnostics/watch/status" -> {
                    val status = String(message.data, Charsets.UTF_8)
                    val parsed = runCatching { JSONObject(status) }.getOrNull()
                    val statusValue = parsed?.optString("status").orEmpty()
                    val statusSessionId = parsed?.optString("sessionId").orEmpty()
                    val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
                    val currentSessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
                    if (statusSessionId == currentSessionId && statusSessionId.isNotBlank() && parsed != null) {
                        val editor = prefs.edit().putString("watch_diagnostic_status", status)
                        if (statusValue == "recording") {
                            val phoneSentEpoch = prefs.getLong("diagnostic_phone_start_sent_epoch_ms", 0L)
                            val phoneSentElapsed = prefs.getLong("diagnostic_phone_start_sent_elapsed_ms", 0L)
                            val phoneReceivedElapsed = SystemClock.elapsedRealtime()
                            val watchEpoch = parsed.optLong("watchEpochMs", 0L)
                            val watchElapsed = parsed.optLong("watchElapsedRealtimeMs", 0L)
                            if (phoneSentEpoch > 0L && phoneSentElapsed > 0L &&
                                phoneReceivedElapsed >= phoneSentElapsed && watchEpoch > 0L && watchElapsed > 0L) {
                                val roundTripElapsed = phoneReceivedElapsed - phoneSentElapsed
                                val halfRoundTrip = roundTripElapsed / 2L
                                val phoneAnchorEpoch = phoneSentEpoch + halfRoundTrip
                                val phoneAnchorElapsed = phoneSentElapsed + halfRoundTrip
                                editor
                                    .putLong("diagnostic_clock_anchor_phone_epoch_ms", phoneAnchorEpoch)
                                    .putLong("diagnostic_clock_anchor_phone_elapsed_ms", phoneAnchorElapsed)
                                    .putLong("diagnostic_clock_anchor_watch_elapsed_ms", watchElapsed)
                                    .putLong("diagnostic_clock_offset_phone_minus_watch_ms", phoneAnchorEpoch - watchEpoch)
                                    .putLong("diagnostic_clock_uncertainty_ms", halfRoundTrip)
                            }
                            editor.putBoolean("diagnostic_watch_start_pending", false)
                        }
                        editor.commit()
                    }
                    DiagnosticLog.record(
                        this, "phone", "Watch-Diagnose-Status empfangen: " + statusValue,
                        type = "diagnostic_transport", action = "watch_status", result = statusValue,
                        detail = status
                    )
                }
                "/timer/command/state" -> {
                    val result = String(message.data, Charsets.UTF_8)
                    val parsed = runCatching { JSONObject(result) }.getOrNull()
                    val command = parsed?.optString("command").orEmpty()
                    val status = parsed?.optString("status").orEmpty()
                    val detail = parsed?.optString("detail").orEmpty()
                    DiagnosticLog.record(
                        this, "phone",
                        "Watch-Timer-Zustandsprüfung: " + command + " – " + status,
                        type = "timer_control", action = command, result = status, detail = detail
                    )
                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                        .putString("last_watch_command_state_result", result)
                        .apply()
                }
                "/timer/command/result" -> {
                    val result = String(message.data, Charsets.UTF_8)
                    val parsed = runCatching { JSONObject(result) }.getOrNull()
                    val command = parsed?.optString("command").orEmpty()
                    val status = parsed?.optString("status").orEmpty()
                    val action = parsed?.optString("action").orEmpty()
                    val detail = parsed?.optString("detail").orEmpty()
                    DiagnosticLog.record(
                        this, "phone",
                        "Watch-Steuerung: Befehl=${command.ifBlank { "unbekannt" }}, Ergebnis=${status.ifBlank { "unbekannt" }}" +
                            (if (action.isNotBlank()) ", Aktion=$action" else ""),
                        type = "timer_control", action = command, result = status, detail = detail
                    )
                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                        .putString("last_watch_command_result", result)
                        .apply()
                }
            }
        }
        messageListener = listener
        Wearable.getMessageClient(this).addListener(listener)
    }

    override fun onDestroy() {
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
        messageListener = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = activeNotifications.orEmpty().filter { isTimerPackage(it.packageName) }
        recordEvent("Benachrichtigungszugriff verbunden; aktive Timer-Benachrichtigungen: ${active.size}")
        // Re-read notifications that are already active when the listener reconnects.
        active.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        recordEvent("Benachrichtigungszugriff getrennt")
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) {
            val candidate = sbn.packageName.contains("timer", true) ||
                sbn.packageName.contains("clock", true)
            if (candidate) recordEvent("Uhr-/Timer-Benachrichtigung aus unbekanntem Paket: ${sbn.packageName}, ID=${sbn.id}")
            return
        }
        val n = sbn.notification ?: return
        recordEvent("Timer-Benachrichtigung empfangen: Paket=${sbn.packageName}, ID=${sbn.id}, Key=${sbn.key}")
        val actionLabels = mutableListOf<String>()
        val newActions = mutableMapOf<String, PendingIntent>()
        n.actions?.forEach { action ->
            val label = action.title?.toString().orEmpty()
            if (label.isNotBlank() && action.actionIntent != null) {
                newActions[label] = action.actionIntent
                actionLabels += label
            }
        }
        if (newActions.isNotEmpty()) {
            actions.clear()
            actions.putAll(newActions)
        }
        val extras = n.extras
        val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        val chronometerBase = n.`when`
        val secondaryInfo = extras.getCharSequence("android.ongoingActivityNoti.secondaryInfo")?.toString().orEmpty()
        val remainingAtCapture = if (showChronometer && countDown && chronometerBase > 0L) {
            (chronometerBase - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        } else {
            parseRemainingDurationMs(secondaryInfo)
        }
        val remainingSource = when {
            showChronometer && countDown && chronometerBase > 0L -> "notification_chronometer"
            remainingAtCapture >= 0L -> "samsung_secondary_info"
            else -> "unavailable"
        }
        val extraKeys = JSONArray().apply { extras.keySet().sorted().forEach { put(it) } }
        val extraValues = bundleToJson(extras)
        val customBundle = extras.get("customDisplayBundle") as? Bundle
        val data = JSONObject().apply {
            put("source", "phone")
            put("package", sbn.packageName)
            put("notificationId", sbn.id)
            put("notificationTag", sbn.tag ?: JSONObject.NULL)
            put("notificationKey", sbn.key)
            put("notificationFlags", n.flags)
            put("notificationCategory", n.category ?: JSONObject.NULL)
            put("notificationChannelId", if (android.os.Build.VERSION.SDK_INT >= 26) n.channelId ?: JSONObject.NULL else JSONObject.NULL)
            put("notificationGroup", n.group ?: JSONObject.NULL)
            put("notificationSortKey", n.sortKey ?: JSONObject.NULL)
            put("notificationPriority", n.priority)
            put("notificationVisibility", n.visibility)
            put("notificationNumber", n.number)
            put("notificationTimeoutAfter", if (android.os.Build.VERSION.SDK_INT >= 26) n.timeoutAfter else 0L)
            put("tickerText", n.tickerText?.toString() ?: "")
            put("title", extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            put("text", extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty())
            put("bigText", extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty())
            put("subText", extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty())
            put("infoText", extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString().orEmpty())
            put("summaryText", extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString().orEmpty())
            put("secondaryInfo", secondaryInfo)
            put("remainingSource", remainingSource)
            put("when", n.`when`)
            put("postTime", sbn.postTime)
            put("ongoing", (n.flags and Notification.FLAG_ONGOING_EVENT) != 0)
            put("usesChronometer", showChronometer)
            put("chronometerCountDown", countDown)
            put("chronometerBase", chronometerBase)
            put("remainingAtCaptureMs", remainingAtCapture)
            put("capturedAtEpochMs", System.currentTimeMillis())
            put("progress", extras.getInt(Notification.EXTRA_PROGRESS, -1))
            put("progressMax", extras.getInt(Notification.EXTRA_PROGRESS_MAX, -1))
            put("progressIndeterminate", extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false))
            put("actions", actionLabels.joinToString(" | "))
            put("extraKeys", extraKeys)
            put("extraValues", extraValues)
            put("customDisplayBundle", customBundle?.let { bundleToJson(it) } ?: JSONObject())
            put("postedAt", System.currentTimeMillis())
        }.toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", data).apply()
        sendToWatch("/timer/state", compactTimerStateForTransport(data))
        recordEvent("Timer-Daten erfasst; Aktionen=${actionLabels.joinToString("|").ifBlank { "keine" }}")
        Log.i(tag, "Samsung Timer notification captured: $data")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        recordEvent("Timer-Benachrichtigung entfernt: Paket=${sbn.packageName}, ID=${sbn.id}, Key=${sbn.key}")
        val remaining = activeNotifications.orEmpty()
            .filter { it.key != sbn.key && isTimerPackage(it.packageName) }
        if (remaining.isNotEmpty()) {
            remaining.maxByOrNull { it.postTime }?.let { onNotificationPosted(it) }
            return
        }
        actions.clear()
        val stopped = JSONObject()
            .put("source", "phone")
            .put("status", "notification_removed")
            .put("postedAt", System.currentTimeMillis())
            .toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", stopped).apply()
        sendToWatch("/timer/state", stopped)
    }


    private fun compactTimerStateForTransport(raw: String): String {
        val source = runCatching { JSONObject(raw) }.getOrElse { return raw.take(60 * 1024) }
        val allowedKeys = listOf(
            "source", "status", "package", "notificationId", "notificationTag", "notificationKey",
            "title", "text", "bigText", "subText", "infoText", "summaryText", "secondaryInfo",
            "remainingSource", "when", "postTime", "ongoing", "usesChronometer",
            "chronometerCountDown", "chronometerBase", "remainingAtCaptureMs", "capturedAtEpochMs",
            "progress", "progressMax", "progressIndeterminate", "actions", "extraKeys", "postedAt"
        )
        val compact = JSONObject().apply {
            allowedKeys.forEach { key -> if (source.has(key)) put(key, source.opt(key)) }
            put("transportReduced", true)
            put("transportOriginalBytes", raw.toByteArray(Charsets.UTF_8).size)
        }
        return compact.toString()
    }

    private fun recordEvent(message: String) {
        DiagnosticLog.record(this, "phone", message)
    }

    private fun recordAction(message: String, action: String, result: String, detail: String = "") {
        DiagnosticLog.record(
            this, "phone", message,
            type = "timer_control", action = action, result = result, detail = detail
        )
    }

    private fun parseRemainingDurationMs(value: String): Long {
        val durationText = value.substringBefore('/').trim()
        if (durationText.isBlank()) return -1L

        fun amount(pattern: String): Long =
            Regex(pattern, RegexOption.IGNORE_CASE)
                .find(durationText)
                ?.groupValues
                ?.getOrNull(1)
                ?.toLongOrNull() ?: 0L

        val hours = amount("""(\d+)\s*(?:h|hr|hrs|hour|hours|std|stunde|stunden)(?=\s|$|[,;/])""")
        val minutes = amount("""(\d+)\s*(?:min(?:ute)?s?\.?|minuten?)(?=\s|$|[,;/])""")
        val seconds = amount("""(\d+)\s*(?:s|sec(?:ond)?s?|sek(?:unde)?n?\.?|seconds?|sekunden?)(?=\s|$|[,;/])""")

        val totalSeconds = hours * 3600L + minutes * 60L + seconds
        return if (totalSeconds > 0L) totalSeconds * 1000L else -1L
    }

    private fun bundleToJson(bundle: Bundle): JSONObject {
        val result = JSONObject()
        bundle.keySet().sorted().forEach { key ->
            val value = runCatching { bundle.get(key) }.getOrNull()
            runCatching {
                when (value) {
                    null -> result.put(key, JSONObject.NULL)
                    is Bundle -> result.put(key, bundleToJson(value))
                    is CharSequence -> result.put(key, value.toString())
                    is String, is Number, is Boolean -> result.put(key, value)
                    is IntArray -> result.put(key, JSONArray(value.toList()))
                    is LongArray -> result.put(key, JSONArray(value.toList()))
                    is BooleanArray -> result.put(key, JSONArray(value.toList()))
                    is Array<*> -> result.put(key, JSONArray(value.map { it?.toString() }))
                    is Iterable<*> -> result.put(key, JSONArray(value.map { it?.toString() }))
                    else -> result.put(key, value.javaClass.name)
                }
            }
        }
        return result
    }

    private fun sendToWatch(path: String, payload: String) {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    recordEvent("Keine verbundene Watch gefunden; Übertragung nicht möglich")
                } else {
                    nodes.forEach { node ->
                        recordEvent("Watch verbunden: ${node.displayName} (${node.id})")
                        Wearable.getMessageClient(this)
                            .sendMessage(node.id, path, payload.toByteArray(Charsets.UTF_8))
                            .addOnSuccessListener {
                                recordEvent("Daten erfolgreich an Watch übertragen")
                            }
                            .addOnFailureListener { error ->
                                recordEvent("Übertragung an Watch fehlgeschlagen: ${describeWearableError(error)}")
                                Log.e(tag, "Failed sending timer state to watch", error)
                            }
                    }
                }
            }
            .addOnFailureListener { error ->
                recordEvent("Verbindungsstatus der Watch konnte nicht ermittelt werden: ${describeWearableError(error)}")
                Log.e(tag, "Could not get connected watch nodes", error)
            }
    }


    private fun describeWearableError(error: Exception): String {
        return if (error is ApiException) {
            val statusName = WearableStatusCodes.getStatusCodeString(error.statusCode)
            "ApiException code=${error.statusCode} (${statusName}), message=${error.statusMessage ?: "keine"}"
        } else {
            "${error.javaClass.simpleName}: ${error.message ?: "keine Fehlermeldung"}"
        }
    }

    private fun isTimerPackage(name: String) = name == "com.sec.android.app.clockpackage" || name == "com.samsung.android.watch.timer"
    private fun matches(command: String, label: String): Boolean = when (command.lowercase()) {
        "pause" -> label.contains("pause", true) || label.contains("paus", true)
        "resume" -> label.contains("resume", true) || label.contains("fortsetz", true) || label.contains("weiter", true)
        "cancel" -> label.contains("cancel", true) || label.contains("abbrech", true) || label.contains("stop", true)
        else -> false
    }
}
