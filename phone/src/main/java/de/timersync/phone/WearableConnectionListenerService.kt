package de.timersync.phone

import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/**
 * Retries pending diagnostic session controls when the companion Watch becomes reachable.
 * A targeted capability event avoids the deprecated blanket BIND_LISTENER registration.
 */
class WearableConnectionListenerService : WearableListenerService() {
    private val tag = "TimerSyncPhoneLink"

    override fun onCreate() {
        super.onCreate()
        DiagnosticLog.advertiseCapability(this, "phone")
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        super.onCapabilityChanged(capabilityInfo)
        if (capabilityInfo.name == DiagnosticLog.CAPABILITY_NAME) {
            retryPendingControls(capabilityInfo.nodes.toList())
        }
    }

    override fun onConnectedNodes(connectedNodes: List<Node>) {
        super.onConnectedNodes(connectedNodes)
        retryPendingControls(connectedNodes)
    }

    private fun retryPendingControls(connectedNodes: List<Node>) {
        if (connectedNodes.isEmpty()) return
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val sessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (sessionId.isBlank()) return

        val hasWatchReport = !prefs.getString("watch_session_report", null).isNullOrBlank()
        val operation = when {
            hasWatchReport && prefs.getString("diagnostic_watch_ack_status", "not_sent") != "confirmed" -> "ack"
            DiagnosticLog.isRecording(this) &&
                prefs.getBoolean("diagnostic_watch_start_pending", false) -> "start"
            !DiagnosticLog.isRecording(this) &&
                prefs.getBoolean("diagnostic_waiting_watch", false) && !hasWatchReport -> "stop"
            else -> return
        }

        connectedNodes.forEach { node ->
            val sentAt = System.currentTimeMillis()
            val sentElapsed = SystemClock.elapsedRealtime()
            if (operation == "start") {
                prefs.edit()
                    .putLong("diagnostic_phone_start_sent_epoch_ms", sentAt)
                    .putLong("diagnostic_phone_start_sent_elapsed_ms", sentElapsed)
                    .apply()
            }
            val payload = if (operation == "ack") {
                JSONObject()
                    .put("sessionId", sessionId)
                    .put("status", "received")
                    .put("phoneReceivedAtEpochMs", sentAt)
                    .put("retryReason", "wearable_capability_reachable")
                    .toString()
            } else {
                JSONObject()
                    .put("operation", operation)
                    .put("sessionId", sessionId)
                    .put("phoneSentEpochMs", sentAt)
                    .put("phoneElapsedRealtimeMs", sentElapsed)
                    .put("retryReason", "wearable_capability_reachable")
                    .toString()
            }
            val messagePath = if (operation == "ack") "/diagnostics/watch/ack" else "/diagnostics/control"
            DiagnosticLog.record(
                this, "phone",
                "Diagnosedaten '" + operation + "' nach Verfügbarkeit der Watch erneut an " + node.displayName + " gesendet",
                type = "diagnostic_transport", action = operation, result = "reconnect_retry"
            )
            Wearable.getMessageClient(this)
                .sendMessage(node.id, messagePath, payload.toByteArray(Charsets.UTF_8))
                .addOnSuccessListener {
                    if (operation == "ack") {
                        prefs.edit().putString("diagnostic_watch_ack_status", "sent").commit()
                    }
                    DiagnosticLog.record(
                        this, "phone", "Diagnosedaten '" + operation + "' nach Wiederverbindung übertragen",
                        type = "diagnostic_transport", action = operation, result = "sent"
                    )
                }
                .addOnFailureListener { error ->
                    if (operation == "ack") {
                        prefs.edit().putString("diagnostic_watch_ack_status", "failed").commit()
                    }
                    DiagnosticLog.record(
                        this, "phone", "Erneute Diagnoseübertragung fehlgeschlagen: " + error.javaClass.simpleName,
                        type = "diagnostic_transport", action = operation, result = "failed",
                        detail = error.message ?: ""
                    )
                    Log.e(tag, "Could not retry diagnostic control", error)
                }
        }
    }
}
