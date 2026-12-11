package de.timersync.wear

import de.timersync.common.TimerStateLogic
import de.timersync.common.DiagnosticLog
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerMirror
import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.google.android.gms.wearable.Wearable
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/**
 * Observes Samsung's native Watch Timer UI and executes only explicit timer
 * commands from the paired phone against the matching Pause/Resume/Cancel UI.
 */
class SamsungTimerAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        private var activeService: SamsungTimerAccessibilityService? = null

        /** Latest UI snapshot, kept in memory; the preferences get it only now and then. */
        @Volatile
        private var latestSnapshot: String? = null

        /** Most recent snapshot of the Samsung timer UI: memory first, else the stored one. */
        fun latestSnapshot(context: android.content.Context): String? =
            latestSnapshot ?: context.getSharedPreferences(SyncProtocol.PREFS, android.content.Context.MODE_PRIVATE)
                .getString("accessibility_last_snapshot", null)

        /** Content changes closer together than this are skipped (the countdown ticks every second). */
        private const val CONTENT_EVENT_INTERVAL_MS = 900L

        /** The snapshot in the preferences (for the diagnostic report) is refreshed at most this often. */
        private const val SNAPSHOT_PERSIST_INTERVAL_MS = 30_000L

        fun performTimerControl(command: String): JSONObject {
            val service = activeService
                ?: return JSONObject()
                    .put("command", command)
                    .put("status", "accessibility_service_unavailable")
                    .put("detail", "Der Accessibility-Dienst ist nicht aktiv verbunden.")

            if (Looper.myLooper() == Looper.getMainLooper()) {
                return service.performTimerControlInternal(command)
            }

            val latch = CountDownLatch(1)
            var result: JSONObject? = null
            val posted = Handler(Looper.getMainLooper()).post {
                result = activeService?.performTimerControlInternal(command)
                    ?: JSONObject()
                        .put("command", command)
                        .put("status", "accessibility_service_unavailable")
                        .put("detail", "Der Accessibility-Dienst wurde vor dem Klick getrennt.")
                latch.countDown()
            }
            if (!posted) {
                return JSONObject()
                    .put("command", command)
                    .put("status", "accessibility_main_thread_unavailable")
                    .put("detail", "Der UI-Thread hat den Steuerbefehl nicht angenommen.")
            }
            val completed = runCatching { latch.await(2, TimeUnit.SECONDS) }.getOrDefault(false)
            return if (completed) {
                result ?: JSONObject()
                    .put("command", command)
                    .put("status", "accessibility_result_missing")
                    .put("detail", "Der UI-Thread hat kein Steuerergebnis geliefert.")
            } else {
                JSONObject()
                    .put("command", command)
                    .put("status", "accessibility_main_thread_timeout")
                    .put("detail", "Zeitüberschreitung beim Ausführen des Accessibility-Steuerbefehls.")
            }
        }

        /**
         * Opens Samsung Timer through its own notification content PendingIntent,
         * then waits for its Accessibility window before clicking the requested
         * control. This is used only when the timer UI is not already visible.
         */
        fun performTimerControlAfterOpening(
            command: String,
            contentIntent: PendingIntent?,
            callback: (JSONObject) -> Unit
        ): Boolean {
            val service = activeService ?: return false
            service.openTimerThenControl(command, contentIntent, callback)
            return true
        }
    }

    private val targetPackage = SyncProtocol.WATCH_TIMER_PACKAGE
    private val controlHandler = Handler(Looper.getMainLooper())
    private var pendingControlRunnable: Runnable? = null
    private var lastFingerprint = ""
    private var lastLoggedUiStateKey = ""
    private var lastStateSkipReason = ""
    private var lastProcessedAt = 0L
    private var lastPersistedAt = 0L
    private var lastSentView: TimerMirror.View? = null
    /** The timer app was last seen on its start screen (presets), i.e. without a timer. */
    @Volatile
    private var timerAppIdle = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter verbunden",
            type = "accessibility_observation", action = "service", result = "connected",
            detail = "Beobachtung aktiv; explizite Timer-Steuerung per ACTION_CLICK freigeschaltet; Zielpaket=$targetPackage"
        )
        getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE).edit()
            .putBoolean("accessibility_observer_connected", true)
            .commit()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() != targetPackage) return

        val now = System.currentTimeMillis()
        // Energy: the countdown changes the window content every second. Reading the
        // whole view tree for each tick is the costliest work of the watch app, so
        // content changes are handled at most once per interval. Clicks and window
        // changes (pause, resume, opening the app) are always handled at once.
        val isClickEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            now - lastProcessedAt in 0L until CONTENT_EVENT_INTERVAL_MS
        ) return
        lastProcessedAt = now
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        val root = activeRoot?.takeIf { it.packageName?.toString() == targetPackage }
            ?: runCatching {
                windows.firstNotNullOfOrNull { window ->
                    window.root?.takeIf { it.packageName?.toString() == targetPackage }
                }
            }.getOrNull()

        val nodes = JSONArray()
        var visited = 0
        if (root != null) visited = collectNodesBreadthFirst(root, nodes)

        val timerUi = extractTimerUi(nodes, now)
        val eventText = event.text.orEmpty().joinToString(" ").take(300)
        val snapshot = JSONObject()
            .put("package", targetPackage)
            .put("eventType", AccessibilityEvent.eventTypeToString(event.eventType))
            .put("eventClass", event.className?.toString().orEmpty())
            .put("eventText", eventText)
            .put("windowId", event.windowId)
            .put("rootAvailable", root != null)
            .put("nodeCount", visited)
            .put("timerUi", timerUi)
            .put("nodes", nodes)
            .put("capturedAtEpochMs", now)

        val structuralSnapshot = JSONObject(snapshot.toString()).apply {
            remove("capturedAtEpochMs")
        }
        val fingerprint = structuralSnapshot.toString().hashCode().toString()
        val changed = fingerprint != lastFingerprint
        if (!changed && !isClickEvent) return

        val serialized = snapshot.toString()
        lastFingerprint = fingerprint
        latestSnapshot = serialized

        // The full snapshot is kept in the preferences above and goes into the
        // Watch report. The diagnostic log only gets an event when the visible
        // timer state changes (status, running state, controls, window) or on
        // a click; countdown ticks alone would push every control event out of
        // the bounded session buffer within minutes.
        val controlIds = timerUi.optJSONArray("controlCandidates")?.let { controls ->
            (0 until controls.length()).mapNotNull { controls.optJSONObject(it)?.optString("viewId") }
        }.orEmpty()
        val runningState = if (timerUi.isNull("timerChronometerRunning")) null
            else timerUi.optBoolean("timerChronometerRunning")
        val uiStateKey = TimerAccessibilityParser.observationStateKey(
            root != null, timerUi.optString("timerStatus"), runningState,
            timerUi.optString("timerName"), controlIds
        )
        val uiStateChanged = uiStateKey != lastLoggedUiStateKey
        if (uiStateChanged || now - lastPersistedAt >= SNAPSHOT_PERSIST_INTERVAL_MS) {
            lastPersistedAt = now
            getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE).edit()
                .putString("accessibility_last_snapshot", serialized)
                .putLong("accessibility_last_snapshot_at", now)
                .apply()
        }
        if (isClickEvent || uiStateChanged) {
            lastLoggedUiStateKey = uiStateKey
            val controlNames = controlIds.map { it.substringAfterLast('/') }
                .filter { it.isNotBlank() }.distinct().sorted().joinToString(",")
            val summary = buildString {
                append("status=").append(timerUi.optString("timerStatus"))
                append("; controls=").append(controlNames.ifBlank { "-" })
                append("; countdown=").append(timerUi.optString("countdownDescription").ifBlank { "n/a" })
                append("; nodes=").append(visited)
                append("; event=").append(snapshot.optString("eventType"))
                if (eventText.isNotBlank()) append("; eventText=").append(eventText)
            }
            DiagnosticLog.record(
                this, "watch", "Samsung-Timer-Oberfläche: Status=" + timerUi.optString("timerStatus"),
                type = "accessibility_observation",
                action = snapshot.optString("eventType"),
                result = if (root != null) "ui_state_changed" else "window_unavailable",
                detail = summary.take(600)
            )
        }

        // This is the live timer-state path. It is independent of notification delivery.
        sendTimerStateToPhone(timerUi, now)

        // Start screen with the presets: no timer on screen. If Samsung has no timer
        // notification either, the phone must stop showing one (it may hold a state
        // whose end was missed).
        timerAppIdle = root != null && timerUi.optString("screen") == "presets"
        if (timerAppIdle) {
            lastSentView = TimerMirror.View(TimerMirror.Kind.GONE)
            TimerNotificationListener.onTimerAppIdle()
        }
    }

    private fun openTimerThenControl(
        command: String,
        contentIntent: PendingIntent?,
        callback: (JSONObject) -> Unit
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            controlHandler.post { openTimerThenControl(command, contentIntent, callback) }
            return
        }

        pendingControlRunnable?.let { controlHandler.removeCallbacks(it) }
        val normalized = command.trim().lowercase()
        var launchMethod = "notification_content_intent"
        var fallbackLaunchError = ""
        val contentIntentSent = contentIntent?.let { pendingIntent ->
            runCatching { pendingIntent.send(); true }.getOrElse { error ->
                fallbackLaunchError = error.javaClass.simpleName + ": " + (error.message ?: "")
                false
            }
        } ?: false

        var fallbackLaunchAttempted = !contentIntentSent
        if (!contentIntentSent) {
            val launch = launchSamsungTimerActivity()
            if (!launch.first) {
                val detail = "Notification contentIntent nicht verfügbar oder nicht sendbar. " +
                    "Direkter App-Start fehlgeschlagen: " + launch.second +
                    (if (fallbackLaunchError.isNotBlank()) "; contentIntent=" + fallbackLaunchError else "")
                callback(
                    JSONObject()
                        .put("command", normalized)
                        .put("status", "timer_launch_failed")
                        .put("detail", detail)
                )
                return
            }
            launchMethod = "package_launch_intent"
            fallbackLaunchError = ""
        }

        DiagnosticLog.record(
            this, "watch", "Samsung-Timer für Fernsteuerung geöffnet",
            type = "timer_control", action = normalized, result = "timer_launch_requested",
            detail = "Startweg=$launchMethod; contentIntentVorhanden=" +
                (contentIntent != null) + "; warte auf das Accessibility-Fenster."
        )

        var attempts = 0
        val startedAt = SystemClock.elapsedRealtime()
        val task = object : Runnable {
            override fun run() {
                val result = performTimerControlInternal(normalized)
                val status = result.optString("status")
                val retryable = status in setOf(
                    "accessibility_window_unavailable",
                    "accessibility_control_not_found",
                    "accessibility_control_not_clickable"
                )
                val elapsed = SystemClock.elapsedRealtime() - startedAt

                // Some Samsung notification content PendingIntents are one-shot or
                // only bring the app forward once. Retry via the package launcher
                // when the timer window has not appeared after the first short wait.
                if (retryable && !fallbackLaunchAttempted && elapsed >= 900L) {
                    fallbackLaunchAttempted = true
                    val launch = launchSamsungTimerActivity()
                    if (launch.first) {
                        launchMethod = "package_launch_intent_fallback"
                        fallbackLaunchError = ""
                        DiagnosticLog.record(
                            this@SamsungTimerAccessibilityService, "watch",
                            "Samsung-Timer erneut über die App-Startaktivität geöffnet",
                            type = "timer_control", action = normalized, result = "package_launch_fallback",
                            detail = "Notification contentIntent hat nach 900 ms kein Timer-Fenster bereitgestellt."
                        )
                    } else {
                        fallbackLaunchError = launch.second
                        DiagnosticLog.record(
                            this@SamsungTimerAccessibilityService, "watch",
                            "Direkter Samsung-Timer-App-Start fehlgeschlagen",
                            type = "timer_control", action = normalized, result = "package_launch_failed",
                            detail = launch.second
                        )
                    }
                }

                if (retryable && attempts < 24) {
                    attempts += 1
                    controlHandler.postDelayed(this, 250L)
                    return
                }

                pendingControlRunnable = null
                if (retryable && timerAppIdle && !TimerNotificationListener.hasTimerNotification()) {
                    // The app opened on its presets and Samsung shows no timer: there is
                    // nothing to pause or cancel. The phone's display was outdated.
                    callback(
                        JSONObject()
                            .put("command", normalized)
                            .put("status", "no_timer")
                            .put("launchMethod", launchMethod)
                            .put("detail", "Samsung-Timer-App zeigt die Vorlagen und es gibt keine " +
                                "Timer-Benachrichtigung: auf der Uhr läuft kein Timer.")
                    )
                } else if (retryable) {
                    callback(
                        JSONObject()
                            .put("command", normalized)
                            .put("status", "timer_window_open_timeout")
                            .put("launchMethod", launchMethod)
                            .put("detail", "Samsung-Timer-Fenster wurde nicht rechtzeitig verfügbar. " +
                                "Startweg=$launchMethod; letzter Status=$status; " +
                                result.optString("detail") +
                                (if (fallbackLaunchError.isNotBlank()) "; Startfehler=$fallbackLaunchError" else ""))
                    )
                } else {
                    callback(result.put("launchMethod", launchMethod))
                }
            }
        }
        pendingControlRunnable = task
        controlHandler.postDelayed(task, 350L)
    }

    private fun launchSamsungTimerActivity(): Pair<Boolean, String> {
        val launchIntent = packageManager.getLaunchIntentForPackage(targetPackage)
            ?: return false to "Für $targetPackage wurde keine Launcher-Aktivität gefunden."

        // Same flags as a tap on the app icon: an existing task comes to the front as it
        // is. CLEAR_TOP finished the running-timer screen above the start screen, so the
        // app opened on its presets and no Pause/Abbrechen button could be found.
        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
        )
        return runCatching {
            startActivity(launchIntent)
            true to "Samsung-Timer-Launcher gestartet."
        }.getOrElse { error ->
            false to (error.javaClass.simpleName + ": " + (error.message ?: ""))
        }
    }

    private fun performTimerControlInternal(command: String): JSONObject {
        val normalized = command.trim().lowercase()
        if (normalized !in TimerStateLogic.SUPPORTED_COMMANDS) {
            return JSONObject()
                .put("command", normalized)
                .put("status", "invalid_command")
                .put("detail", "Nicht unterstützter Accessibility-Steuerbefehl.")
        }

        val root = findSamsungTimerRoot()
            ?: return JSONObject()
                .put("command", normalized)
                .put("status", "accessibility_window_unavailable")
                .put("detail", "Kein aktives Accessibility-Fenster der Samsung-Timer-App verfügbar.")

        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.addLast(root)
        var visited = 0
        var matchingControls = 0
        // For the diagnostic log: the clickable labels seen, to refine the matching.
        val seenLabels = mutableListOf<String>()

        try {
            while (queue.isNotEmpty() && visited < 200) {
                val node = queue.removeFirst()
                visited += 1
                try {
                    val viewId = runCatching { node.viewIdResourceName.orEmpty() }.getOrDefault("")
                    val text = runCatching { node.text?.toString().orEmpty() }.getOrDefault("")
                    val description = runCatching {
                        node.contentDescription?.toString().orEmpty()
                    }.getOrDefault("")

                    val dismissible = normalized == "dismiss" && runCatching {
                        node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_DISMISS }
                    }.getOrDefault(false)
                    if (seenLabels.size < 12 && runCatching { node.isClickable }.getOrDefault(false)) {
                        seenLabels += (description.ifBlank { text }.ifBlank { viewId.substringAfterLast('/') }).take(24)
                    }
                    if (dismissible && !isTimerControlForCommand(normalized, viewId, text, description)) {
                        val accepted = runCatching {
                            node.performAction(AccessibilityNodeInfo.ACTION_DISMISS)
                        }.getOrDefault(false)
                        if (accepted) {
                            DiagnosticLog.record(
                                this, "watch", "Klingelnden Samsung-Timer per ACTION_DISMISS beendet",
                                type = "timer_control", action = normalized, result = "accessibility_click_performed"
                            )
                            return JSONObject()
                                .put("command", normalized)
                                .put("status", "accessibility_click_performed")
                                .put("method", "accessibility_node_action_dismiss")
                                .put("actionFound", true)
                                .put("detail", "ACTION_DISMISS auf " + viewId.substringAfterLast('/').ifBlank { "unbekannt" })
                        }
                    }
                    if (isTimerControlForCommand(normalized, viewId, text, description)) {
                        matchingControls += 1
                        val clickAvailable = runCatching {
                            node.isClickable || node.actionList.any {
                                it.id == AccessibilityNodeInfo.ACTION_CLICK
                            }
                        }.getOrDefault(false)
                        val enabled = runCatching { node.isEnabled && node.isVisibleToUser }
                            .getOrDefault(false)

                        if (clickAvailable && enabled) {
                            val accepted = runCatching {
                                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                            }.getOrDefault(false)
                            val status = if (accepted) {
                                "accessibility_click_performed"
                            } else {
                                "accessibility_click_rejected"
                            }
                            val detail = "ACTION_CLICK auf " +
                                viewId.substringAfterLast('/').ifBlank { "unbekannt" } +
                                "; Beschreibung=" + description.ifBlank { text } +
                                "; angenommen=" + accepted + "; durchsuchteNodes=" + visited
                            DiagnosticLog.record(
                                this, "watch", "Samsung-Timer-Steuerfläche ausgelöst: " + normalized,
                                type = "timer_control", action = normalized, result = status,
                                detail = detail
                            )
                            return JSONObject()
                                .put("command", normalized)
                                .put("status", status)
                                .put("method", "accessibility_node_action_click")
                                .put("action", viewId)
                                .put("actionFound", true)
                                .put("accessibilityActionAccepted", accepted)
                                .put("detail", detail)
                        }
                    }

                    for (index in 0 until node.childCount) {
                        if (queue.size >= 200) break
                        val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
                        queue.addLast(child)
                    }
                } finally {
                    runCatching { node.recycle() }
                }
            }
        } finally {
            while (queue.isNotEmpty()) {
                runCatching { queue.removeFirst().recycle() }
            }
        }

        val status = if (matchingControls > 0) {
            "accessibility_control_not_clickable"
        } else {
            "accessibility_control_not_found"
        }
        val detail = "Kein ausführbares Timer-Steuerelement für " + normalized +
            " gefunden; passendeElemente=" + matchingControls +
            "; durchsuchteNodes=" + visited +
            "; anklickbar=" + seenLabels.joinToString("|").ifBlank { "keine" } + "."
        DiagnosticLog.record(
            this, "watch", "Keine ausführbare Samsung-Timer-Steuerfläche: " + normalized,
            type = "timer_control", action = normalized, result = status, detail = detail
        )
        return JSONObject()
            .put("command", normalized)
            .put("status", status)
            .put("method", "accessibility_node_action_click")
            .put("detail", detail)
    }

    private fun findSamsungTimerRoot(): AccessibilityNodeInfo? {
        val activeRoot = runCatching { rootInActiveWindow }.getOrNull()
        if (activeRoot?.packageName?.toString() == targetPackage) return activeRoot
        runCatching { activeRoot?.recycle() }

        return runCatching {
            windows.firstNotNullOfOrNull { window ->
                val candidate = window.root
                if (candidate?.packageName?.toString() == targetPackage) {
                    candidate
                } else {
                    runCatching { candidate?.recycle() }
                    null
                }
            }
        }.getOrNull()
    }

    private fun isTimerControlForCommand(
        command: String,
        viewId: String,
        text: String,
        description: String
    ): Boolean {
        val resourceName = viewId.substringAfterLast('/').lowercase()
        val label = (text + " " + description).lowercase()
        return when (command) {
            "pause" ->
                resourceName == "pause_btn" || label.contains("pause") || label.contains("paus")
            "resume" ->
                resourceName in setOf("resume_btn", "start_btn", "play_btn") ||
                    label.contains("resume") || label.contains("fortsetz") ||
                    label.trim() == "weiter" || label.trim() == "start"
            "cancel" ->
                resourceName == "cancel_btn" || label.contains("cancel") ||
                    label.contains("abbrech") || label.contains("stop")
            "dismiss" ->
                listOf("dismiss", "stop", "close").any { resourceName.contains(it) } ||
                    TimerStateLogic.matchesCommand("dismiss", label)
            else -> false
        }
    }

    override fun onInterrupt() {
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter unterbrochen",
            type = "accessibility_observation", action = "service", result = "interrupted"
        )
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        if (activeService === this) activeService = null
        getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE).edit()
            .putBoolean("accessibility_observer_connected", false)
            .commit()
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter getrennt",
            type = "accessibility_observation", action = "service", result = "disconnected"
        )
        return super.onUnbind(intent)
    }

    /**
     * Breadth-first traversal prevents a deep visual subtree (for example the
     * animated digits) from consuming the entire node budget before controls
     * elsewhere in the Timer window are visited.
     */
    private fun collectNodesBreadthFirst(root: AccessibilityNodeInfo, output: JSONArray): Int {
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        while (queue.isNotEmpty() && output.length() < 120) {
            val (node, depth) = queue.removeFirst()
            if (depth > 18) continue
            val bounds = Rect()
            runCatching { node.getBoundsInScreen(bounds) }
            val actions = JSONArray().apply {
                runCatching {
                    node.actionList.take(8).forEach { action ->
                        put(JSONObject()
                            .put("id", action.id)
                            .put("label", action.label?.toString()?.take(80).orEmpty()))
                    }
                }
            }
            output.put(JSONObject()
                .put("depth", depth)
                .put("class", node.className?.toString().orEmpty())
                .put("text", node.text?.toString()?.take(120).orEmpty())
                .put("description", node.contentDescription?.toString()?.take(160).orEmpty())
                .put("viewId", node.viewIdResourceName ?: "")
                .put("clickable", node.isClickable)
                .put("longClickable", node.isLongClickable)
                .put("enabled", node.isEnabled)
                .put("visible", node.isVisibleToUser)
                .put("focusable", node.isFocusable)
                .put("bounds", "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}")
                .put("actions", actions))
            for (index in 0 until node.childCount) {
                val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
                queue.addLast(child to depth + 1)
            }
        }
        return output.length()
    }

    private fun extractTimerUi(nodes: JSONArray, capturedAt: Long): JSONObject {
        var runningDescription = ""
        var timerName = ""
        val timeParts = JSONObject()
        val numericTimeParts = mutableMapOf<String, String>()
        val controlResourceNames = mutableListOf<String>()
        val controls = JSONArray()
        val focusableCandidates = JSONArray()
        var presetsVisible = false
        val candidatePattern = Regex("pause|resume|stop|cancel|abbrechen|fortsetzen|start|reset|button|control", RegexOption.IGNORE_CASE)

        for (index in 0 until nodes.length()) {
            val item = nodes.optJSONObject(index) ?: continue
            val viewId = item.optString("viewId")
            val text = item.optString("text").trim()
            val description = item.optString("description").trim()
            val label = listOf(text, description).filter { it.isNotBlank() }.joinToString(" · ")

            if (viewId.endsWith("/running_timer_layout") && description.isNotBlank()) {
                runningDescription = description
            }
            if (viewId.endsWith("/timer_name") && text.isNotBlank()) {
                timerName = text
            }
            if (viewId.contains("/preset_")) presetsVisible = true
            val key = viewId.substringAfterLast('/').takeIf { it.isNotBlank() }
            if (key != null && key in setOf("pause_btn", "resume_btn")) {
                controlResourceNames += key
            }
            if (key != null && (key.startsWith("timer_hour") ||
                    key.startsWith("timer_minute") || key.startsWith("timer_second"))) {
                timeParts.put(key, text)
                numericTimeParts[key] = text
            }

            val actionArray = item.optJSONArray("actions") ?: JSONArray()
            var hasClickAction = false
            val actionIds = JSONArray()
            for (actionIndex in 0 until actionArray.length()) {
                val actionId = actionArray.optJSONObject(actionIndex)?.optInt("id", -1) ?: -1
                actionIds.put(actionId)
                if (actionId == 16) hasClickAction = true // AccessibilityNodeInfo.ACTION_CLICK
            }
            val looksLikeControl = item.optBoolean("clickable") ||
                item.optBoolean("longClickable") || hasClickAction ||
                candidatePattern.containsMatchIn(viewId) ||
                candidatePattern.containsMatchIn(label)
            if (looksLikeControl && item.optBoolean("enabled")) {
                controls.put(JSONObject()
                    .put("viewId", viewId)
                    .put("class", item.optString("class"))
                    .put("text", text)
                    .put("description", description)
                    .put("clickable", item.optBoolean("clickable"))
                    .put("longClickable", item.optBoolean("longClickable"))
                    .put("hasAccessibilityClickAction", hasClickAction)
                    .put("actionIds", actionIds)
                    .put("bounds", item.optString("bounds")))
            }
            if (item.optBoolean("enabled") && item.optBoolean("focusable") &&
                !item.optBoolean("clickable") && !hasClickAction &&
                focusableCandidates.length() < 24) {
                focusableCandidates.put(JSONObject()
                    .put("viewId", viewId)
                    .put("class", item.optString("class"))
                    .put("text", text)
                    .put("description", description)
                    .put("bounds", item.optString("bounds"))
                    .put("clickable", item.optBoolean("clickable"))
                    .put("actionIds", actionIds))
            }
        }

        val remainingMs = TimerAccessibilityParser.parseRemainingDurationMs(
            runningDescription, numericTimeParts
        )
        val runningState = TimerAccessibilityParser.parseRunningState(controlResourceNames)
        val timerStatus = when {
            remainingMs == 0L -> "finished"
            runningState == true -> "running"
            runningState == false -> "paused"
            else -> "unknown"
        }
        // The start screen lists presets ("preset_circle_…") and has no countdown and no
        // Pause/Fortsetzen: the timer app has no timer then.
        val presetsOnly = presetsVisible && runningDescription.isBlank() &&
            controlResourceNames.isEmpty() && remainingMs < 0L
        return JSONObject()
            .put("screen", if (presetsOnly) "presets" else "running_timer")
            .put("timerStatus", timerStatus)
            .put("timerChronometerRunning", runningState ?: JSONObject.NULL)
            .put("timerName", timerName)
            .put("countdownDescription", runningDescription)
            .put("remainingAtCaptureMs", remainingMs)
            .put("capturedAtEpochMs", capturedAt)
            .put("remainingSource", if (remainingMs >= 0L) "accessibility_running_timer_layout" else "unavailable")
            .put("timeTextParts", timeParts)
            .put("controlCandidates", controls)
            .put("controlCandidateCount", controls.length())
            .put("focusableNonControlCandidates", focusableCandidates)
            .put("focusableNonControlCandidateCount", focusableCandidates.length())
            .put("clickableControlCount", controls.length())
            .put("readOnly", true)
    }

    private fun sendTimerStateToPhone(timerUi: JSONObject, capturedAt: Long) {
        val remaining = timerUi.optLong("remainingAtCaptureMs", -1L)
        val runningKnown = timerUi.has("timerChronometerRunning") &&
            !timerUi.isNull("timerChronometerRunning")
        if (!runningKnown) {
            recordStateSkip(
                "running_state_unknown",
                "Timer-Zustand nicht übertragen: Pause-/Fortsetzen-Schaltfläche nicht eindeutig erkannt"
            )
            return
        }
        if (remaining < 0L) {
            recordStateSkip(
                "remaining_time_unavailable",
                "Timer-Restzeit nicht übertragen: Countdown konnte nicht gelesen werden"
            )
            return
        }
        lastStateSkipReason = ""
        val running = timerUi.optBoolean("timerChronometerRunning")
        TimerNotificationListener.onObservedRunningState(running)
        val status = when {
            remaining == 0L -> "finished"
            running -> "running"
            else -> "paused"
        }
        val state = JSONObject()
            .put("source", "watch")
            .put("package", targetPackage)
            .put("status", status)
            .put("timerDisplayText", timerUi.optString("timerName"))
            .put("timerChronometerRunning", running)
            .put("remainingAtCaptureMs", remaining)
            .put("capturedAtEpochMs", capturedAt)
            .put("remainingSource", "accessibility_running_timer_layout")
            .put("accessibilityTimerUi", timerUi)
        // Energy: the phone counts down by itself. Only send (and store) when the
        // phone's display would change: running/paused, name, or an end time that
        // moved by more than the tolerance (e.g. +1 min, or a pause/resume).
        val view = TimerMirror.evaluate(state, capturedAt)
        if (!TimerMirror.needsUpdate(lastSentView, view)) return
        // The timer screen shows 00:00: the timer ran out right now.
        val previous = lastSentView
        if (view.kind == TimerMirror.Kind.GONE && TimerMirror.endedNaturally(previous, capturedAt)) {
            TimerEndSignal.send(this, previous!!, "timer_screen")
        }
        lastSentView = view
        val serialized = state.toString()
        getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE).edit()
            .putString("local_state", serialized)
            .apply()
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                nodes.forEach { node ->
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, SyncProtocol.PATH_TIMER_STATE, serialized.toByteArray(Charsets.UTF_8))
                        .addOnFailureListener { error ->
                            DiagnosticLog.record(
                                this, "watch", "Live-Restzeit konnte nicht ans Handy übertragen werden",
                                type = "timer_sync", action = "accessibility_state", result = "send_failed",
                                detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                            )
                        }
                }
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "watch", "Handy für Live-Restzeit nicht erreichbar",
                    type = "timer_sync", action = "accessibility_state", result = "node_lookup_failed",
                    detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                )
            }
    }

    /** Logs why no live state was sent, but only once per reason in a row. */
    private fun recordStateSkip(reason: String, message: String) {
        if (reason == lastStateSkipReason) return
        lastStateSkipReason = reason
        DiagnosticLog.record(
            this, "watch", message,
            type = "timer_sync", action = "accessibility_state", result = reason
        )
    }

    override fun onDestroy() {
        pendingControlRunnable?.let { controlHandler.removeCallbacks(it) }
        pendingControlRunnable = null
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
