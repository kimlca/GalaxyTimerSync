package de.timersync.wear

import android.accessibilityservice.AccessibilityService
import android.app.PendingIntent
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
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

    private val tag = "TimerSyncA11y"
    private val targetPackage = "com.samsung.android.watch.timer"
    private val controlHandler = Handler(Looper.getMainLooper())
    private var pendingControlRunnable: Runnable? = null
    private var lastFingerprint = ""
    private var lastRecordedAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeService = this
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter verbunden",
            type = "accessibility_observation", action = "service", result = "connected",
            detail = "Beobachtung aktiv; explizite Timer-Steuerung per ACTION_CLICK freigeschaltet; Zielpaket=$targetPackage"
        )
        getSharedPreferences("sync", MODE_PRIVATE).edit()
            .putBoolean("accessibility_observer_connected", true)
            .commit()
        sendStatusSnapshot("service_connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || event.packageName?.toString() != targetPackage) return

        val now = System.currentTimeMillis()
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
        val isClickEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        if (!changed && !isClickEvent) return
        if (!isClickEvent && now - lastRecordedAt < 900L) return

        val serialized = snapshot.toString()
        lastFingerprint = fingerprint
        lastRecordedAt = now
        getSharedPreferences("sync", MODE_PRIVATE).edit()
            .putString("accessibility_last_snapshot", serialized)
            .putLong("accessibility_last_snapshot_at", now)
            .commit()

        val summary = buildString {
            append(snapshot.optString("eventType"))
            append("; nodes=").append(visited)
            append("; countdown=").append(timerUi.optString("countdownDescription", "n/a"))
            append("; controlCandidates=").append(timerUi.optJSONArray("controlCandidates")?.length() ?: 0)
            if (eventText.isNotBlank()) append("; eventText=").append(eventText)
        }
        DiagnosticLog.record(
            this, "watch", "Samsung-Timer-Oberfläche beobachtet",
            type = "accessibility_observation",
            action = snapshot.optString("eventType"),
            result = if (root != null) "snapshot_captured" else "window_unavailable",
            detail = (summary + "\n" + serialized).take(1_800)
        )

        // This is the live timer-state path. It is independent of notification delivery.
        sendTimerStateToPhone(timerUi, now)
        sendSnapshotToPhone(snapshot)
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
            detail = "Startweg=$launchMethod; contentIntentFlags=" +
                (contentIntent?.flags ?: -1) + "; warte auf das Accessibility-Fenster."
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
                if (retryable) {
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

        launchIntent.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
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
        if (normalized !in setOf("pause", "resume", "cancel")) {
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
            "; durchsuchteNodes=" + visited + "."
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
        getSharedPreferences("sync", MODE_PRIVATE).edit()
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
        return JSONObject()
            .put("screen", "running_timer")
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
            DiagnosticLog.record(
                this, "watch", "Timer-Zustand nicht übertragen: Pause-/Fortsetzen-Schaltfläche nicht eindeutig erkannt",
                type = "timer_sync", action = "accessibility_state", result = "running_state_unknown"
            )
            return
        }
        if (remaining < 0L) {
            DiagnosticLog.record(
                this, "watch", "Timer-Restzeit nicht übertragen: Countdown konnte nicht gelesen werden",
                type = "timer_sync", action = "accessibility_state", result = "remaining_time_unavailable"
            )
            return
        }
        val running = timerUi.optBoolean("timerChronometerRunning")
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
        val serialized = state.toString()
        getSharedPreferences("sync", MODE_PRIVATE).edit()
            .putString("local_state", serialized)
            .commit()
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                nodes.forEach { node ->
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, "/timer/state", serialized.toByteArray(Charsets.UTF_8))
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

    private fun sendStatusSnapshot(status: String) {
        val snapshot = JSONObject()
            .put("accessibilityObserver", JSONObject()
                .put("status", status)
                .put("package", targetPackage)
                .put("capturedAtEpochMs", System.currentTimeMillis()))
        sendSnapshotToPhone(snapshot)
    }

    private fun sendSnapshotToPhone(snapshot: JSONObject) {
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val enabledListeners = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        val fullSnapshot = JSONObject()
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("appVersion", packageInfo.versionName ?: "unbekannt")
            .put("notificationListenerAccess", enabledListeners.contains(packageName))
            .put("accessibilityObserverEnabled", true)
            .put("accessibilityObserverSnapshot", snapshot.optJSONObject("accessibilityObserver") ?: snapshot)
            .put("localTimer", prefs.getString("local_state", null)?.let { raw ->
                runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("raw", raw.take(3000)) }
            } ?: JSONObject.NULL)
            .put("phoneTimer", prefs.getString("remote_state", null)?.let { raw ->
                runCatching { JSONObject(raw) }.getOrElse { JSONObject().put("raw", raw.take(3000)) }
            } ?: JSONObject.NULL)
            .put("lastPhoneCommandResult", prefs.getString("last_phone_command_result", null) ?: JSONObject.NULL)
            .put("lastPhoneCommandStateResult", prefs.getString("last_phone_command_state_result", null) ?: JSONObject.NULL)
            .put("lastWatchToPhoneCommandResult", prefs.getString("last_watch_to_phone_command_result", null) ?: JSONObject.NULL)
            .put("lastWatchToPhoneCommandStateResult", prefs.getString("last_watch_to_phone_command_state_result", null) ?: JSONObject.NULL)
            .put("events", JSONArray().apply {
                val recent = DiagnosticLog.recentEvents(this@SamsungTimerAccessibilityService)
                for (index in maxOf(0, recent.length() - 25) until recent.length()) {
                    recent.optJSONObject(index)?.let { event ->
                        put(JSONObject()
                            .put("time", event.optLong("time"))
                            .put("elapsedRealtimeMs", event.optLong("elapsedRealtimeMs"))
                            .put("device", event.optString("device"))
                            .put("event", event.optString("event"))
                            .put("type", event.optString("type"))
                            .put("action", event.optString("action"))
                            .put("result", event.optString("result"))
                            .put("detail", event.optString("detail").take(300)))
                    }
                }
            })
            .put("createdAtEpochMs", System.currentTimeMillis())
        val serialized = fullSnapshot.toString()
        prefs.edit().putString("accessibility_last_phone_snapshot", serialized).apply()

        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                nodes.forEach { node ->
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, "/diagnostics/watch", serialized.toByteArray(Charsets.UTF_8))
                        .addOnFailureListener { error ->
                            DiagnosticLog.record(
                                this, "watch", "Accessibility-Diagnose konnte nicht ans Handy gesendet werden",
                                type = "diagnostic_transport", action = "accessibility_snapshot", result = "failed",
                                detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                            )
                            Log.w(tag, "Could not send accessibility snapshot to phone", error)
                        }
                }
            }
            .addOnFailureListener { error ->
                Log.w(tag, "Could not find connected phone for accessibility snapshot", error)
            }
    }
    
    override fun onDestroy() {
        pendingControlRunnable?.let { controlHandler.removeCallbacks(it) }
        pendingControlRunnable = null
        if (activeService === this) activeService = null
        super.onDestroy()
    }
}
