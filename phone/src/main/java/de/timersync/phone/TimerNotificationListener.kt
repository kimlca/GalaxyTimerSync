package de.timersync.phone

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

class TimerNotificationListener : NotificationListenerService() {
    private val tag = "TimerSyncPhone"
    private val actions = mutableMapOf<String, PendingIntent>()

    override fun onCreate() {
        super.onCreate()
        Wearable.getMessageClient(this).addListener { message ->
            when (message.path) {
                "/timer/command" -> runCatching {
                    val command = String(message.data, Charsets.UTF_8)
                    val pending = actions.entries.firstOrNull { (label, _) -> matches(command, label) }?.value
                    if (pending != null) pending.send() else Log.w(tag, "No matching Samsung Timer action for $command")
                }
                "/timer/state" -> getSharedPreferences("sync", Context.MODE_PRIVATE).edit()
                    .putString("remote_state", String(message.data, Charsets.UTF_8)).apply()
            }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        // Re-read notifications that are already active when the listener reconnects.
        activeNotifications?.forEach { onNotificationPosted(it) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        val n = sbn.notification ?: return
        actions.clear()
        val actionLabels = mutableListOf<String>()
        n.actions?.forEach { action ->
            val label = action.title?.toString().orEmpty()
            if (label.isNotBlank() && action.actionIntent != null) {
                actions[label] = action.actionIntent
                actionLabels += label
            }
        }
        val extras = n.extras
        val data = JSONObject().apply {
            put("source", "phone")
            put("package", sbn.packageName)
            put("title", extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty())
            put("text", extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty())
            put("bigText", extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty())
            put("subText", extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty())
            put("when", n.`when`)
            put("usesChronometer", n.extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false))
            put("chronometerCountDown", n.extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false))
            put("actions", actionLabels.joinToString(" | "))
            put("postedAt", System.currentTimeMillis())
        }.toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", data).apply()
        sendToWatch("/timer/state", data)
        Log.i(tag, "Samsung Timer notification captured: $data")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        actions.clear()
        val stopped = JSONObject().put("source", "phone").put("status", "notification_removed").put("postedAt", System.currentTimeMillis()).toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", stopped).apply()
        sendToWatch("/timer/state", stopped)
    }

    private fun sendToWatch(path: String, payload: String) {
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node -> Wearable.getMessageClient(this).sendMessage(node.id, path, payload.toByteArray(Charsets.UTF_8)) }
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
