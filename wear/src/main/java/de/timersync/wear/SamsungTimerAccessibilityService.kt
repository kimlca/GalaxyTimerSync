package de.timersync.wear

import android.accessibilityservice.AccessibilityService
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.graphics.Rect
import android.util.Log
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject

/**
 * Read-only observer for Samsung's native Watch Timer UI.
 * It never clicks, scrolls, focuses, or otherwise changes the UI.
 */
class SamsungTimerAccessibilityService : AccessibilityService() {
    private val tag = "TimerSyncA11y"
    private val targetPackage = "com.samsung.android.watch.timer"
    private var lastFingerprint = ""
    private var lastRecordedAt = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter verbunden",
            type = "accessibility_observation", action = "service", result = "connected",
            detail = "Nur lesend; Zielpaket=$targetPackage"
        )
        getSharedPreferences("sync", MODE_PRIVATE).edit()
            .putBoolean("accessibility_observer_connected", true)
            .commit()
        sendStatusSnapshot("service_connected")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val eventPackage = event.packageName?.toString().orEmpty()
        if (eventPackage != targetPackage) return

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
        if (root != null) {
            collectNodes(root, nodes, 0) { count -> visited = count }
        }

        val eventText = event.text.orEmpty().joinToString(" ").take(300)
        val snapshot = JSONObject()
            .put("package", eventPackage)
            .put("eventType", AccessibilityEvent.eventTypeToString(event.eventType))
            .put("eventClass", event.className?.toString().orEmpty())
            .put("eventText", eventText)
            .put("windowId", event.windowId)
            .put("rootAvailable", root != null)
            .put("nodeCount", visited)
            .put("nodes", nodes)
            .put("capturedAtEpochMs", now)

        val structuralSnapshot = JSONObject(snapshot.toString()).apply {
            remove("capturedAtEpochMs")
        }
        val fingerprint = structuralSnapshot.toString().hashCode().toString()
        val changed = fingerprint != lastFingerprint
        val isClickEvent = event.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED
        if (!changed && !isClickEvent) return
        if (!isClickEvent && now - lastRecordedAt < 1_000L) return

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
            if (eventText.isNotBlank()) append("; eventText=").append(eventText)
        }
        DiagnosticLog.record(
            this, "watch", "Samsung-Timer-Oberfläche beobachtet",
            type = "accessibility_observation",
            action = snapshot.optString("eventType"),
            result = if (root != null) "snapshot_captured" else "window_unavailable",
            detail = (summary + "\n" + serialized).take(900)
        )
        sendSnapshotToPhone(snapshot)
    }

    override fun onInterrupt() {
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter unterbrochen",
            type = "accessibility_observation", action = "service", result = "interrupted"
        )
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        getSharedPreferences("sync", MODE_PRIVATE).edit()
            .putBoolean("accessibility_observer_connected", false)
            .commit()
        DiagnosticLog.record(
            this, "watch", "Accessibility-Beobachter getrennt",
            type = "accessibility_observation", action = "service", result = "disconnected"
        )
        return super.onUnbind(intent)
    }

    private fun collectNodes(
        node: AccessibilityNodeInfo,
        output: JSONArray,
        depth: Int,
        onCount: (Int) -> Unit
    ) {
        if (output.length() >= 40 || depth > 12) return
        val bounds = Rect()
        runCatching { node.getBoundsInScreen(bounds) }
        val nodeJson = JSONObject()
            .put("depth", depth)
            .put("class", node.className?.toString().orEmpty())
            .put("text", node.text?.toString()?.take(100).orEmpty())
            .put("description", node.contentDescription?.toString()?.take(100).orEmpty())
            .put("viewId", node.viewIdResourceName ?: "")
            .put("clickable", node.isClickable)
            .put("longClickable", node.isLongClickable)
            .put("enabled", node.isEnabled)
            .put("focusable", node.isFocusable)
            .put("bounds", "${bounds.left},${bounds.top},${bounds.right},${bounds.bottom}")
            .put("actions", JSONArray().apply {
                runCatching {
                    node.actionList.take(4).forEach { action ->
                        put(JSONObject()
                            .put("id", action.id)
                            .put("label", action.label?.toString()?.take(80).orEmpty()))
                    }
                }
            })
        output.put(nodeJson)
        onCount(output.length())

        for (index in 0 until node.childCount) {
            if (output.length() >= 40) break
            val child = runCatching { node.getChild(index) }.getOrNull() ?: continue
            collectNodes(child, output, depth + 1, onCount)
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
                        .sendMessage(
                            node.id,
                            "/diagnostics/watch",
                            serialized.toByteArray(Charsets.UTF_8)
                        )
                        .addOnFailureListener { error ->
                            Log.w(tag, "Could not send accessibility snapshot to phone", error)
                        }
                }
            }
            .addOnFailureListener { error ->
                Log.w(tag, "Could not find connected phone for accessibility snapshot", error)
            }
    }
}
