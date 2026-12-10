package de.timersync.wear

import android.app.Notification
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ComponentInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.Chronometer
import android.widget.FrameLayout
import android.widget.RemoteViews
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject

class TimerNotificationListener : NotificationListenerService() {
    private val tag = "TimerSyncWear"
    private val actions = mutableMapOf<String, PendingIntent>()
    private var actionsUpdatedAtEpochMs = 0L
    private val commandVerificationHandler = Handler(Looper.getMainLooper())
    private var pendingVerifiedCommand = ""
    private var pendingCommandBaselineRunning: Boolean? = null
    private var pendingCommandNodeId = ""
    private var pendingCommandTimeout: Runnable? = null
    private var messageListener: MessageClient.OnMessageReceivedListener? = null

    override fun onCreate() {
        super.onCreate()
        recordEvent("Listener-Service erstellt")
        DiagnosticLog.advertiseCapability(this, "watch")
        sendWatchDiagnostic()
        val listener = MessageClient.OnMessageReceivedListener listener@{ message ->
            when (message.path) {
                "/timer/command" -> {
                    val command = String(message.data, Charsets.UTF_8).trim().lowercase()
                    recordAction("Handy-Befehl empfangen: $command", command, "received")
                    val baselineRunning = runCatching {
                        val state = JSONObject(
                            getSharedPreferences("sync", Context.MODE_PRIVATE)
                                .getString("local_state", "{}") ?: "{}"
                        )
                        if (state.has("timerChronometerRunning")) {
                            state.optBoolean("timerChronometerRunning")
                        } else null
                    }.getOrNull()
                    val staleActions = actions.isNotEmpty() &&
                        System.currentTimeMillis() - actionsUpdatedAtEpochMs > 10 * 60 * 1000L
                    if (staleActions) {
                        actions.clear()
                        actionsUpdatedAtEpochMs = 0L
                    }
                    val match = actions.entries.firstOrNull { (label, _) -> matches(command, label) }
                    var deferredControl = false
                    val accessibilityFallback = if (
                        match == null && command in setOf("pause", "resume", "cancel")
                    ) {
                        val immediate = SamsungTimerAccessibilityService.performTimerControl(command)
                        if (immediate.optString("status") == "accessibility_window_unavailable") {
                            val timerContentIntent = runCatching {
                                activeNotifications.orEmpty()
                                    .filter { it.packageName == "com.samsung.android.watch.timer" }
                                    .maxByOrNull { it.postTime }
                                    ?.notification
                                    ?.contentIntent
                            }.getOrNull()
                            deferredControl = SamsungTimerAccessibilityService.performTimerControlAfterOpening(
                                command, timerContentIntent
                            ) { openedResult ->
                                finishPhoneTimerCommand(
                                    command, openedResult, baselineRunning, message.sourceNodeId
                                )
                            }
                        }
                        if (deferredControl) null else immediate
                    } else {
                        null
                    }
                    if (deferredControl) {
                        recordAction(
                            "Samsung-Timer wird für Fernsteuerung geöffnet",
                            command, "timer_launch_requested",
                            "Kein aktives Timer-Fenster; verwende notification contentIntent oder direkten Paket-Launcher."
                        )
                        sendWatchDiagnostic()
                    } else {
                    val result = when {
                        command !in setOf("pause", "resume", "cancel") ->
                            JSONObject()
                                .put("command", command)
                                .put("status", "invalid_command")
                                .put("detail", "Unbekannter Steuerbefehl")
                        match == null && accessibilityFallback != null ->
                            accessibilityFallback
                        match == null ->
                            JSONObject()
                                .put("command", command)
                                .put("status", if (staleActions) "stale_action" else "no_action")
                                .put(
                                    "detail",
                                    "Keine passende Notification-Action und kein Accessibility-Ergebnis verfügbar. " +
                                        "Accessibility-Beobachter aktiv=${isAccessibilityObserverEnabled()}."
                                )
                        else -> {
                            val actionMethod = if (match.key.startsWith("RemoteViews")) {
                                "remote_views_pending_intent"
                            } else {
                                "notification_action"
                            }
                            recordAction(
                                "Passende Samsung-Aktion gefunden: ${match.key}",
                                command, "action_found", "Methode=$actionMethod"
                            )
                            runCatching {
                                match.value.send()
                                actions.clear()
                                actionsUpdatedAtEpochMs = 0L
                                JSONObject()
                                    .put("command", command)
                                    .put("status", "pending_intent_sent")
                                    .put("action", match.key)
                                    .put("method", actionMethod)
                                    .put("actionFound", true)
                                    .put("pendingIntentSent", true)
                                    .put("detail", "PendingIntent.send ohne Exception; tatsächliche Timer-Statusänderung noch nicht bestätigt")
                            }.getOrElse { error ->
                                JSONObject()
                                    .put("command", command)
                                    .put("status", "error")
                                    .put("action", match.key)
                                    .put("method", actionMethod)
                                    .put("actionFound", true)
                                    .put("pendingIntentSent", false)
                                    .put("detail", "${error.javaClass.simpleName}: ${error.message ?: "keine Fehlermeldung"}")
                            }
                        }
                    }
                    finishPhoneTimerCommand(command, result, baselineRunning, message.sourceNodeId)
                    }
                }
                "/timer/state" -> {
                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                        .putString("remote_state", String(message.data, Charsets.UTF_8)).apply()
                    recordEvent("Handy-Timer-Daten empfangen")
                    sendWatchDiagnostic()
                }
                "/timer/command/result" -> {
                    val rawResult = String(message.data, Charsets.UTF_8)
                    val result = runCatching { JSONObject(rawResult) }.getOrNull()
                    val command = result?.optString("command").orEmpty()
                    val status = result?.optString("status").orEmpty()
                    val detail = result?.optString("detail").orEmpty()
                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                        .putString("last_watch_to_phone_command_result", rawResult)
                        .apply()
                    recordAction(
                        "Handy-Steuerung: Befehl=${command.ifBlank { "unbekannt" }}, Ergebnis=${status.ifBlank { "unbekannt" }}",
                        command, status, detail
                    )
                    sendWatchDiagnostic()
                }
                "/timer/command/state" -> {
                    val rawResult = String(message.data, Charsets.UTF_8)
                    val result = runCatching { JSONObject(rawResult) }.getOrNull()
                    val command = result?.optString("command").orEmpty()
                    val status = result?.optString("status").orEmpty()
                    val detail = result?.optString("detail").orEmpty()
                    getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                        .putString("last_watch_to_phone_command_state_result", rawResult)
                        .apply()
                    recordAction(
                        "Handy-Timerzustand nach Watch-Befehl: ${command.ifBlank { "unbekannt" }} – ${status.ifBlank { "unbekannt" }}",
                        command, status, detail
                    )
                    sendWatchDiagnostic()
                }
            }
        }
        messageListener = listener
        Wearable.getMessageClient(this).addListener(listener)
        resendPendingFinalReport()
    }

