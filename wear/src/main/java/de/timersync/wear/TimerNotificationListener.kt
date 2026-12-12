package de.timersync.wear

import de.timersync.common.BackgroundHealth
import de.timersync.common.SystemSettings
import de.timersync.common.DiagnosticLog
import de.timersync.common.TimerStateLogic
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerMirror
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
    companion object {
        @Volatile
        private var activeListener: TimerNotificationListener? = null

        /**
         * Lets the accessibility observer confirm a pending phone command. Samsung's
         * watch timer often does not repost its notification after Resume, so the
         * notification alone is not enough to see the state change.
         */
        /**
         * The Samsung timer app shows its start screen (presets). If Samsung has no
         * timer notification either, no timer is left: tell the phone, which may still
         * show one whose end or cancel was missed.
         */
        fun onTimerAppIdle() {
            val listener = activeListener ?: return
            listener.commandVerificationHandler.post { listener.clearIfNoTimer("Samsung-Timer-App zeigt die Vorlagen") }
        }

        /** Whether Samsung currently shows a timer notification on the watch (unknown: true). */
        fun hasTimerNotification(): Boolean {
            val listener = activeListener ?: return true
            return runCatching {
                listener.activeNotifications.orEmpty().any { listener.isTimerPackage(it.packageName) }
            }.getOrDefault(true)
        }

        fun onObservedRunningState(running: Boolean) {
            val listener = activeListener ?: return
            listener.commandVerificationHandler.post {
                listener.verifyPendingCommandState(running, "accessibility_timer_ui")
            }
        }
    }

    private val tag = "TimerSyncWear"
    private val actions = mutableMapOf<String, PendingIntent>()
    private var actionsUpdatedAtEpochMs = 0L
    private val commandVerificationHandler = Handler(Looper.getMainLooper())
    private var pendingVerifiedCommand = ""
    private var pendingCommandBaselineRunning: Boolean? = null
    private var pendingCommandNodeId = ""
    private var pendingCommandTimeout: Runnable? = null
    private var messageListener: MessageClient.OnMessageReceivedListener? = null

    // Samsung updates its timer notification frequently. These summaries make
    // sure a diagnostic event is only written when something relevant changed.
    private val remoteViewNotes = mutableListOf<String>()
    private var lastRemoteViewSummary = ""
    private var lastCaptureSummary = ""
    /** Last timer view sent to the phone; unchanged states are not sent again. */
    private var lastSentView: TimerMirror.View? = null

    /** Samsung notifications of a timer that ran out and rings; when all are gone, it was stopped. */
    private val ringKeys = mutableSetOf<String>()

    override fun onCreate() {
        super.onCreate()
        activeListener = this
        recordEvent("Listener-Service erstellt")
        DiagnosticLog.advertiseCapability(this, "watch")
        val listener = MessageClient.OnMessageReceivedListener listener@{ message ->
            when (message.path) {
                SyncProtocol.PATH_TIMER_COMMAND -> {
                    val command = String(message.data, Charsets.UTF_8).trim().lowercase()
                    recordAction("Handy-Befehl empfangen: $command", command, "received")
                    if (command == "dismiss") {
                        finishPhoneTimerCommand(command, dismissRingingTimer(), null, message.sourceNodeId)
                        return@listener
                    }
                    val baselineRunning = runCatching {
                        val state = JSONObject(
                            getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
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
                    // With the watch screen off, a command from the phone only took effect once
                    // the user raised the wrist: tapping the Samsung Timer app needs the screen
                    // on, and Samsung's own actions may wait for it too. Turn it on briefly.
                    if (command in TimerStateLogic.SUPPORTED_COMMANDS && ScreenWaker.wakeIfOff(this)) {
                        recordAction(
                            "Bildschirm für Handy-Befehl eingeschaltet", command, "screen_woken",
                            if (match != null) "Samsung-Aktion „${match.key}“" else "Bedienung über die Timer-App"
                        )
                    }
                    var deferredControl = false
                    val accessibilityFallback = if (
                        match == null && command in TimerStateLogic.SUPPORTED_COMMANDS
                    ) {
                        val immediate = SamsungTimerAccessibilityService.performTimerControl(command)
                        if (immediate.optString("status") == "accessibility_window_unavailable") {
                            val timerContentIntent = runCatching {
                                activeNotifications.orEmpty()
                                    .filter { it.packageName == SyncProtocol.WATCH_TIMER_PACKAGE }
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
                        val timerNotifications = runCatching {
                            activeNotifications.orEmpty().count { it.packageName == SyncProtocol.WATCH_TIMER_PACKAGE }
                        }.getOrDefault(-1)
                        recordAction(
                            "Samsung-Timer wird für Fernsteuerung geöffnet",
                            command, "timer_launch_requested",
                            "Kein aktives Timer-Fenster; verwende notification contentIntent oder direkten Paket-Launcher. " +
                                "Samsung-Timer-Benachrichtigungen=$timerNotifications, Aktionen=${actions.size}."
                        )
                    } else {
                    val result = when {
                        command !in TimerStateLogic.SUPPORTED_COMMANDS ->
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
                // PATH_TIMER_STATE is handled by WearableConnectionListenerService, which
                // Play services starts even while this process is not running.
                SyncProtocol.PATH_TIMER_COMMAND_RESULT -> {
                    val rawResult = String(message.data, Charsets.UTF_8)
                    val result = runCatching { JSONObject(rawResult) }.getOrNull()
                    val command = result?.optString("command").orEmpty()
                    val status = result?.optString("status").orEmpty()
                    val detail = result?.optString("detail").orEmpty()
                    getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
                        .putString("last_watch_to_phone_command_result", rawResult)
                        .apply()
                    recordAction(
                        "Handy-Steuerung: Befehl=${command.ifBlank { "unbekannt" }}, Ergebnis=${status.ifBlank { "unbekannt" }}",
                        command, status, detail
                    )
                }
                SyncProtocol.PATH_TIMER_COMMAND_STATE -> {
                    val rawResult = String(message.data, Charsets.UTF_8)
                    val result = runCatching { JSONObject(rawResult) }.getOrNull()
                    val command = result?.optString("command").orEmpty()
                    val status = result?.optString("status").orEmpty()
                    val detail = result?.optString("detail").orEmpty()
                    getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
                        .putString("last_watch_to_phone_command_state_result", rawResult)
                        .apply()
                    recordAction(
                        "Handy-Timerzustand nach Watch-Befehl: ${command.ifBlank { "unbekannt" }} – ${status.ifBlank { "unbekannt" }}",
                        command, status, detail
                    )
                }
            }
        }
        messageListener = listener
        Wearable.getMessageClient(this).addListener(listener)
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
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
            .putString("last_phone_command_result", result)
            .apply()
        val parsedResult = JSONObject(result)
        // A dismissed timer has no running state to verify.
        if (command != "dismiss" && parsedResult.optString("status") in setOf(
                "pending_intent_sent",
                "accessibility_click_performed"
            )) {
            armCommandVerification(command, baselineRunning, sourceNodeId)
        }
        val status = parsedResult.optString("status")
        if (status == "no_timer") clearIfNoTimer("Befehl $command ohne Timer")
        recordAction(
            "Handy-Steuerung: Befehl=$command, Ergebnis=$status",
            command, status, parsedResult.optString("detail")
        )
        Wearable.getMessageClient(this)
            .sendMessage(sourceNodeId, SyncProtocol.PATH_TIMER_COMMAND_RESULT, result.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                Log.e(tag, "Could not return timer command result to phone", error)
            }
        Log.i(tag, "Timer command result: $result")
    }

    override fun onDestroy() {
        if (activeListener === this) activeListener = null
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
        messageListener = null
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingCommandTimeout = null
        super.onDestroy()
    }

    override fun onListenerDisconnected() {
        recordEvent("Benachrichtigungszugriff getrennt")
        // Android unbound the listener: ask to be bound again right away.
        BackgroundHealth.onListenerDisconnected(this, TimerNotificationListener::class.java, "watch")
        super.onListenerDisconnected()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        BackgroundHealth.onListenerConnected()
        val active = activeNotifications.orEmpty().filter { isTimerPackage(it.packageName) }
        recordEvent("Benachrichtigungszugriff verbunden; aktive Timer-Benachrichtigungen: ${active.size}")
        // Re-read notifications that are already active when the listener reconnects.
        active.forEach { onNotificationPosted(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        if (TimerEndSignal.isRinging()) ringKeys += sbn.key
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
        val accessibilitySnapshot = SamsungTimerAccessibilityService.latestSnapshot(this)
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
        remoteViewNotes.clear()
        addRemoteViewActions(cardChronometerRemoteViews, "card", newActions, actionLabels, remoteViewActionCandidates)
        addRemoteViewActions(expandChronometerRemoteViews, "expand", newActions, actionLabels, remoteViewActionCandidates)
        val remoteViewSummary = remoteViewNotes.joinToString("; ")
        if (remoteViewSummary.isNotBlank() && remoteViewSummary != lastRemoteViewSummary) {
            recordEvent("Samsung-RemoteViews-Aktionen: $remoteViewSummary")
        }
        lastRemoteViewSummary = remoteViewSummary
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
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit().putString("local_state", data).apply()
        verifyPendingCommandState(timerChronometerRunning, "samsung_notification")
        val captureSummary = "Aktionen=${actionLabels.joinToString("|").ifBlank { "keine" }}; " +
            "Status=$timerStatus; Restzeitquelle=$remainingSource" +
            (if (useFreshAccessibilityState) "; Accessibility-Status bevorzugt" else "")
        if (captureSummary != lastCaptureSummary) {
            lastCaptureSummary = captureSummary
            recordEvent("Timer-Benachrichtigung erfasst; $captureSummary")
        }
        // Energy: only send when the phone's display would change.
        val compact = compactTimerStateForTransport(data)
        val view = TimerMirror.evaluate(runCatching { JSONObject(compact) }.getOrNull(), System.currentTimeMillis())
        // A countdown (e.g. a new timer started right after) is not part of the ringing.
        if (view.kind == TimerMirror.Kind.RUNNING || view.kind == TimerMirror.Kind.PAUSED) ringKeys.remove(sbn.key)
        if (TimerMirror.needsUpdate(lastSentView, view)) {
            val previous = lastSentView
            if (view.kind == TimerMirror.Kind.GONE && TimerMirror.endedNaturally(previous, System.currentTimeMillis())) {
                TimerEndSignal.send(this, previous!!, "notification")
                ringKeys += sbn.key
            }
            lastSentView = view
            sendToPhone(SyncProtocol.PATH_TIMER_STATE, compact)
        }
        Log.d(tag, "Samsung Timer notification captured: $captureSummary")
    }

    /** Sends "no timer" to the phone if Samsung shows no timer notification and the phone may think otherwise. */
    private fun clearIfNoTimer(reason: String) {
        val active = runCatching {
            activeNotifications.orEmpty().filter { isTimerPackage(it.packageName) }
        }.getOrNull() ?: return
        if (active.isNotEmpty() || lastSentView?.kind == TimerMirror.Kind.GONE) return
        recordEvent("Kein Samsung-Timer mehr aktiv ($reason): melde dem Handy „kein Timer“")
        publishStopped(SyncProtocol.WATCH_TIMER_PACKAGE, 0, "", reason)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        // The ringing timer's notification went away: it was stopped.
        if (ringKeys.remove(sbn.key) && ringKeys.isEmpty()) TimerEndSignal.sendDismissed(this)
        // Any timer notification that goes away after "Abbrechen" confirms it, even if
        // other timers (or Samsung's ringing alert) remain.
        if (pendingVerifiedCommand == "cancel") {
            completeCommandVerification(
                "state_changed",
                "Samsung-Timer-Benachrichtigung wurde nach Abbrechen entfernt"
            )
        }
        // Samsung ends the countdown notification when the timer runs out.
        lastSentView?.let { previous ->
            if (TimerMirror.endedNaturally(previous, System.currentTimeMillis())) {
                TimerEndSignal.send(this, previous, "notification_removed")
                // Samsung's other notifications now belong to the ringing timer.
                ringKeys += activeNotifications.orEmpty()
                    .filter { it.key != sbn.key && isTimerPackage(it.packageName) }
                    .map { it.key }
            }
        }
        val remaining = activeNotifications.orEmpty()
            .filter { it.key != sbn.key && isTimerPackage(it.packageName) }
        if (remaining.isNotEmpty()) {
            remaining.maxByOrNull { it.postTime }?.let { onNotificationPosted(it) }
            return
        }
        recordEvent("Timer-Benachrichtigung entfernt: Paket=${sbn.packageName}, ID=${sbn.id}")
        publishStopped(sbn.packageName, sbn.id, sbn.key, "notification_removed")
    }

    /** Stores and sends "no timer" (status `notification_removed`, which the phone treats as gone). */
    private fun publishStopped(packageName: String, id: Int, key: String, reason: String) {
        actions.clear()
        actionsUpdatedAtEpochMs = 0L
        val stopped = JSONObject()
            .put("source", "watch")
            .put("status", "notification_removed")
            .put("reason", reason)
            .put("package", packageName)
            .put("id", id)
            .put("key", key)
            .put("postedAt", System.currentTimeMillis())
            .toString()
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit().putString("local_state", stopped).apply()
        lastCaptureSummary = ""
        lastRemoteViewSummary = ""
        lastSentView = TimerMirror.View(TimerMirror.Kind.GONE)
        sendToPhone(SyncProtocol.PATH_TIMER_STATE, stopped)
    }

    private fun armCommandVerification(command: String, baselineRunning: Boolean?, nodeId: String) {
        if (pendingVerifiedCommand.isNotBlank()) {
            completeCommandVerification(
                "superseded",
                "Vor Abschluss der Prüfung kam bereits der nächste Befehl ($command)"
            )
        }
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

    private fun verifyPendingCommandState(running: Boolean, source: String) {
        val command = pendingVerifiedCommand
        val baseline = pendingCommandBaselineRunning ?: return
        val confirmed = when (command) {
            "pause" -> baseline && !running
            "resume" -> !baseline && running
            else -> false
        }
        if (confirmed) {
            val origin = if (source == "accessibility_timer_ui") "Samsung-Timer-Oberfläche" else "Samsung-Benachrichtigung"
            completeCommandVerification(
                "state_changed",
                "$origin: Laufstatus wechselte von $baseline zu $running",
                source
            )
        }
    }

    private fun completeCommandVerification(result: String, detail: String, source: String = "unavailable") {
        val command = pendingVerifiedCommand
        if (command.isBlank()) return
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingCommandTimeout = null
        pendingVerifiedCommand = ""
        val payload = JSONObject()
            .put("command", command)
            .put("status", result)
            .put("verificationSource", source)
            .put("detail", detail)
            .put("time", System.currentTimeMillis())
            .toString()
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit()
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
                SyncProtocol.PATH_TIMER_COMMAND_STATE,
                payload.toByteArray(Charsets.UTF_8)
            ).addOnFailureListener { error ->
                recordEvent("Timer-Zustandsbestätigung konnte nicht ans Handy übertragen werden: ${error.javaClass.simpleName}")
            }
        } else {
            sendToPhone(SyncProtocol.PATH_TIMER_COMMAND_STATE, payload)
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
                remoteViewNotes += "erkannt: $label"
            } else {
                // Unknown PendingIntents are reported but never invoked.
                remoteViewNotes += "nicht zuordenbar: viewId=$viewId, Text=${viewText.take(40)}, Ressource=$resourceName"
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


    private fun isAccessibilityObserverEnabled(): Boolean {
        return SystemSettings.isAccessibilityServiceEnabled(this, SamsungTimerAccessibilityService::class.java)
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
            "summaryText", "secondaryInfo", "timerDisplayText", "timerStatus", "timerChronometerRunning",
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

    /**
     * Stops a timer that ran out and rings, on the phone's command: first an action
     * of Samsung's notification (Verwerfen, Schließen, Stopp, Beenden), otherwise a
     * button of the ringing screen through the accessibility service. Samsung Timer
     * is not opened for this.
     */
    private fun dismissRingingTimer(): JSONObject {
        val notifications = runCatching {
            activeNotifications.orEmpty()
                .filter { it.packageName == SyncProtocol.WATCH_TIMER_PACKAGE }
                .sortedByDescending { it.postTime }
        }.getOrDefault(emptyList())
        val seen = mutableListOf<String>()
        for (sbn in notifications) {
            for (action in sbn.notification?.actions.orEmpty()) {
                val label = action.title?.toString().orEmpty()
                if (label.isBlank()) continue
                seen += label
                if (action.actionIntent != null && TimerStateLogic.matchesCommand("dismiss", label)) {
                    return runCatching {
                        action.actionIntent.send()
                        recordAction("Klingelnden Samsung-Timer beendet: $label", "dismiss", "action_found", "Methode=notification_action")
                        JSONObject()
                            .put("command", "dismiss")
                            .put("status", "pending_intent_sent")
                            .put("action", label)
                            .put("method", "notification_action")
                            .put("actionFound", true)
                            .put("detail", "Aktion „$label“ der Samsung-Benachrichtigung ausgelöst")
                    }.getOrElse { error ->
                        JSONObject()
                            .put("command", "dismiss")
                            .put("status", "send_failed")
                            .put("action", label)
                            .put("detail", "${error.javaClass.simpleName}: ${error.message.orEmpty()}")
                    }
                }
            }
        }
        val accessibility = SamsungTimerAccessibilityService.performTimerControl("dismiss")
        if (accessibility.optString("status") == "accessibility_click_performed") return accessibility
        return JSONObject()
            .put("command", "dismiss")
            .put("status", "no_action")
            .put(
                "detail",
                "Keine Beenden-Schaltfläche gefunden. Samsung-Benachrichtigungen=${notifications.size}, " +
                    "Aktionen=${seen.joinToString("|").ifBlank { "keine" }}; " +
                    "Bedienungshilfe=${accessibility.optString("status")}: ${accessibility.optString("detail")}"
            )
    }

    private fun isTimerPackage(name: String) = name in SyncProtocol.TIMER_PACKAGES

    private fun matches(command: String, label: String): Boolean =
        TimerStateLogic.matchesCommand(command, label)
}
