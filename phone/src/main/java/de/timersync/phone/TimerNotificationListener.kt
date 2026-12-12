package de.timersync.phone

import de.timersync.common.BackgroundHealth
import de.timersync.common.ClockScreenParser
import de.timersync.common.PhoneRemainingTracker
import android.widget.RemoteViews
import android.widget.FrameLayout
import android.widget.Chronometer
import android.view.ViewGroup
import android.view.View
import android.os.SystemClock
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

    /**
     * Timer the last "cancel" was sent to through its Samsung notification action, and
     * when. Its notification going away right after that is the cancel, even if Samsung
     * Clock comes to the front at the same moment (it is not a hidden timer then).
     */
    private var cancelledKey: String? = null
    private var cancelledAtMs = 0L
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

    /** One Samsung Clock timer, as last read from its notification. */
    private class Captured(
        val data: String,
        val view: TimerMirror.View,
        val actions: Map<String, PendingIntent>,
        val summary: String
    )

    /**
     * Every timer notification currently shown, by notification key. Samsung Clock
     * can run several timers at once; the watch shows one of them (the primary).
     */
    private val timers = LinkedHashMap<String, Captured>()
    private val remainingTracker = PhoneRemainingTracker()

    /**
     * Timers whose notification Samsung hid because Samsung Clock is in front.
     * They stay mirrored; ClockAccessibilityService reports their state meanwhile.
     */
    private val hiddenKeys = mutableSetOf<String>()
    private val pendingRemovals = mutableMapOf<String, String>()
    private val clockHandler = Handler(Looper.getMainLooper())
    private val checkRemovals = Runnable { resolvePendingRemovals() }
    private val checkHidden = Runnable { checkHiddenTimers() }
    private val finishHidden = Runnable { finishHiddenTimers() }
    private var primaryKey: String? = null

    override fun onCreate() {
        super.onCreate()
        ClockAccessibilityService.onScreen = { screen -> onClockScreen(screen) }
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
                    // Samsung Clock is open: its notification is hidden and its actions are
                    // outdated, so tap the visible button instead.
                    val clickInApp = hiddenKeys.isNotEmpty() && command in TimerStateLogic.SUPPORTED_COMMANDS
                    val result = when {
                        command !in TimerStateLogic.SUPPORTED_COMMANDS ->
                            commandResult(command, "invalid_command", detail = "Unbekannter Steuerbefehl")
                        clickInApp && ClockAccessibilityService.click(command) -> {
                            recordAction("Befehl in der geöffneten Samsung-Uhr-App getippt: $command", command, "accessibility_clicked")
                            commandResult(
                                command, "pending_intent_sent", "Samsung-Uhr-App",
                                "Schaltfläche in der geöffneten Samsung-Uhr-App per Bedienungshilfe angetippt; Timerzustand wird separat geprüft."
                            ).put("method", "accessibility_click")
                        }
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
                                if (command == "cancel") {
                                    cancelledKey = primaryKey
                                    cancelledAtMs = SystemClock.elapsedRealtime()
                                }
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
                // PATH_TIMER_STATE is handled by WearableConnectionListenerService, which
                // Play services starts even while this process is not running.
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
                    if (command == "dismiss") {
                        if (status in setOf("pending_intent_sent", "accessibility_click_performed")) {
                            WatchTimerNotification.dismissEnded(this)
                        } else {
                            WatchTimerNotification.markDismissFailed(this)
                        }
                    }
                }
            }
        }
        messageListener = listener
        Wearable.getMessageClient(this).addListener(listener)
    }

    override fun onDestroy() {
        if (connected === this) connected = null
        ClockAccessibilityService.onScreen = null
        clockHandler.removeCallbacksAndMessages(null)
        messageListener?.let { Wearable.getMessageClient(this).removeListener(it) }
        messageListener = null
        pendingCommandTimeout?.let { commandVerificationHandler.removeCallbacks(it) }
        pendingCommandTimeout = null
        super.onDestroy()
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = this
        BackgroundHealth.onListenerConnected()
        val active = activeTimerNotifications()
        recordEvent("Benachrichtigungszugriff verbunden; aktive Timer-Benachrichtigungen: ${active.size}")
        timers.clear()
        remainingTracker.clear()
        hiddenKeys.clear()
        pendingRemovals.clear()
        primaryKey = null
        // Re-read notifications that are already active when the listener reconnects;
        // without any, clear a mirror the watch may still show from before.
        if (active.isEmpty()) publishNoTimer("Kein Handy-Timer aktiv beim Verbinden")
        active.forEach { onNotificationPosted(it) }
    }

    override fun onListenerDisconnected() {
        // Android unbound the listener: ask to be bound again right away.
        BackgroundHealth.onListenerDisconnected(this, TimerNotificationListener::class.java, "phone")
        recordEvent("Benachrichtigungszugriff getrennt")
        if (connected === this) connected = null
        super.onListenerDisconnected()
    }

    /** All notifications of the timer apps (countdown and ringing alert), fully described. */
    private fun dumpTimerAppNotifications(): JSONArray = JSONArray().apply {
        runCatching { activeNotifications.orEmpty() }.getOrDefault(emptyArray())
            .filter { isTimerPackage(it.packageName) }
            .forEach { put(NotificationDump.describe(this@TimerNotificationListener, it.packageName, it.notification)) }
    }

    companion object {
        /** How long after a sent "cancel" its notification's removal counts as the cancel. */
        private const val CANCEL_REMOVAL_WINDOW_MS = 10_000L

        @Volatile
        private var connected: TimerNotificationListener? = null

        /** For the diagnostics screen; `null` while the listener is not connected. */
        fun timerAppNotifications(): JSONArray? = connected?.dumpTimerAppNotifications()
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
        hiddenKeys.remove(sbn.key)
        pendingRemovals.remove(sbn.key)
        if (!isTimerNotification(sbn)) {
            forgetTimer(sbn.key, "Keine Timer-Benachrichtigung mehr aktiv (ID=${sbn.id})")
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
        val extras = n.extras
        val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        // Notification.when holds the count-down target as wall-clock epoch time.
        val chronometerBase = n.`when`
        val capturedAt = System.currentTimeMillis()
        val secondaryInfo = extras.getCharSequence("android.ongoingActivityNoti.secondaryInfo")?.toString().orEmpty()
        val chronometerCountdownAvailable = showChronometer && countDown && chronometerBase > 0L
        // Samsung offers either Pause (timer running) or Resume (timer paused).
        val timerRunning = TimerStateLogic.runningStateFromActionLabels(actionLabels)
        // Samsung's text "21 min, 10 s / 16:22" is the set duration and the end time,
        // not the remaining time; PhoneRemainingTracker works it out (see there).
        val chronometerRemaining = when {
            chronometerCountdownAvailable -> TimerStateLogic.chronometerRemainingMs(chronometerBase, capturedAt)
            timerRunning == true -> samsungChronometerRemainingMs(extras)
            else -> -1L
        }
        val estimate = remainingTracker.estimate(
            key = sbn.key,
            running = timerRunning,
            postTimeEpochMs = sbn.postTime,
            nowEpochMs = capturedAt,
            secondaryInfo = secondaryInfo,
            chronometerRemainingMs = chronometerRemaining
        )
        val remainingAtCapture = estimate.remainingMs
        val remainingSource = estimate.source
        val timerStatus = when (timerRunning) {
            true -> "running"
            false -> "paused"
            null -> "unknown"
        }
        val extraKeys = JSONArray().apply { extras.keySet().sorted().forEach { put(it) } }
        val extraValues = NotificationDump.bundleToJson(extras)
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
            put("customDisplayBundle", customBundle?.let { NotificationDump.bundleToJson(it) } ?: JSONObject())
            put("postedAt", System.currentTimeMillis())
        }.toString()
        val captureSummary = "ID=${sbn.id}; Aktionen=${actionLabels.joinToString("|").ifBlank { "keine" }}; " +
            "Status=$timerStatus; Restzeitquelle=$remainingSource"
        Log.d(tag, "Samsung Timer notification captured: $captureSummary")
        val view = TimerMirror.evaluate(JSONObject(data), capturedAt)
        // A timer not seen before was just started: show it on the watch.
        if (!timers.containsKey(sbn.key)) primaryKey = sbn.key
        timers[sbn.key] = Captured(data, view, newActions, captureSummary)
        publishPrimary()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        val reason = "Timer-Benachrichtigung entfernt: Paket=${sbn.packageName}, ID=${sbn.id}, Key=${sbn.key}"
        // Samsung hides its timer notifications while Clock is in front. With the
        // accessibility service, check that before treating the timer as gone.
        if (timers.containsKey(sbn.key) && ClockAccessibilityService.isConnected) {
            pendingRemovals[sbn.key] = reason
            clockHandler.removeCallbacks(checkRemovals)
            clockHandler.postDelayed(checkRemovals, 1_500L)
            return
        }
        forgetTimer(sbn.key, reason)
    }

    private fun resolvePendingRemovals() {
        val removed = pendingRemovals.toMap()
        pendingRemovals.clear()
        if (removed.isEmpty()) return
        val justCancelled = cancelledKey?.takeIf {
            SystemClock.elapsedRealtime() - cancelledAtMs < CANCEL_REMOVAL_WINDOW_MS && removed.containsKey(it)
        }
        if (justCancelled != null) {
            cancelledKey = null
            forgetTimer(justCancelled, removed.getValue(justCancelled) + " (nach Abbrechen)")
        }
        val rest = removed - setOfNotNull(justCancelled)
        if (rest.isEmpty()) return
        if (ClockAccessibilityService.clockInFront() == true) {
            hiddenKeys += rest.keys.filter { timers.containsKey(it) }
            recordEvent("Samsung-Uhr-App im Vordergrund: Timer-Benachrichtigung ausgeblendet, Timer bleibt gespiegelt")
            clockHandler.removeCallbacks(checkHidden)
            clockHandler.postDelayed(checkHidden, 5_000L)
        } else {
            rest.forEach { (key, reason) -> forgetTimer(key, reason) }
        }
    }

    /** While timers are hidden: is Clock still in front? Checked every 5 s, only then. */
    private fun checkHiddenTimers() {
        if (hiddenKeys.isEmpty()) return
        if (ClockAccessibilityService.clockInFront() == true) {
            clockHandler.postDelayed(checkHidden, 5_000L)
        } else {
            // Clock was left: Samsung shows the notifications of remaining timers again.
            clockHandler.removeCallbacks(finishHidden)
            clockHandler.postDelayed(finishHidden, 3_000L)
        }
    }

    /** Timers whose notification did not come back after Clock was left are gone. */
    private fun finishHiddenTimers() {
        hiddenKeys.toList().forEach { key ->
            hiddenKeys.remove(key)
            forgetTimer(key, "Timer nach Schließen der Samsung-Uhr-App nicht wieder erschienen")
        }
    }

    /**
     * Samsung Clock's timer screen, read while its notification is hidden. With one
     * hidden timer the screen updates it; with several only their end or an empty
     * timer tab is taken over, since the screen cannot be matched to one of them.
     */
    private fun onClockScreen(screen: ClockScreenParser.Screen) {
        if (hiddenKeys.isEmpty()) return
        when (screen.kind) {
            ClockScreenParser.Kind.RUNNING, ClockScreenParser.Kind.PAUSED -> {
                val key = hiddenKeys.singleOrNull() ?: return
                val running = screen.kind == ClockScreenParser.Kind.RUNNING
                if (running && screen.remainingMs == 0L) {
                    hiddenKeys.remove(key)
                    forgetTimer(key, "Timer in der Samsung-Uhr-App abgelaufen")
                    return
                }
                applyClockScreen(key, running, screen.remainingMs)
            }
            ClockScreenParser.Kind.IDLE -> hiddenKeys.toList().forEach { key ->
                hiddenKeys.remove(key)
                forgetTimer(key, "Samsung-Uhr-App zeigt keinen laufenden Timer mehr")
            }
            ClockScreenParser.Kind.SEVERAL, ClockScreenParser.Kind.OTHER -> Unit
        }
    }

    private fun applyClockScreen(key: String, running: Boolean, remainingMs: Long) {
        val captured = timers[key] ?: return
        val now = System.currentTimeMillis()
        // No end-time check here: Samsung's text in the hidden notification is outdated.
        val estimate = remainingTracker.estimate(key, running, now, now, "", remainingMs)
        val data = runCatching { JSONObject(captured.data) }.getOrNull() ?: return
        data.put("status", if (running) "running" else "paused")
            .put("timerChronometerRunning", running)
            .put("runningStateSource", "clock_app_accessibility")
            .put("remainingAtCaptureMs", estimate.remainingMs)
            .put("remainingSource", "clock_app_accessibility")
            .put("capturedAtEpochMs", now)
            .put("actions", if (running) "Abbrechen | Pause" else "Abbrechen | Fortsetzen")
            .put("postedAt", now)
        val view = TimerMirror.evaluate(data, now)
        val summary = "Samsung-Uhr-App; Status=${data.optString("status")}; Restzeitquelle=clock_app_accessibility"
        timers[key] = Captured(data.toString(), view, captured.actions, summary)
        publishPrimary()
    }

    /**
     * A timer notification is gone, or turned into one without timer state (e.g.
     * Samsung's ringing notification). If the timer was running and its end time is
     * now, it ran out: tell the watch, so it can alert at the real end.
     */
    private fun forgetTimer(key: String, reason: String) {
        val gone = timers.remove(key)
        // Any tracked timer that goes away after "Abbrechen" confirms it, even if other
        // timers (or Samsung's ringing alert) remain. A group summary does not count.
        if (gone != null && pendingVerifiedCommand == "cancel") {
            completePendingCommandVerification(
                "state_changed",
                "Samsung-Timer-Benachrichtigung wurde nach Abbrechen entfernt",
                "notification_removed"
            )
        }
        remainingTracker.forget(key)
        val now = System.currentTimeMillis()
        if (gone != null && TimerMirror.endedNaturally(gone.view, now)) {
            val label = gone.view.label.ifBlank { "ohne Namen" }
            recordEvent("Handy-Timer abgelaufen ($label): Ende an die Watch gemeldet")
            sendToWatch(SyncProtocol.PATH_TIMER_ENDED, TimerMirror.endedPayload(gone.view, "phone", now))
        }
        if (key == primaryKey) primaryKey = null
        if (timers.isNotEmpty()) {
            publishPrimary()
            return
        }
        // Nothing tracked: re-read timers that may have been missed, otherwise no timer is left.
        val active = activeTimerNotifications().filter { it.key != key }
        if (active.isEmpty()) publishNoTimer(reason) else active.forEach { onNotificationPosted(it) }
    }

    /**
     * Sends the primary timer to the watch: the one the user started last, as long as
     * it exists (so pausing it does not switch the watch to another timer); otherwise
     * the running one that ends first. The count of further timers goes along.
     */
    private fun publishPrimary() {
        if (timers.isEmpty()) return
        val key = primaryKey?.takeIf { timers.containsKey(it) }
            ?: run {
                val keys = timers.keys.toList()
                val index = TimerMirror.primaryIndex(keys.map { timers.getValue(it).view })
                if (index >= 0) keys[index] else keys.last()
            }
        primaryKey = key
        val primary = timers.getValue(key)
        val now = System.currentTimeMillis()
        if (primary.actions.isNotEmpty()) {
            actions.clear()
            actions.putAll(primary.actions)
            actionsUpdatedAtEpochMs = now
        } else if (now - actionsUpdatedAtEpochMs > 10 * 60 * 1000L) {
            actions.clear()
            actionsUpdatedAtEpochMs = 0L
        }
        getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).edit().putString("local_state", primary.data).apply()
        verifyPendingCommandState(primary.data)
        val others = timers.size - 1
        val compact = runCatching {
            JSONObject(compactTimerStateForTransport(primary.data)).put("otherTimers", others).toString()
        }.getOrElse { compactTimerStateForTransport(primary.data) }
        val view = TimerMirror.evaluate(runCatching { JSONObject(compact) }.getOrNull(), now)
        if (TimerMirror.needsUpdate(lastSentView, view)) {
            lastSentView = view
            sendToWatch(SyncProtocol.PATH_TIMER_STATE, compact)
        }
        val summary = primary.summary + if (others > 0) "; weitere Timer=$others" else ""
        if (summary != lastCaptureSummary) {
            lastCaptureSummary = summary
            recordEvent("Timer-Benachrichtigung erfasst: $summary")
        }
    }

    private fun activeTimerNotifications(): List<StatusBarNotification> =
        runCatching { activeNotifications.orEmpty().filter { isTimerNotification(it) } }.getOrDefault(emptyList())

    /** No timer notification is left on the phone: remove the watch mirror (once). */
    private fun publishNoTimer(reason: String) {
        if (pendingVerifiedCommand == "cancel") {
            completePendingCommandVerification(
                "state_changed",
                "Kein Samsung-Timer mehr nach Abbrechen",
                "notification_removed"
            )
        }
        if (lastSentView?.kind == TimerMirror.Kind.GONE) return
        lastSentView = TimerMirror.View(TimerMirror.Kind.GONE)
        recordEvent(reason)
        actions.clear()
        actionsUpdatedAtEpochMs = 0L
        lastCaptureSummary = ""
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

    /**
     * Remaining time of a running timer from a count-down Chronometer in Samsung's
     * RemoteViews extras (e.g. `android.ongoingActivityNoti.chronometerRemoteView`),
     * -1 if there is none. The result is checked against Samsung's end time by
     * PhoneRemainingTracker, so a misread chronometer is not used.
     */
    private fun samsungChronometerRemainingMs(extras: Bundle): Long {
        val views = mutableListOf<RemoteViews>()
        fun collect(bundle: Bundle, depth: Int) {
            for (key in bundle.keySet()) {
                when (val value = runCatching { bundle.get(key) }.getOrNull()) {
                    is RemoteViews -> views += value
                    is Bundle -> if (depth < 2) collect(value, depth + 1)
                }
            }
        }
        collect(extras, 0)
        for (remoteViews in views) {
            val remaining = runCatching {
                val root = remoteViews.apply(this, FrameLayout(this))
                countdownRemainingMs(root)
            }.getOrDefault(-1L)
            if (remaining >= 0L) return remaining
        }
        return -1L
    }

    private fun countdownRemainingMs(view: View): Long {
        if (view is Chronometer) {
            val base = view.base
            val countDown = android.os.Build.VERSION.SDK_INT >= 24 && view.isCountDown
            view.stop()
            val now = SystemClock.elapsedRealtime()
            return if (countDown && base > now) base - now else -1L
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                val remaining = countdownRemainingMs(view.getChildAt(index))
                if (remaining >= 0L) return remaining
            }
        }
        return -1L
    }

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
