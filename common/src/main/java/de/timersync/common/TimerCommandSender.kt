package de.timersync.common

import android.content.Context
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

/**
 * Sends a timer command (pause/resume/cancel) to the other device. Used by the
 * buttons in both apps and by the actions of the mirror notification, so every
 * command goes through the same path, preferences and diagnostic events.
 */
object TimerCommandSender {
    /** Which app sends: determines preference keys and diagnostic wording. */
    enum class Sender(
        val device: String,
        val statusKey: String,
        val resultKeys: List<String>,
        val target: String,
        val sentStatus: String,
        val noTargetStatus: String
    ) {
        PHONE(
            device = "phone",
            statusKey = "last_phone_to_watch_command_send_status",
            resultKeys = listOf("last_watch_command_result", "last_watch_command_state_result"),
            target = "Watch",
            sentStatus = "sent_to_watch",
            noTargetStatus = "no_watch_connected"
        ),
        WATCH(
            device = "watch",
            statusKey = "last_watch_to_phone_command_send_status",
            resultKeys = listOf("last_watch_to_phone_command_result", "last_watch_to_phone_command_state_result"),
            target = "Handy",
            sentStatus = "sent_to_phone",
            noTargetStatus = "no_phone_connected"
        )
    }

    /**
     * @param origin where the command was triggered, for the diagnostic log
     *   (e.g. "Handy-App", "Benachrichtigung").
     * @param onChange called on the main thread after each status update.
     */
    fun send(
        context: Context,
        sender: Sender,
        command: String,
        origin: String,
        onChange: () -> Unit = {}
    ) {
        val appContext = context.applicationContext
        val prefs = appContext.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        fun status(value: String, detail: String? = null) {
            val json = JSONObject()
                .put("command", command)
                .put("status", value)
                .put("time", System.currentTimeMillis())
            if (detail != null) json.put("detail", detail)
            prefs.edit().putString(sender.statusKey, json.toString()).apply()
            onChange()
        }

        prefs.edit().apply { sender.resultKeys.forEach { remove(it) } }.apply()
        status("sending")
        DiagnosticLog.record(
            appContext, sender.device, "Steuerung gedrückt ($origin): $command",
            type = "timer_control", action = command, result = "pressed"
        )
        Wearable.getNodeClient(appContext).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    DiagnosticLog.record(
                        appContext, sender.device,
                        "Timer-Befehl nicht übertragen: ${sender.target} nicht verbunden"
                    )
                    status(sender.noTargetStatus)
                }
                nodes.forEach { node ->
                    Wearable.getMessageClient(appContext)
                        .sendMessage(node.id, SyncProtocol.PATH_TIMER_COMMAND, command.toByteArray())
                        .addOnSuccessListener {
                            status(sender.sentStatus)
                            DiagnosticLog.record(
                                appContext, sender.device,
                                "Timer-Befehl '$command' an ${sender.target} gesendet"
                            )
                        }
                        .addOnFailureListener { error ->
                            status("send_failed", error.javaClass.simpleName)
                            DiagnosticLog.record(
                                appContext, sender.device,
                                "Timer-Befehl '$command' fehlgeschlagen: ${error.javaClass.simpleName}"
                            )
                        }
                }
            }
            .addOnFailureListener { error ->
                status("connection_lookup_failed", error.javaClass.simpleName)
                DiagnosticLog.record(
                    appContext, sender.device,
                    "${sender.target}-Verbindung fehlgeschlagen: ${error.javaClass.simpleName}"
                )
            }
    }

    /** Feedback for a command shown at most this long after it was sent. */
    private const val FEEDBACK_WINDOW_MS = 15_000L

    /**
     * Short line under the timer controls about the last command, or `null`
     * when there is nothing to say. Success needs no text: the timer display
     * itself changes. Only "on its way" and problems are reported.
     */
    fun feedback(context: Context, sender: Sender, nowEpochMs: Long): String? {
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        val sent = prefs.getString(sender.statusKey, null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        if (nowEpochMs - sent.optLong("time", 0L) !in 0L..FEEDBACK_WINDOW_MS) return null
        val results = sender.resultKeys.mapNotNull { key ->
            prefs.getString(key, null)?.let { runCatching { JSONObject(it).optString("status") }.getOrNull() }
        }
        return feedbackText(sent.optString("status"), results, sender)
    }

    /** Pure part of [feedback], unit-tested. */
    fun feedbackText(sendStatus: String, resultStatuses: List<String>, sender: Sender): String? = when {
        "no_timer" in resultStatuses -> if (sender == Sender.PHONE) {
            Lang.t("Auf der Watch läuft kein Timer mehr", "No timer is running on the watch any more")
        } else {
            Lang.t("Auf dem Handy läuft kein Timer mehr", "No timer is running on the phone any more")
        }
        "no_state_change_observed" in resultStatuses ->
            Lang.t("Keine Reaktion erkannt – bitte erneut versuchen", "No reaction seen – please try again")
        sendStatus == "sending" -> Lang.t("Wird gesendet …", "Sending …")
        sendStatus == sender.noTargetStatus ->
            if (sender == Sender.PHONE) Lang.t("Watch nicht verbunden", "Watch not connected")
            else Lang.t("Handy nicht verbunden", "Phone not connected")
        sendStatus == "send_failed" || sendStatus == "connection_lookup_failed" ->
            Lang.t("Senden fehlgeschlagen", "Sending failed")
        else -> null
    }
}