    private fun finishPhoneTimerCommand(
        command: String,
        resultObject: JSONObject,
        baselineRunning: Boolean?,
        sourceNodeId: String
    ) {
        val result = JSONObject(resultObject.toString())
            .put("time", System.currentTimeMillis())
            .toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
            .putString("last_phone_command_result", result)
            .apply()
        val parsedResult = JSONObject(result)
        if (parsedResult.optString("status") in setOf(
                "pending_intent_sent",
                "accessibility_click_performed"
            )) {
            armCommandVerification(command, baselineRunning, sourceNodeId)
        }
        val status = parsedResult.optString("status")
        recordAction(
            "Handy-Steuerung: Befehl=$command, Ergebnis=$status",
            command, status, parsedResult.optString("detail")
        )
        Wearable.getMessageClient(this)
            .sendMessage(sourceNodeId, "/timer/command/result", result.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                Log.e(tag, "Could not return timer command result to phone", error)
            }
        Log.i(tag, "Timer command result: $result")
        sendWatchDiagnostic()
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
        val active = activeNotifications.orEmpty().filter { isTimerPackage(it.packageName) }
        recordEvent("Benachrichtigungszugriff verbunden; aktive Timer-Benachrichtigungen: ${active.size}")
        // Re-read notifications that are already active when the listener reconnects.
        active.forEach { onNotificationPosted(it) }
        sendWatchDiagnostic()
        resendPendingFinalReport()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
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
        val extras = n.extras
        val customDisplay = extras.get("customDisplayBundle") as? Bundle
        val nowBarData = customDisplay?.get("nowBarData") as? Bundle
        val accessibilitySnapshot = getSharedPreferences("sync", Context.MODE_PRIVATE)
            .getString("accessibility_last_snapshot", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val accessibilityTimerUi = accessibilitySnapshot?.optJSONObject("timerUi")
        val accessibilityCapturedAt = accessibilityTimerUi?.optLong("capturedAtEpochMs", 0L) ?: 0L
        val accessibilityAgeMs = System.currentTimeMillis() - accessibilityCapturedAt
        val accessibilityStateKnown = accessibilityTimerUi != null &&
            accessibilityTimerUi.has("timerChronometerRunning") &&
            !accessibilityTimerUi.isNull("timerChronometerRunning")
        val useFreshAccessibilityState = accessibilityStateKnown &&
            accessibilityTimerUi!!.optLong("remainingAtCaptureMs", -1L) >= 0L &&
            accessibilityAgeMs in 0L..5_000L
        val timerDisplayText = nowBarData?.get("cardContents")?.toString()?.trim().orEmpty()
            .ifBlank { if (useFreshAccessibilityState) accessibilityTimerUi?.optString("timerName").orEmpty() else "" }
        val timerChronometerRunning = if (useFreshAccessibilityState) {
            accessibilityTimerUi!!.optBoolean("timerChronometerRunning")
        } else {
            nowBarData?.getBoolean("cardChronometerIsRunning", false) ?: false
        }
        val cardChronometerRemoteViews = nowBarData?.get("cardChronometerRemoteView") as? RemoteViews
        val expandChronometerRemoteViews = nowBarData?.get("expandChronometerRemoteView") as? RemoteViews
        val timerChronometerViewAvailable = cardChronometerRemoteViews != null
        val timerExpandChronometerViewAvailable = expandChronometerRemoteViews != null
        val timerExpandChronometerPosition = nowBarData?.getInt("expandChronometerPosition", -1) ?: -1
        val timerType = nowBarData?.getInt("type", -1) ?: -1
        val timerChronometerBaseElapsedRealtime = findChronometerBase(
            cardChronometerRemoteViews ?: expandChronometerRemoteViews
        )
        val remoteViewActionCandidates = JSONArray()
        addRemoteViewActions(cardChronometerRemoteViews, "card", newActions, actionLabels, remoteViewActionCandidates)
        addRemoteViewActions(expandChronometerRemoteViews, "expand", newActions, actionLabels, remoteViewActionCandidates)
        if (newActions.isNotEmpty()) {
            actions.clear()
            actions.putAll(newActions)
            actionsUpdatedAtEpochMs = System.currentTimeMillis()
        } else if (System.currentTimeMillis() - actionsUpdatedAtEpochMs > 10 * 60 * 1000L) {
            actions.clear()
        }
        val capturedAtEpochMs = if (useFreshAccessibilityState) {
            accessibilityCapturedAt
        } else {
            System.currentTimeMillis()
        }
        val remainingAtCaptureMs = if (useFreshAccessibilityState) {
            accessibilityTimerUi!!.optLong("remainingAtCaptureMs", -1L)
        } else if (
            timerChronometerRunning &&
            timerChronometerBaseElapsedRealtime > SystemClock.elapsedRealtime()
        ) {
            timerChronometerBaseElapsedRealtime - SystemClock.elapsedRealtime()
        } else {
            -1L
        }
        val remainingSource = when {
            useFreshAccessibilityState -> "accessibility_running_timer_layout"
            remainingAtCaptureMs >= 0L -> "samsung_remoteviews_chronometer"
            else -> "unavailable"
        }
        val timerStatus = when {
            useFreshAccessibilityState && accessibilityTimerUi?.optString("timerStatus") == "finished" -> "finished"
            useFreshAccessibilityState && !timerChronometerRunning -> "paused"
            timerChronometerRunning -> "running"
            else -> "unknown"
        }
        val extraKeys = JSONArray().apply { extras.keySet().sorted().forEach { put(it) } }
        val extraValues = JSONObject()
        extras.keySet().sorted().forEach { key ->
            val value = extras.get(key)
            when (value) {
                null -> Unit
                is Bundle -> extraValues.put(key, bundleToJson(value))
                is CharSequence, is String, is Number, is Boolean -> extraValues.put(key, value.toString())
                else -> extraValues.put(key, value.javaClass.simpleName)
            }
        }
        val data = JSONObject().apply {
            put("source", "watch")
            put("package", sbn.packageName)
            put("title", extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            put("text", extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty())
            put("bigText", extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty())
            put("subText", extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty())
            put("infoText", extras.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString().orEmpty())
            put("summaryText", extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString().orEmpty())
            put("secondaryInfo", extras.getCharSequence("android.ongoingActivityNoti.secondaryInfo")?.toString().orEmpty())
            put("timerDisplayText", timerDisplayText)
            put("timerStatus", timerStatus)
            put("timerChronometerRunning", timerChronometerRunning)
            put("timerChronometerViewAvailable", timerChronometerViewAvailable)
            put("timerExpandChronometerViewAvailable", timerExpandChronometerViewAvailable)
            put("timerExpandChronometerPosition", timerExpandChronometerPosition)
            put("timerType", timerType)
            put("timerChronometerBaseElapsedRealtime", timerChronometerBaseElapsedRealtime)
            put("cardRemoteViewActionDump", remoteViewsActionDump(cardChronometerRemoteViews))
            put("expandRemoteViewActionDump", remoteViewsActionDump(expandChronometerRemoteViews))
            put("remoteViewActionCandidates", remoteViewActionCandidates)
            put("notificationContentIntent", n.contentIntent?.let {
                JSONObject()
                    .put("creatorPackage", it.creatorPackage)
                    .put("creatorUid", it.creatorUid)
            } ?: JSONObject.NULL)
            put("remainingAtCaptureMs", remainingAtCaptureMs)
            put("capturedAtEpochMs", capturedAtEpochMs)
            put("remainingSource", remainingSource)
            put("ticker", n.tickerText?.toString().orEmpty())
            put("when", n.`when`)
            put("postTime", sbn.postTime)
            put("id", sbn.id)
            put("tag", sbn.tag ?: "")
            put("key", sbn.key)
            put("category", n.category ?: "")
            put("flags", n.flags)
            put("ongoing", (n.flags and Notification.FLAG_ONGOING_EVENT) != 0)
            put("usesChronometer", extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            put("chronometerCountDown", extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false))
            put("chronometerBase", n.`when`)
            put("progress", extras.getInt(Notification.EXTRA_PROGRESS, -1))
            put("progressMax", extras.getInt(Notification.EXTRA_PROGRESS_MAX, -1))
            put("progressIndeterminate", extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false))
            put("actions", actionLabels.joinToString(" | "))
            put("extraKeys", extraKeys)
            put("extraValues", extraValues)
            put("customDisplayBundle", extras.get("customDisplayBundle")?.let {
                if (it is Bundle) bundleToJson(it) else JSONObject().put("valueType", it.javaClass.simpleName)
            } ?: JSONObject())
            put("postedAt", System.currentTimeMillis())
        }.toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", data).apply()
        verifyPendingCommandState(timerChronometerRunning)
        recordEvent(
            "Timer-Benachrichtigung erfasst; Aktionen=${actionLabels.joinToString("|").ifBlank { "keine" }}; " +
                "Status=$timerStatus; Restzeitquelle=$remainingSource" +
                (if (useFreshAccessibilityState) "; Accessibility-Status bevorzugt" else "")
        )
        sendToPhone("/timer/state", compactTimerStateForTransport(data))
        sendWatchDiagnostic()
        Log.i(tag, "Samsung Timer notification captured: $data")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        val remaining = activeNotifications.orEmpty()
            .filter { it.key != sbn.key && isTimerPackage(it.packageName) }
        if (remaining.isNotEmpty()) {
            remaining.maxByOrNull { it.postTime }?.let { onNotificationPosted(it) }
            return
        }
        actions.clear()
        actionsUpdatedAtEpochMs = 0L
        if (pendingVerifiedCommand == "cancel") {
            completeCommandVerification(
                "state_changed",
                "Samsung-Timer-Benachrichtigung wurde nach Abbrechen entfernt"
            )
        }
        val stopped = JSONObject()
            .put("source", "watch")
            .put("status", "notification_removed")
            .put("package", sbn.packageName)
            .put("id", sbn.id)
            .put("key", sbn.key)
            .put("postedAt", System.currentTimeMillis())
            .toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", stopped).apply()
        recordEvent("Timer-Benachrichtigung entfernt: Paket=${sbn.packageName}, ID=${sbn.id}")
        sendToPhone("/timer/state", stopped)
        sendWatchDiagnostic()
    }

    private fun armCommandVerification(command: String, baselineRunning: Boolean?, nodeId: String) {
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingVerifiedCommand = command
        pendingCommandBaselineRunning = baselineRunning
        pendingCommandNodeId = nodeId
        val timeout = Runnable {
            if (pendingVerifiedCommand == command) {
                completeCommandVerification(
                    "no_state_change_observed",
                    "Innerhalb von 4 Sekunden wurde keine eindeutige Timer-Statusänderung erkannt; das beweist nicht, dass Samsung den Klick ignoriert hat"
                )
            }
        }
        pendingCommandTimeout = timeout
        commandVerificationHandler.postDelayed(timeout, 4_000L)
    }

    private fun verifyPendingCommandState(running: Boolean) {
        val command = pendingVerifiedCommand
        val baseline = pendingCommandBaselineRunning ?: return
        val confirmed = when (command) {
            "pause" -> baseline && !running
            "resume" -> !baseline && running
            else -> false
        }
        if (confirmed) {
            completeCommandVerification(
                "state_changed",
                "Samsung-Chronometer-Status wechselte von $baseline zu $running"
            )
        }
    }

    private fun completeCommandVerification(result: String, detail: String) {
        val command = pendingVerifiedCommand
        if (command.isBlank()) return
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingCommandTimeout = null
        pendingVerifiedCommand = ""
        val payload = JSONObject()
            .put("command", command)
            .put("status", result)
            .put("verificationSource", if (result == "state_changed") "samsung_notification_chronometer" else "unavailable")
            .put("detail", detail)
            .put("time", System.currentTimeMillis())
            .toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
            .putString("last_phone_command_state_result", payload)
            .commit()
        recordAction(
            "Timer-Zustandsprüfung: $command – $result",
            command,
            result,
            detail
        )
        if (pendingCommandNodeId.isNotBlank()) {
            Wearable.getMessageClient(this).sendMessage(
                pendingCommandNodeId,
                "/timer/command/state",
                payload.toByteArray(Charsets.UTF_8)
            ).addOnFailureListener { error ->
                recordEvent("Timer-Zustandsbestätigung konnte nicht ans Handy übertragen werden: ${error.javaClass.simpleName}")
            }
        } else {
            sendToPhone("/timer/command/state", payload)
        }
        pendingCommandNodeId = ""
        pendingCommandBaselineRunning = null
    }

    /**
     * Extract only Samsung RemoteViews click PendingIntents whose associated
     * view text, content description or resource name identifies a known
     * timer operation. Unknown controls are logged but never invoked.
     */
    private fun addRemoteViewActions(
        remoteViews: RemoteViews?,
        containerName: String,
        target: MutableMap<String, PendingIntent>,
        labels: MutableList<String>,
        diagnostic: JSONArray
    ) {
        if (remoteViews == null) return
        val root = runCatching { remoteViews.apply(this, FrameLayout(this)) }.getOrNull()
        if (root == null) {
            diagnostic.put(JSONObject().put("container", containerName).put("error", "RemoteViews inflate failed"))
            return
        }

        val rawActions = runCatching {
            val field = RemoteViews::class.java.getDeclaredField("mActions").apply { isAccessible = true }
            field.get(remoteViews) as? List<*> ?: emptyList<Any>()
        }.getOrElse { error ->
            diagnostic.put(
                JSONObject()
                    .put("container", containerName)
                    .put("reflectionError", error.javaClass.simpleName + ": " + (error.message ?: ""))
            )
            return
        }

        rawActions.forEach { actionObject ->
            if (actionObject == null) return@forEach
            var pendingIntent: PendingIntent? = findEmbeddedPendingIntent(actionObject, 3, mutableSetOf())
            var viewId = -1
            var currentClass: Class<*>? = actionObject.javaClass
            while (currentClass != null && currentClass != Any::class.java) {
                currentClass.declaredFields.forEach { field ->
                    runCatching {
                        field.isAccessible = true
                        val value = field.get(actionObject)
                        when {
                            value is PendingIntent -> pendingIntent = value
                            value is Number && field.name.contains("view", true) &&
                                field.name.contains("id", true) -> viewId = value.toInt()
                        }
                    }
                }
                currentClass = currentClass.superclass
            }
            if (pendingIntent == null) return@forEach

            val targetView = if (viewId > 0) runCatching { root.findViewById<View>(viewId) }.getOrNull() else null
            val viewText = collectViewText(targetView)
            val resourceName = if (viewId > 0) {
                runCatching { resources.getResourceEntryName(viewId) }.getOrDefault("")
            } else ""
            val clues = listOf(viewText, resourceName)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" ")
            val operation = when {
                matches("pause", clues) -> "pause"
                matches("resume", clues) -> "resume"
                matches("cancel", clues) -> "cancel"
                else -> ""
            }

            val item = JSONObject()
                .put("container", containerName)
                .put("actionClass", actionObject.javaClass.name)
                .put("viewId", viewId)
                .put("resourceName", resourceName)
                .put("viewText", viewText)
                .put("detectedOperation", operation)
                .put("creatorPackage", pendingIntent!!.creatorPackage)
                .put("creatorUid", pendingIntent!!.creatorUid)
                .put("usable", operation.isNotBlank())
            diagnostic.put(item)

            if (operation.isNotBlank()) {
                val label = "RemoteViews $containerName $operation ($resourceName)"
                target[label] = pendingIntent!!
                labels += label
                recordEvent("Samsung-RemoteViews-Steueraktion erkannt: $label")
            } else {
                recordEvent("Samsung-RemoteViews-PendingIntent gefunden, aber nicht sicher zuordenbar: viewId=$viewId, Text=$viewText, Ressource=$resourceName")
            }
        }
    }

