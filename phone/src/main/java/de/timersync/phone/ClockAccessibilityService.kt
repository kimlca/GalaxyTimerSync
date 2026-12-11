package de.timersync.phone

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import de.timersync.common.ClockScreenParser
import de.timersync.common.DiagnosticLog
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerStateLogic
import org.json.JSONArray
import org.json.JSONObject

/**
 * Optional: reads Samsung Clock's timer screen while Clock is open. Samsung
 * removes its timer notifications then, so without this the watch would lose
 * the timer. Receives events of Samsung Clock only (see
 * res/xml/clock_accessibility_service.xml).
 *
 * Energy: the countdown changes the screen every second; content changes are
 * read at most every 0.9 s, and the listener is told only when the timer state
 * or the second shown changes.
 */
class ClockAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        private var active: ClockAccessibilityService? = null

        /** Set by TimerNotificationListener; called on the main thread. */
        @Volatile
        var onScreen: ((ClockScreenParser.Screen) -> Unit)? = null

        private const val CONTENT_EVENT_INTERVAL_MS = 900L
        private const val MAX_NODES = 300

        val isConnected: Boolean get() = active != null

        /** Whether Samsung Clock is the app in front; null without the service. Asked on demand. */
        fun clockInFront(): Boolean? = active?.let { service ->
            runCatching { service.rootInActiveWindow?.packageName == SyncProtocol.PHONE_TIMER_PACKAGE }
                .getOrDefault(false)
        }

        /** Taps the visible Clock button for [command]; false if Clock is not in front or has none. */
        fun click(command: String): Boolean = active?.clickInternal(command) ?: false
    }

    private var lastProcessedAt = 0L
    private var lastScreen: ClockScreenParser.Screen? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        active = this
        DiagnosticLog.record(this, "phone", "Bedienungshilfe für die Samsung-Uhr verbunden")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.packageName != SyncProtocol.PHONE_TIMER_PACKAGE) return
        val now = SystemClock.elapsedRealtime()
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED &&
            now - lastProcessedAt in 0L until CONTENT_EVENT_INTERVAL_MS
        ) return
        lastProcessedAt = now
        val root = rootInActiveWindow ?: return
        if (root.packageName != SyncProtocol.PHONE_TIMER_PACKAGE) return
        val nodes = collect(root)
        val screen = ClockScreenParser.parse(nodes)
        val previous = lastScreen
        if (previous == screen) return
        lastScreen = screen
        if (previous?.kind != screen.kind) {
            DiagnosticLog.record(
                this, "phone", "Samsung-Uhr-App: ${screen.describe()}",
                type = "timer_sync", action = "clock_accessibility", result = screen.kind.name.lowercase()
            )
            // For refining the parser after a device test: what the screen showed.
            getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE).edit()
                .putString("clock_accessibility_snapshot", snapshot(screen, nodes))
                .apply()
        }
        onScreen?.invoke(screen)
    }

    private fun collect(root: AccessibilityNodeInfo): List<ClockScreenParser.Node> {
        val result = mutableListOf<ClockScreenParser.Node>()
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        val bounds = Rect()
        while (queue.isNotEmpty() && result.size < MAX_NODES) {
            val node = queue.removeFirst()
            node.getBoundsInScreen(bounds)
            result += ClockScreenParser.Node(
                text = node.text?.toString().orEmpty(),
                description = node.contentDescription?.toString().orEmpty(),
                viewId = node.viewIdResourceName.orEmpty(),
                clickable = node.isClickable,
                selected = node.isSelected,
                heightPx = bounds.height()
            )
            for (index in 0 until node.childCount) node.getChild(index)?.let { queue.add(it) }
        }
        return result
    }

    private fun clickInternal(command: String): Boolean {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return false
        if (root.packageName != SyncProtocol.PHONE_TIMER_PACKAGE) return false
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        var visited = 0
        while (queue.isNotEmpty() && visited++ < MAX_NODES) {
            val node = queue.removeFirst()
            val label = node.text?.toString().orEmpty().ifBlank { node.contentDescription?.toString().orEmpty() }
            if (node.isClickable && label.isNotBlank() && TimerStateLogic.matchesCommand(command, label)) {
                return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            for (index in 0 until node.childCount) node.getChild(index)?.let { queue.add(it) }
        }
        return false
    }

    private fun snapshot(screen: ClockScreenParser.Screen, nodes: List<ClockScreenParser.Node>): String {
        val list = JSONArray()
        nodes.filter { it.label.isNotBlank() || it.viewId.isNotBlank() }.take(60).forEach {
            list.put(
                JSONObject()
                    .put("label", it.label.take(40))
                    .put("id", it.viewId.substringAfterLast('/'))
                    .put("clickable", it.clickable)
                    .put("selected", it.selected)
                    .put("h", it.heightPx)
            )
        }
        return JSONObject()
            .put("capturedAtEpochMs", System.currentTimeMillis())
            .put("screen", screen.describe())
            .put("nodes", list)
            .toString()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (active === this) active = null
        super.onDestroy()
    }
}
