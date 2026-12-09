package de.timersync.phone

import android.os.SystemClock
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONObject

/**
 * Retries pending diagnostic session controls when the companion Watch becomes reachable.
 * A targeted capability lookup avoids sending diagnostic traffic to unrelated Wearable nodes.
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
        Wearable.getCapabilityClient(this)
            .getCapability(DiagnosticLog.CAPABILITY_NAME, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { capability ->
                retryPendingControls(capability.nodes.toList())
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "phone",
                    "Timer-Sync-Gegenstelle konnte nicht ermittelt werden: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "capability_lookup", result = "failed",
                    detail = error.message ?: ""
                )
                Log.w(tag, "Could not resolve Timer Sync companion capability", error)
            }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        val raw = String(messageEvent.data, Charsets.UTF_8)
        when (messageEvent.path) {
            "/diagnostics/watch/final" -> receiveWatchFinalReport(messageEvent.sourceNodeId, raw)
            "/diagnostics/watch/ack_confirmed" -> receiveWatchAckConfirmation(raw)
            "/diagnostics/watch/status" -> receiveWatchStatus(raw)
        }
    }

    private fun receiveWatchFinalReport(sourceNodeId: String, raw: String) {
        val report = runCatching { JSONObject(raw) }.getOrNull()
        val reportSessionId = report?.optString("sessionId").orEmpty()
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val currentSessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (report == null || reportSessionId.isBlank() || reportSessionId != currentSessionId) {
            DiagnosticLog.record(
                this, "phone", "Watch-Abschlussbericht durch Hintergrunddienst wegen Sitzungsabweichung verworfen",
                type = "diagnostic_transport", action = "final_report", result = "session_mismatch"
            )
            return
        }

        val alreadyConfirmed = prefs.getString("diagnostic_watch_ack_status", "") == "confirmed"
        val editor = prefs.edit()
            .putString("watch_session_report", raw)
            .putBoolean("diagnostic_waiting_watch", false)
            .putBoolean("diagnostic_watch_start_pending", false)
        if (!alreadyConfirmed) editor.putString("diagnostic_watch_ack_status", "pending")
        val stored = editor.commit()
        DiagnosticLog.record(
            this, "phone", "Watch-Abschlussbericht vom Hintergrunddienst empfangen",
            type = "diagnostic_transport", action = "final_report",
            result = if (stored) "persisted" else "persist_failed",
            detail = "bytes=" + raw.toByteArray(Charsets.UTF_8).size +
                ", events=" + (report.optJSONArray("events")?.length() ?: 0)
        )
        if (!stored) return

        val ack = JSONObject()
            .put("sessionId", reportSessionId)
            .put("status", "received")
            .put("phoneReceivedAtEpochMs", System.currentTimeMillis())
            .put("reportBytes", raw.toByteArray(Charsets.UTF_8).size)
            .toString()
        Wearable.getMessageClient(this)
            .sendMessage(sourceNodeId, "/diagnostics/watch/ack", ack.toByteArray(Charsets.UTF_8))
            .addOnSuccessListener {
                if (prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                    prefs.edit().putString("diagnostic_watch_ack_status", "sent").commit()
                }
                DiagnosticLog.record(
                    this, "phone", "Watch-ACK vom Hintergrunddienst übertragen",
                    type = "diagnostic_transport", action = "final_report_ack", result = "sent"
                )
            }
            .addOnFailureListener { error ->
                if (prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                    prefs.edit().putString("diagnostic_watch_ack_status", "failed").commit()
                }
                DiagnosticLog.record(
                    this, "phone", "Watch-ACK vom Hintergrunddienst fehlgeschlagen: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "final_report_ack", result = "failed",
                    detail = error.message ?: ""
                )
                Log.e(tag, "Could not acknowledge Watch diagnostic report", error)
            }
    }

    private fun receiveWatchAckConfirmation(raw: String) {
        val confirmation = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val confirmedSession = confirmation.optString("sessionId")
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val currentSession = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (confirmedSession.isBlank() || confirmedSession != currentSession) return
        prefs.edit()
            .putString("diagnostic_watch_ack_status", "confirmed")
            .putBoolean("diagnostic_watch_ack_confirmed", true)
            .putLong("diagnostic_watch_ack_confirmed_at", confirmation.optLong("watchConfirmedAtEpochMs", System.currentTimeMillis()))
            .commit()
        DiagnosticLog.record(
            this, "phone", "Watch hat den Empfangs-ACK für den Abschlussbericht bestätigt",
            type = "diagnostic_transport", action = "final_report_ack", result = "confirmed",
            detail = "sessionId=$confirmedSession"
        )
        DiagnosticLog.finishTransportCapture(this)
    }

    private fun receiveWatchStatus(raw: String) {
        val status = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val statusSessionId = status.optString("sessionId")
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val currentSessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (statusSessionId.isBlank() || statusSessionId != currentSessionId) return

        val editor = prefs.edit().putString("watch_diagnostic_status", raw)
        if (status.optString("status") == "recording") {
            val phoneSentEpoch = prefs.getLong("diagnostic_phone_start_sent_epoch_ms", 0L)
            val phoneSentElapsed = prefs.getLong("diagnostic_phone_start_sent_elapsed_ms", 0L)
            val phoneReceivedElapsed = SystemClock.elapsedRealtime()
            val watchEpoch = status.optLong("watchEpochMs", 0L)
            val watchElapsed = status.optLong("watchElapsedRealtimeMs", 0L)
            if (phoneSentEpoch > 0L && phoneSentElapsed > 0L &&
                phoneReceivedElapsed >= phoneSentElapsed && watchEpoch > 0L && watchElapsed > 0L) {
                val halfRoundTrip = (phoneReceivedElapsed - phoneSentElapsed) / 2L
                val phoneAnchorEpoch = phoneSentEpoch + halfRoundTrip
                val phoneAnchorElapsed = phoneSentElapsed + halfRoundTrip
                editor
                    .putLong("diagnostic_clock_anchor_phone_epoch_ms", phoneAnchorEpoch)
                    .putLong("diagnostic_clock_anchor_phone_elapsed_ms", phoneAnchorElapsed)
                    .putLong("diagnostic_clock_anchor_watch_elapsed_ms", watchElapsed)
                    .putLong("diagnostic_clock_offset_phone_minus_watch_ms", phoneAnchorEpoch - watchEpoch)
                    .putLong("diagnostic_clock_uncertainty_ms", halfRoundTrip)
            }
            editor.putBoolean("diagnostic_watch_start_pending", false)
        }
        editor.commit()
        DiagnosticLog.record(
            this, "phone", "Watch-Diagnose-Status vom Hintergrunddienst empfangen: " + status.optString("status"),
            type = "diagnostic_transport", action = "watch_status", result = status.optString("status"),
            detail = raw
        )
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
                    if (operation == "ack" &&
                        prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                        prefs.edit().putString("diagnostic_watch_ack_status", "sent").commit()
                    }
                    DiagnosticLog.record(
                        this, "phone", "Diagnosedaten '" + operation + "' nach Wiederverbindung übertragen",
                        type = "diagnostic_transport", action = operation, result = "sent"
                    )
                }
                .addOnFailureListener { error ->
                    if (operation == "ack" &&
                        prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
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
