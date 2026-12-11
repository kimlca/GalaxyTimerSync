package de.timersync.phone

import de.timersync.common.DiagnosticLog
import de.timersync.common.TimerMirror
import de.timersync.common.TimerStateLogic
import de.timersync.common.SyncProtocol
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private var actionsUpdatedAtEpochMs = 0L
    private val commandVerificationHandler = Handler(Looper.getMainLooper())
    private var pendingVerifiedCommand = ""
    private var pendingCommandBaselineRunning: Boolean? = null
    private var pendingCommandNodeId = ""
    private var pendingCommandTimeout: Runnable? = null
    private var messageListener: MessageClient.OnMessageReceivedListener? = null
    private var lastReportedWatchNodeIds: String? = null
    // Samsung updates its timer notification frequently; only log changes.
    private var lastCaptureSummary = ""
    // Last timer view sent to the watch. Samsung reposts its notification often;
    // states that would not change the watch display are not sent again, which
    // saves the watch from waking up for every update.
    private var lastSentView: TimerMirror.View? = null

    override fun onCreate() {
        super.onCreate()
        recordEvent("Listener-Service erstellt")
        DiagnosticLog.advertiseCapability(this, "phone")
        val listener = MessageClient.OnMessageReceivedListener { message ->
            when (message.path) {
                SyncProtocol.PATH_TIMER_COMMAND -> {
                    val command = String(message.data, Charsets.UTF_8).trim().lowercase()
                    recordAction("Watch-Befehl empfangen: $command", command, "received")
                    val baselineRunning = currentTimerRunningState()
                    if (pendingVerifiedCommand.isNotBlank()) {
                        completePendingCommandVerification(
                            "superseded",
                            "Ein neuer Steuerbefehl hat die vorherige Zustandsprüfung ersetzt"
                        )
                    }
                    val stale = actions.isNotEmpty() &&
                        System.currentTimeMillis() - actionsUpdatedAtEpochMs > 10 * 60 * 1000L
                    if (stale) {
                        actions.clear()
                        actionsUpdatedAtEpochMs = 0L
                    }
                    val match = actions.entries.firstOrNull { (label, _) -> matches(command, label) }
                    val result = when {
                        command !in TimerStateLogic.SUPPORTED_COMMANDS ->
                            commandResult(command, "invalid_command", detail = "Unbekannter Steuerbefehl")
                        match == null -> {
                            recordAction("Kein passender aktueller Samsung-Timer-Button für Befehl: $command", command, "no_action")
                            Log.w(tag, "No matching fresh Samsung Timer action for $command")
                            commandResult(
                                command, if (stale) "stale_action" else "no_action",
                                detail = "Keine passende aktuelle Notification-Action verfügbar. Die Aktion wird nicht blind ausgelöst."
                            )
                        }
                        else -> {
                            recordAction(
                                "Passende Samsung-Timer-Aktion gefunden: ${match.key}",
                                command, "action_found", "Methode=notification_action"
                            )
                            runCatching {
                                match.value.send()
                                actions.clear()
                                actionsUpdatedAtEpochMs = 0L
                                commandResult(
                                    command, "pending_intent_sent", match.key,
                                    "Samsung Notification-PendingIntent wurde ausgelöst; Timerzustand wird separat geprüft."
                                )
                            }.getOrElse { error ->
                                recordAction(
                                    "Fehler beim Auslösen der Timer-Aktion: ${error.javaClass.simpleName}",
                                    command, "send_failed", error.message ?: ""
                                )
                                Log.e(tag, "Could not send Samsung Timer action", error)
                                commandResult(
                                    command, "send_failed", match.key,
                                    "${error.javaClass.simpleName}: ${error.message ?: "keine Fehlermeldung"}"
                                )
                            }
                        }
                    }.put("time", System.currentTimeMillis()).toString()

                    getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
                        .putString("last_watch_to_phone_command_result", result)
                        .apply()
                    val parsed = JSONObject(result)
                    recordAction(
                        "Watch-Steuerung: Befehl=$command, Ergebnis=${parsed.optString("status")}",
                        command,
                        parsed.optString("status"),
                        parsed.optString("detail")
                    )
                    if (parsed.optString("status") == "pending_intent_sent") {
                        armPendingCommandVerification(command, baselineRunning, message.sourceNodeId)
                    }
                    sendCommandReply(message.sourceNodeId, SyncProtocol.PATH_TIMER_COMMAND_RESULT, result)
                }
                SyncProtocol.PATH_TIMER_STATE -> {
                    val raw = String(message.data, Charsets.UTF_8)
                    getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
                        .putString("remote_state", raw).apply()
                    WatchTimerNotification.update(this, raw)
                }
                SyncProtocol.PATH_TIMER_COMMAND_STATE -> {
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
                    getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
                        .putString("last_watch_command_state_result", result)
                        .apply()
                }
                SyncProtocol.PATH_TIMER_COMMAND_RESULT -> {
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
                    getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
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
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingCommandTimeout = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        val active = activeTimerNotifications()
        recordEvent("Benachrichtigungszugriff verbunden; aktive Timer-Benachrichtigungen: ${active.size}")
        // Re-read notifications that are already active when the listener reconnects;
        // without any, clear a mirror the watch may still show from before.
        if (active.isEmpty()) publishNoTimer("Kein Handy-Timer aktiv beim Verbinden")
        active.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        recordEvent("Benachrichtigungszugriff getrennt")
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) {
            // Our own mirror notification is not a Samsung timer.
            if (sbn.packageName == packageName) return
            val candidate = sbn.packageName.contains("timer", true) ||
                sbn.packageName.contains("clock", true)
            if (candidate) recordEvent("Uhr-/Timer-Benachrichtigung aus unbekanntem Paket: ${sbn.packageName}, ID=${sbn.id}")
            return
        }
        // Group summaries, alarms or a ringing timer carry no timer state. If no
        // timer notification is left, the timer has ended: tell the watch.
        if (!isTimerNotification(sbn)) {
            if (activeTimerNotifications().isEmpty()) publishNoTimer("Keine Timer-Benachrichtigung mehr aktiv (ID=${sbn.id})")
            return
        }
        val n = sbn.notification ?: return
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
            actionsUpdatedAtEpochMs = System.currentTimeMillis()
        } else if (System.currentTimeMillis() - actionsUpdatedAtEpochMs > 10 * 60 * 1000L) {
            actions.clear()
            actionsUpdatedAtEpochMs = 0L
        }
        val extras = n.extras
        val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        // Notification.when holds the count-down target as wall-clock epoch time.
        val chronometerBase = n.`when`
        val capturedAt = System.currentTimeMillis()
        val secondaryInfo = extras.getCharSequence("android.ongoingActivityNoti.secondaryInfo")?.toString().orEmpty()
        val chronometerCountdownAvailable = showChronometer && countDown && chronometerBase > 0L
        val remainingAtCapture = if (chronometerCountdownAvailable) {
            TimerStateLogic.chronometerRemainingMs(chronometerBase, capturedAt)
        } else {
            TimerStateLogic.parseRemainingDurationMs(secondaryInfo)
        }
        val remainingSource = when {
            chronometerCountdownAvailable -> "notification_chronometer"
            remainingAtCapture >= 0L -> "samsung_secondary_info"
            else -> "unavailable"
        }
        // Samsung offers either Pause (timer running) or Resume (timer paused).
        val timerRunning = TimerStateLogic.runningStateFromActionLabels(actionLabels)
        val timerStatus = when (timerRunning) {
            true -> "running"
            false -> "paused"
            null -> "unknown"
        }
        val extraKeys = JSONArray().apply { extras.keySet().sorted().forEach { put(it) } }
        val extraValues = bundleToJson(extras)
        val customBundle = extras.get("customDisplayBundle") as? Bundle
        val data = JSONObject().apply {
            put("source", "phone")
            put("package", sbn.packageName)
            put("status", timerStatus)
            put("timerChronometerRunning", timerRunning ?: JSONObject.NULL)
            put("runningStateSource", if (timerRunning == null) "unavailable" else "notification_action_labels")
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
            put("capturedAtEpochMs", capturedAt)
            put("progress", extras.getInt(Notification.EXTRA_PROGRESS, -1))
            put("progressMax", extras.getInt(Notification.EXTRA_PROGRESS_MAX, -1))
            put("progressIndeterminate", extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false))
            put("actions", actionLabels.joinToString(" | "))
            put("extraKeys", extraKeys)
            put("extraValues", extraValues)
            put("customDisplayBundle", customBundle?.let { bundleToJson(it) } ?: JSONObject())
            put("postedAt", System.currentTimeMillis())
        }.toString()
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit().putString("local_state", data).apply()
        verifyPendingCommandState(data)
        val compact = compactTimerStateForTransport(data)
        val view = TimerMirror.evaluate(runCatching { JSONObject(compact) }.getOrNull(), capturedAt)
        if (TimerMirror.needsUpdate(lastSentView, view)) {
            lastSentView = view
            sendToWatch(SyncProtocol.PATH_TIMER_STATE, compact)
        }
        val captureSummary = "ID=${sbn.id}; Aktionen=${actionLabels.joinToString("|").ifBlank { "keine" }}; " +
            "Status=$timerStatus; Restzeitquelle=$remainingSource"
        if (captureSummary != lastCaptureSummary) {
            lastCaptureSummary = captureSummary
            recordEvent("Timer-Benachrichtigung erfasst: $captureSummary")
        }
        Log.d(tag, "Samsung Timer notification captured: $captureSummary")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        val remaining = activeTimerNotifications().filter { it.key != sbn.key }
        if (remaining.isNotEmpty()) {
            if (isTimerNotification(sbn)) remaining.maxByOrNull { it.postTime }?.let { onNotificationPosted(it) }
            return
        }
        publishNoTimer("Timer-Benachrichtigung entfernt: Paket=${sbn.packageName}, ID=${sbn.id}, Key=${sbn.key}")
    }

    private fun activeTimerNotifications(): List<StatusBarNotification> =
        runCatching { activeNotifications.orEmpty().filter { isTimerNotification(it) } }.getOrDefault(emptyList())

    /** No timer notification is left on the phone: remove the watch mirror (once). */
    private fun publishNoTimer(reason: String) {
        if (lastSentView?.kind == TimerMirror.Kind.GONE) return
        lastSentView = TimerMirror.View(TimerMirror.Kind.GONE)
        recordEvent(reason)
        actions.clear()
        actionsUpdatedAtEpochMs = 0L
        lastCaptureSummary = ""
        if (pendingVerifiedCommand == "cancel") {
            completePendingCommandVerification(
                "state_changed",
                "Samsung-Timer-Benachrichtigung wurde nach Abbrechen entfernt",
                "notification_removed"
            )
        }
        val stopped = JSONObject()
            .put("source", "phone")
            .put("status", "notification_removed")
            .put("postedAt", System.currentTimeMillis())
            .toString()
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit().putString("local_state", stopped).apply()
        sendToWatch(SyncProtocol.PATH_TIMER_STATE, stopped)
    }


    private fun commandResult(
        command: String,
        status: String,
        action: String = "",
        detail: String
    ): JSONObject = JSONObject()
        .put("command", command)
        .put("status", status)
        .put("action", action)
        .put("method", if (action.isBlank()) "" else "notification_action")
        .put("actionFound", action.isNotBlank())
        .put("pendingIntentSent", status == "pending_intent_sent")
        .put("detail", detail)
        .put("time", System.currentTimeMillis())

    private fun sendCommandReply(nodeId: String, path: String, payload: String) {
        if (nodeId.isBlank()) return
        Wearable.getMessageClient(this)
            .sendMessage(nodeId, path, payload.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                recordEvent("Steuerungsrückmeldung konnte nicht übertragen werden: ${error.javaClass.simpleName}")
                Log.e(tag, "Could not send command response to wearable", error)
            }
    }

    private fun currentTimerRunningState(): Boolean? {
        val raw = getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).getString("local_state", null)
            ?: return null
        return timerRunningState(raw)
    }

    private fun timerRunningState(raw: String): Boolean? {
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (json.optString("status") == "notification_removed") return false
        return TimerStateLogic.runningStateFromActionLabels(
            TimerStateLogic.splitActionLabels(json.optString("actions"))
        )
    }

    private fun armPendingCommandVerification(command: String, baseline: Boolean?, nodeId: String) {
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingVerifiedCommand = command
        pendingCommandBaselineRunning = baseline
        pendingCommandNodeId = nodeId
        val timeout = Runnable {
            if (pendingVerifiedCommand == command) {
                val status = if (pendingCommandBaselineRunning == null) {
                    "verification_unavailable"
                } else {
                    "no_state_change_observed"
                }
                completePendingCommandVerification(
                    status,
                    "Innerhalb von 5 Sekunden wurde keine eindeutige Änderung der Benachrichtigungs-Aktionen erkannt. Das beweist nicht, dass Samsung den Klick ignoriert hat.",
                    if (pendingCommandBaselineRunning == null) "unavailable" else "notification_action_labels"
                )
            }
        }
        pendingCommandTimeout = timeout
        commandVerificationHandler.postDelayed(timeout, 5_000L)
    }

    private fun verifyPendingCommandState(raw: String) {
        val command = pendingVerifiedCommand
        if (command.isBlank()) return
        val baseline = pendingCommandBaselineRunning ?: return
        val current = timerRunningState(raw) ?: return
        val confirmed = when (command) {
            "pause" -> baseline && !current
            "resume" -> !baseline && current
            else -> false
        }
        if (confirmed) {
            completePendingCommandVerification(
                "state_changed",
                "Die verfügbaren Samsung-Benachrichtigungsaktionen zeigen jetzt einen anderen Zustand: $baseline → $current",
                "notification_action_labels"
            )
        }
    }

    private fun completePendingCommandVerification(
        status: String,
        detail: String,
        verificationSource: String = "notification_action_labels"
    ) {
        val command = pendingVerifiedCommand
        if (command.isBlank()) return
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingCommandTimeout = null
        pendingVerifiedCommand = ""
        val payload = JSONObject()
            .put("command", command)
            .put("status", status)
            .put("verificationSource", verificationSource)
            .put("detail", detail)
            .put("time", System.currentTimeMillis())
            .toString()
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
            .putString("last_watch_to_phone_command_state_result", payload)
            .apply()
        recordAction("Handy-Timerzustand nach Watch-Befehl: $command – $status", command, status, detail)
        sendCommandReply(pendingCommandNodeId, SyncProtocol.PATH_TIMER_COMMAND_STATE, payload)
        pendingCommandNodeId = ""
        pendingCommandBaselineRunning = null
    }

    private fun compactTimerStateForTransport(raw: String): String {
        val source = runCatching { JSONObject(raw) }.getOrElse { return raw.take(60 * 1024) }
        val allowedKeys = listOf(
            "source", "status", "timerChronometerRunning", "runningStateSource",
            "package", "notificationId", "notificationTag", "notificationKey",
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
                val nodeIds = nodes.map { it.id }.sorted().joinToString(",")
                if (nodeIds != lastReportedWatchNodeIds) {
                    lastReportedWatchNodeIds = nodeIds
                    recordEvent(
                        if (nodes.isEmpty()) "Keine verbundene Watch gefunden; Übertragung nicht möglich"
                        else "Watch verbunden: " + nodes.joinToString { "${it.displayName} (${it.id})" }
                    )
                }
                if (nodes.isNotEmpty()) {
                    // Successful transfers are not logged; they would flood the diagnostic buffer.
                    nodes.forEach { node ->
                        Wearable.getMessageClient(this)
                            .sendMessage(node.id, path, payload.toByteArray(Charsets.UTF_8))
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

    private fun isTimerPackage(name: String) = name in SyncProtocol.TIMER_PACKAGES

    private fun isTimerNotification(sbn: StatusBarNotification): Boolean {
        if (!isTimerPackage(sbn.packageName)) return false
        val n = sbn.notification ?: return false
        if (TimerStateLogic.isEmptyGroupSummary(
                isGroupSummary = (n.flags and Notification.FLAG_GROUP_SUMMARY) != 0,
                actionCount = n.actions?.size ?: 0
            )
        ) return false
        val extras = n.extras ?: return false
        val countdown = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) &&
            extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false) && n.`when` > 0L
        val secondaryInfo = extras.getCharSequence("android.ongoingActivityNoti.secondaryInfo")?.toString().orEmpty()
        return TimerStateLogic.carriesTimerState(
            actionLabels = n.actions?.mapNotNull { it.title?.toString() }.orEmpty(),
            countdownChronometer = countdown,
            readableRemainingMs = TimerStateLogic.parseRemainingDurationMs(secondaryInfo),
        )
    }
    private fun matches(command: String, label: String): Boolean =
        TimerStateLogic.matchesCommand(command, label)
}