    private fun findEmbeddedPendingIntent(
        value: Any?,
        depth: Int,
        visited: MutableSet<Any>
    ): PendingIntent? {
        if (value is PendingIntent) return value
        if (value == null || depth <= 0) return null
        val className = value.javaClass.name
        if (!className.startsWith("android.widget.RemoteViews")) return null
        if (!visited.add(value)) return null

        var currentClass: Class<*>? = value.javaClass
        while (currentClass != null && currentClass != Any::class.java) {
            for (field in currentClass.declaredFields) {
                if (java.lang.reflect.Modifier.isStatic(field.modifiers) || field.type.isPrimitive) continue
                val child = runCatching {
                    field.isAccessible = true
                    field.get(value)
                }.getOrNull()
                if (child is PendingIntent) return child
                val nested = findEmbeddedPendingIntent(child, depth - 1, visited)
                if (nested != null) return nested
            }
            currentClass = currentClass.superclass
        }
        return null
    }

    private fun collectViewText(view: View?): String {
        if (view == null) return ""
        val values = mutableListOf<String>()
        if (view.contentDescription?.isNotBlank() == true) {
            values += view.contentDescription.toString()
        }
        if (view is android.widget.TextView && view.text?.isNotBlank() == true) {
            values += view.text.toString()
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val childText = collectViewText(view.getChildAt(index))
                if (childText.isNotBlank()) values += childText
            }
        }
        return values.distinct().joinToString(" ").take(300)
    }

    private fun remoteViewsActionDump(remoteViews: RemoteViews?): JSONArray {
        if (remoteViews == null) return JSONArray()
        return runCatching {
            val actionsField = RemoteViews::class.java.getDeclaredField("mActions").apply {
                isAccessible = true
            }
            val actions = actionsField.get(remoteViews) as? List<*> ?: emptyList<Any>()
            JSONArray().apply {
                actions.forEach { action ->
                    if (action == null) return@forEach
                    val item = JSONObject().put("class", action.javaClass.name)
                    var currentClass: Class<*>? = action.javaClass
                    while (currentClass != null && currentClass != Any::class.java) {
                        currentClass.declaredFields.forEach { field ->
                            runCatching {
                                field.isAccessible = true
                                val value = field.get(action)
                                when (value) {
                                    null -> Unit
                                    is String, is Number, is Boolean -> item.put(field.name, value)
                                    is PendingIntent -> item.put(
                                        field.name,
                                        JSONObject()
                                            .put("creatorPackage", value.creatorPackage)
                                            .put("creatorUid", value.creatorUid)
                                    )
                                    else -> item.put(field.name + "Type", value.javaClass.name)
                                }
                            }.onFailure {
                                item.put(field.name + "ReadError", it.javaClass.simpleName)
                            }
                        }
                        currentClass = currentClass.superclass
                    }
                    put(item)
                }
            }
        }.getOrElse { error ->
            JSONArray().put(JSONObject().put("reflectionError", "${error.javaClass.simpleName}: ${error.message ?: ""}"))
        }
    }

    private fun findChronometerBase(remoteViews: RemoteViews?): Long {
        if (remoteViews == null) return -1L
        return runCatching {
            val root = remoteViews.apply(this, FrameLayout(this))
            findChronometerBase(root)
        }.onFailure { error ->
            Log.w(tag, "Samsung Timer RemoteViews could not be rendered", error)
        }.getOrDefault(-1L)
    }

    private fun findChronometerBase(view: View): Long {
        if (view is Chronometer) {
            val base = view.base
            view.stop()
            return base
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val base = findChronometerBase(view.getChildAt(index))
                if (base > 0L) return base
            }
        }
        return -1L
    }

    private fun recordEvent(message: String) {
        DiagnosticLog.record(this, "watch", message)
    }

    private fun recordAction(message: String, action: String, result: String, detail: String = "") {
        DiagnosticLog.record(
            this, "watch", message,
            type = "timer_control", action = action, result = result, detail = detail
        )
    }


    private fun sendFinalReport(rawReport: String, targetNodeId: String? = null) {
        val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
        val report = fitFinalReport(rawReport)
        val reportSessionId = runCatching { JSONObject(report).optString("sessionId") }.getOrDefault("")
        if (reportSessionId.isBlank()) return
        val sameCachedReport = prefs.getString("diagnostic_final_report", null) == report
        val alreadyAcknowledged = sameCachedReport &&
            prefs.getBoolean("diagnostic_final_acknowledged", false)
        val editor = prefs.edit().putString("diagnostic_final_report", report)
        if (!sameCachedReport) editor.putBoolean("diagnostic_final_acknowledged", false)
        editor.commit()
        if (alreadyAcknowledged) {
            recordEvent("Watch-Abschlussbericht ist für diese Sitzung bereits bestätigt; kein erneuter Versand nötig")
            return
        }
        val payload = report.toByteArray(Charsets.UTF_8)
        if (payload.size > 70 * 1024) {
            recordEvent("Watch-Abschlussbericht überschreitet das sichere Übertragungslimit; Versand abgebrochen")
            return
        }
        sendToNode(targetNodeId.orEmpty(), "/diagnostics/watch/final", report)
    }

    private fun sendToNode(nodeId: String, path: String, payload: String) {
        if (nodeId.isBlank()) {
            sendToPhone(path, payload)
            return
        }
        Wearable.getMessageClient(this)
            .sendMessage(nodeId, path, payload.toByteArray(Charsets.UTF_8))
            .addOnSuccessListener {
                recordEvent("Diagnosedaten übertragen: $path")
            }
            .addOnFailureListener { error ->
                recordEvent("Diagnosedaten-Übertragung fehlgeschlagen: $path – ${error.javaClass.simpleName}")
                Log.e(tag, "Failed sending $path to node $nodeId", error)
            }
    }

    private fun fitFinalReport(rawReport: String): String {
        val report = runCatching { JSONObject(rawReport) }.getOrElse { return rawReport }
        val originalEvents = report.optJSONArray("events") ?: JSONArray()
        val originalCount = originalEvents.length()
        var events = originalEvents
        while (report.toString().toByteArray(Charsets.UTF_8).size > 70 * 1024 && events.length() > 5) {
            val trimmed = JSONArray()
            for (index in events.length() / 4 until events.length()) {
                events.optJSONObject(index)?.let { trimmed.put(JSONObject(it.toString())) }
            }
            events = trimmed
            report.put("events", events)
        }
        if (events.length() < originalCount) {
            report.put("eventsTruncatedForTransfer", originalCount - events.length())
            report.put("eventsOriginalCount", originalCount)
        }
        if (report.toString().toByteArray(Charsets.UTF_8).size > 70 * 1024) {
            val timer = report.optJSONObject("localTimer")
            timer?.remove("cardRemoteViewActionDump")
            timer?.remove("expandRemoteViewActionDump")
            report.put("technicalPayloadReduced", true)
        }
        if (report.toString().toByteArray(Charsets.UTF_8).size > 70 * 1024) {
            report.put("localTimer", JSONObject().put("omitted", "Technische Rohdaten wegen Größenlimit gekürzt"))
            report.put("technicalPayloadReduced", true)
        }
        return report.toString()
    }

    private fun resendPendingFinalReport() {
        val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
        val report = prefs.getString("diagnostic_final_report", null) ?: return
        if (!prefs.getBoolean("diagnostic_final_acknowledged", false)) {
            recordEvent(
                "Nicht bestätigter Watch-Abschlussbericht vorhanden; die Hintergrundübertragung sendet ihn " +
                    "in einzeln bestätigten Teilen"
            )
            // Do not send the legacy single-message report here. The dedicated
            // WearableConnectionListenerService owns chunk state and retries.
        }
    }

    private fun buildSessionReport(sessionId: String, events: JSONArray): JSONObject {
        val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
        val listenerEnabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        )?.contains(packageName) == true
        val active = runCatching {
            activeNotifications.orEmpty().filter { isTimerPackage(it.packageName) }
        }.getOrDefault(emptyList())
        val localTimer = prefs.getString("local_state", null)
        val timerSummary = localTimer?.let { rawTimer ->
            val timer = runCatching { JSONObject(rawTimer) }.getOrNull()
            if (timer == null) {
                JSONObject().put("raw", rawTimer.take(4000))
            } else {
                val keys = listOf(
                    "source", "package", "title", "text", "bigText", "secondaryInfo",
                    "timerDisplayText", "timerChronometerRunning",
                    "timerChronometerViewAvailable", "timerExpandChronometerViewAvailable",
                    "timerExpandChronometerPosition", "timerType",
                    "timerChronometerBaseElapsedRealtime", "remainingAtCaptureMs",
                    "remainingSource", "capturedAtEpochMs", "actions",
                    "remoteViewActionCandidates", "cardRemoteViewActionDump", "expandRemoteViewActionDump",
                    "notificationContentIntent", "extraKeys"
                )
                JSONObject().apply {
                    keys.forEach { key -> if (timer.has(key)) put(key, timer.opt(key)) }
                }
            }
        } ?: JSONObject.NULL

        return JSONObject()
            .put("sessionId", sessionId)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("appVersion", packageInfo.versionName ?: "unbekannt")
            .put("appVersionCode", versionCode)
            .put("notificationListenerAccess", listenerEnabled)
            .put("accessibilityObserverEnabled", isAccessibilityObserverEnabled())
            .put("accessibilityObserverSnapshot", prefs.getString("accessibility_last_snapshot", null)?.let { rawSnapshot ->
                runCatching { JSONObject(rawSnapshot) }
                    .getOrElse { JSONObject().put("raw", rawSnapshot.take(5000)) }
            } ?: JSONObject.NULL)
            .put("sessionStartedAt", prefs.getLong("diagnostic_session_started_at", 0L))
            .put("sessionStoppedAt", prefs.getLong("diagnostic_session_stopped_at", System.currentTimeMillis()))
            .put("activeTimerNotifications", JSONArray().apply {
                active.forEach { item ->
                    put(JSONObject()
                        .put("package", item.packageName)
                        .put("id", item.id)
                        .put("tag", item.tag ?: "")
                        .put("key", item.key))
                }
            })
            .put("samsungTimerPackage", inspectSamsungTimerPackage())
            .put("localTimer", timerSummary)
            .put("phoneTimer", prefs.getString("remote_state", null)?.let { rawState ->
                runCatching { JSONObject(rawState) }
                    .getOrElse { JSONObject().put("raw", rawState.take(4000)) }
            } ?: JSONObject.NULL)
            .put("lastPhoneCommandResult", prefs.getString("last_phone_command_result", null) ?: JSONObject.NULL)
            .put("lastPhoneCommandStateResult", prefs.getString("last_phone_command_state_result", null) ?: JSONObject.NULL)
            .put("lastWatchToPhoneCommandResult", prefs.getString("last_watch_to_phone_command_result", null) ?: JSONObject.NULL)
            .put("lastWatchToPhoneCommandStateResult", prefs.getString("last_watch_to_phone_command_state_result", null) ?: JSONObject.NULL)
            .put("events", events)
            .put("eventsDropped", if (DiagnosticLog.sessionId(this) == sessionId) DiagnosticLog.sessionDroppedCount(this) else 0)
            .put("createdAtEpochMs", System.currentTimeMillis())
    }

    private fun sendWatchDiagnostic() {
        runCatching {
            val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val versionCode = if (Build.VERSION.SDK_INT >= 28) {
                packageInfo.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                packageInfo.versionCode.toLong()
            }
            val listenerEnabled = Settings.Secure.getString(
                contentResolver,
                "enabled_notification_listeners"
            )?.contains(packageName) == true
            val active = runCatching {
                activeNotifications.orEmpty().filter { isTimerPackage(it.packageName) }
            }.getOrDefault(emptyList())
            val allRecentEvents = DiagnosticLog.recentEvents(this)
            val eventArray = JSONArray().apply {
                for (index in maxOf(0, allRecentEvents.length() - 50) until allRecentEvents.length()) {
                    allRecentEvents.optJSONObject(index)?.let { event ->
                        put(JSONObject()
                            .put("time", event.optLong("time"))
                            .put("elapsedRealtimeMs", event.optLong("elapsedRealtimeMs"))
                            .put("bootEpochMs", event.optLong("bootEpochMs"))
                            .put("device", event.optString("device"))
                            .put("event", event.optString("event"))
                            .put("type", event.optString("type"))
                            .put("action", event.optString("action"))
                            .put("result", event.optString("result"))
                            .put("detail", event.optString("detail").take(300)))
                    }
                }
            }
            val localState = prefs.getString("local_state", null)
            val remoteState = prefs.getString("remote_state", null)
            val report = JSONObject()
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                .put("appVersion", packageInfo.versionName ?: "unbekannt")
                .put("appVersionCode", versionCode)
                .put("notificationListenerAccess", listenerEnabled)
                .put("accessibilityObserverEnabled", isAccessibilityObserverEnabled())
                .put("accessibilityObserverSnapshot", prefs.getString("accessibility_last_snapshot", null)?.let { rawSnapshot ->
                    runCatching { JSONObject(rawSnapshot) }
                        .getOrElse { JSONObject().put("raw", rawSnapshot.take(5000)) }
                } ?: JSONObject.NULL)
                .put("activeTimerNotifications", JSONArray().apply {
                    active.forEach { item ->
                        put(JSONObject()
                            .put("package", item.packageName)
                            .put("id", item.id)
                            .put("tag", item.tag ?: "")
                            .put("key", item.key))
                    }
                })
                .put("samsungTimerPackage", inspectSamsungTimerPackage())
                .put("localTimer", compactTimerState(localState))
                .put("phoneTimer", compactTimerState(remoteState))
                .put("lastPhoneCommandResult", prefs.getString("last_phone_command_result", null) ?: JSONObject.NULL)
                .put("lastPhoneCommandStateResult", prefs.getString("last_phone_command_state_result", null) ?: JSONObject.NULL)
                .put("lastWatchToPhoneCommandResult", prefs.getString("last_watch_to_phone_command_result", null) ?: JSONObject.NULL)
                .put("lastWatchToPhoneCommandStateResult", prefs.getString("last_watch_to_phone_command_state_result", null) ?: JSONObject.NULL)
                .put("events", eventArray)
                .put("eventsDroppedInSession", DiagnosticLog.sessionDroppedCount(this))
                .put("eventsOmittedFromSnapshot", maxOf(0, allRecentEvents.length() - eventArray.length()))
                .put("createdAtEpochMs", System.currentTimeMillis())
            sendToPhone("/diagnostics/watch", report.toString())
        }.onFailure { error ->
            Log.e(tag, "Could not assemble watch diagnostics", error)
        }
    }

    /**
     * Read-only inspection of Samsung's installed Timer package. This does not
     * launch or invoke any component; it records only public PackageManager
     * metadata to identify a possible supported control entry point.
     */
    private fun isAccessibilityObserverEnabled(): Boolean {
        val enabledServices = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val expected = ComponentName(this, SamsungTimerAccessibilityService::class.java).flattenToString()
        return enabledServices.split(':').any { it.equals(expected, ignoreCase = true) }
    }

    private fun inspectSamsungTimerPackage(): JSONObject {
        val targetPackage = "com.samsung.android.watch.timer"
        val flags = PackageManager.GET_ACTIVITIES or
            PackageManager.GET_RECEIVERS or
            PackageManager.GET_SERVICES or
            PackageManager.GET_PROVIDERS
        val info = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(targetPackage, flags)
        } catch (error: Exception) {
            return JSONObject()
                .put("available", false)
                .put("package", targetPackage)
                .put("error", error.javaClass.simpleName + ": " + (error.message ?: ""))
        }

        fun componentList(items: Array<out ComponentInfo>?): JSONArray =
            JSONArray().apply {
                items.orEmpty().forEach { component ->
                    val permission = when (component) {
                        is ActivityInfo -> component.permission
                        is ServiceInfo -> component.permission
                        is ProviderInfo -> listOfNotNull(component.readPermission, component.writePermission)
                            .distinct().joinToString(",")
                        else -> ""
                    }
                    put(JSONObject()
                        .put("name", component.name ?: "")
                        .put("exported", component.exported)
                        .put("enabled", component.enabled)
                        .put("permission", permission ?: "")
                        .put("processName", component.processName ?: ""))
                }
            }

        val versionCode = if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return JSONObject()
            .put("available", true)
            .put("package", targetPackage)
            .put("versionName", info.versionName ?: "")
            .put("versionCode", versionCode)
            .put("requestedPermissions", JSONArray().apply {
                info.requestedPermissions.orEmpty().forEach { put(it) }
            })
            .put("activities", componentList(info.activities))
            .put("receivers", componentList(info.receivers))
            .put("services", componentList(info.services))
            .put("providers", componentList(info.providers))
    }

    private fun compactTimerStateForTransport(raw: String): String {
        return compactTimerState(raw).toString()
    }

    private fun compactTimerState(raw: String?): Any {
        if (raw.isNullOrBlank()) return JSONObject.NULL
        val source = runCatching { JSONObject(raw) }.getOrElse {
            return JSONObject().put("raw", raw.take(4000))
        }
        val allowedKeys = listOf(
            "source", "status", "package", "title", "text", "bigText", "subText", "infoText",
            "summaryText", "secondaryInfo", "timerDisplayText", "timerChronometerRunning",
            "timerChronometerViewAvailable", "timerExpandChronometerViewAvailable",
            "timerExpandChronometerPosition", "timerType", "timerChronometerBaseElapsedRealtime",
            "remainingAtCaptureMs", "capturedAtEpochMs", "remainingSource", "ticker", "when",
            "postTime", "id", "tag", "key", "category", "flags", "ongoing", "usesChronometer",
            "chronometerCountDown", "chronometerBase", "progress", "progressMax",
            "progressIndeterminate", "actions", "extraKeys", "remoteViewActionCandidates",
            "cardRemoteViewActionDump", "expandRemoteViewActionDump",
            "notificationContentIntent", "notificationFlags", "notificationCategory",
            "notificationChannelId", "notificationKey", "postedAt"
        )
        val compact = JSONObject().apply {
            allowedKeys.forEach { key -> if (source.has(key)) put(key, source.opt(key)) }
            put("transportReduced", true)
            put("transportOriginalBytes", raw.toByteArray(Charsets.UTF_8).size)
        }
        if (compact.toString().toByteArray(Charsets.UTF_8).size > 60 * 1024) {
            compact.remove("cardRemoteViewActionDump")
            compact.remove("expandRemoteViewActionDump")
            compact.put("transportActionDumpsOmitted", true)
        }
        if (compact.toString().toByteArray(Charsets.UTF_8).size > 60 * 1024) {
            compact.remove("remoteViewActionCandidates")
            compact.put("transportActionCandidatesOmitted", true)
        }
        return compact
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
                    is IntArray -> result.put(key, org.json.JSONArray(value.toList()))
                    is LongArray -> result.put(key, org.json.JSONArray(value.toList()))
                    is BooleanArray -> result.put(key, org.json.JSONArray(value.toList()))
                    is Array<*> -> result.put(key, org.json.JSONArray(value.map { it?.toString() }))
                    is Iterable<*> -> result.put(key, org.json.JSONArray(value.map { it?.toString() }))
                    else -> result.put(key, value.javaClass.name)
                }
            }
        }
        return result
    }

    private fun sendToPhone(path: String, payload: String) {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    Log.w(tag, "No connected phone node; cannot send " + path)
                } else {
                    nodes.forEach { node ->
                        Wearable.getMessageClient(this)
                            .sendMessage(node.id, path, payload.toByteArray(Charsets.UTF_8))
                            .addOnSuccessListener {
                                Log.i(tag, "Sent " + path + " to " + node.displayName)
                            }
                            .addOnFailureListener { error ->
                                Log.e(tag, "Failed sending " + path + " to " + node.displayName, error)
                            }
                    }
                }
            }
            .addOnFailureListener { error ->
                Log.e(tag, "Could not query connected phone nodes", error)
            }
    }

    private fun isTimerPackage(name: String) =
        name == "com.samsung.android.watch.timer" || name == "com.sec.android.app.clockpackage"

    private fun matches(command: String, label: String): Boolean = when (command.lowercase()) {
        "pause" -> label.contains("pause", true) || label.contains("paus", true)
        "resume" -> label.contains("resume", true) || label.contains("fortsetz", true) || label.contains("weiter", true)
        "cancel" -> label.contains("cancel", true) || label.contains("abbrech", true) || label.contains("stop", true)
        else -> false
    }
}
