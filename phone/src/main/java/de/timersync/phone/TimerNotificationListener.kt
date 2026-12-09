package de.timersync.phone

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.google.android.gms.wearable.Wearable
import org.json.JSONArray
import org.json.JSONObject

class TimerNotificationListener : NotificationListenerService() {
    private val tag = "TimerSyncPhone"
    private val actions = mutableMapOf<String, PendingIntent>()

    override fun onCreate() {
        super.onCreate()
        recordEvent("Listener-Service erstellt")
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
        if (!isTimerPackage(sbn.packageName)) return
        val n = sbn.notification ?: return
        recordEvent("Timer-Benachrichtigung empfangen: Paket=${sbn.packageName}, ID=${sbn.id}, Key=${sbn.key}")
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
        val showChronometer = extras.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false)
        val countDown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN, false)
        val chronometerBase = n.`when`
        val remainingAtCapture = if (showChronometer && countDown && chronometerBase > 0L) {
            (chronometerBase - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        } else {
            -1L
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
        sendToWatch("/timer/state", data)
        recordEvent("Timer-Daten gespeichert und an Watch gesendet; Aktionen=${actionLabels.joinToString("|").ifBlank { "keine" }}")
        Log.i(tag, "Samsung Timer notification captured: $data")
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (!isTimerPackage(sbn.packageName)) return
        actions.clear()
        recordEvent("Timer-Benachrichtigung entfernt: Paket=${sbn.packageName}, ID=${sbn.id}, Key=${sbn.key}")
        val stopped = JSONObject().put("source", "phone").put("status", "notification_removed").put("postedAt", System.currentTimeMillis()).toString()
        getSharedPreferences("sync", Context.MODE_PRIVATE).edit().putString("local_state", stopped).apply()
        sendToWatch("/timer/state", stopped)
    }


    private fun recordEvent(message: String) {
        runCatching {
            val prefs = getSharedPreferences("sync", Context.MODE_PRIVATE)
            val events = runCatching { JSONArray(prefs.getString("diagnostic_events", "[]")) }
                .getOrElse { JSONArray() }
            events.put(JSONObject()
                .put("time", System.currentTimeMillis())
                .put("event", message))
            val trimmed = JSONArray()
            for (i in maxOf(0, events.length() - 20) until events.length()) {
                trimmed.put(events.getJSONObject(i))
            }
            prefs.edit().putString("diagnostic_events", trimmed.toString()).apply()
        }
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
