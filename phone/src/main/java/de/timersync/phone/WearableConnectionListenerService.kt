package de.timersync.phone

import de.timersync.common.BackgroundHealth
import de.timersync.common.DiagnosticLog
import de.timersync.common.SyncProtocol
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
 * Receives the Watch's final diagnostic report (one small message) and retries
 * pending diagnostic session controls when the companion Watch becomes reachable.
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
        BackgroundHealth.ensureListenerBound(this, TimerNotificationListener::class.java, "phone", "Verbindung geändert")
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
                Log.w(tag, "Could not resolve Timer Sync companion capability", error)
            }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        // Self-healing on events, no polling: is the notification listener still bound?
        BackgroundHealth.ensureListenerBound(this, TimerNotificationListener::class.java, "phone", "Nachricht empfangen")
        val raw = String(messageEvent.data, Charsets.UTF_8)
        when (messageEvent.path) {
            SyncProtocol.PATH_DIAGNOSTIC_WATCH_FINAL -> receiveWatchFinalReport(messageEvent.sourceNodeId, raw)
            SyncProtocol.PATH_DIAGNOSTIC_WATCH_STATUS -> receiveWatchStatus(raw)
            SyncProtocol.PATH_TIMER_STATE -> {
                // Registered in the manifest, so a watch timer shows up as a notification
                // right away, also when the app process had been stopped.
                getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE).edit().putString("remote_state", raw).apply()
                WatchTimerNotification.update(this, raw)
            }
            SyncProtocol.PATH_TIMER_ENDED -> {
                DiagnosticLog.record(this, "phone", "Watch meldet: Timer abgelaufen")
                WatchTimerNotification.showEnded(this, raw)
            }
        }
    }

    private fun receiveWatchFinalReport(sourceNodeId: String, raw: String) {
        val report = runCatching { JSONObject(raw) }.getOrNull()
        val reportSessionId = report?.optString("sessionId").orEmpty()
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val currentSessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (report == null || reportSessionId.isBlank() || reportSessionId != currentSessionId) {
            DiagnosticLog.record(
                this, "phone", "Watch-Abschlussbericht wegen Sitzungsabweichung verworfen",
                type = "diagnostic_transport", action = "final_report", result = "session_mismatch"
            )
            return
        }

        val stored = prefs.edit()
            .putString("watch_session_report", raw)
            .putBoolean("diagnostic_waiting_watch", false)
            .putBoolean("diagnostic_watch_start_pending", false)
            .commit()
        if (!stored) {
            DiagnosticLog.record(
                this, "phone", "Watch-Abschlussbericht konnte nicht gespeichert werden",
                type = "diagnostic_transport", action = "final_report", result = "persist_failed"
            )
            return
        }

        // Acknowledge only after the report is stored. If this ACK is lost, the Watch
        // sends the cached report again after reconnecting; storing it twice is harmless.
        val ack = JSONObject()
            .put("sessionId", reportSessionId)
            .put("status", "received")
            .toString()
        Wearable.getMessageClient(this)
            .sendMessage(sourceNodeId, SyncProtocol.PATH_DIAGNOSTIC_WATCH_ACK, ack.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "phone", "Watch-Bericht-ACK fehlgeschlagen: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "final_report_ack", result = "failed",
                    detail = error.message ?: ""
                )
            }
    }

    private fun receiveWatchStatus(raw: String) {
        val status = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val statusSessionId = status.optString("sessionId")
        if (statusSessionId.isBlank() ||
            statusSessionId != prefs.getString("diagnostic_session_id", "").orEmpty()) return
        if (status.optString("status") != "recording") return

        // The Watch confirmed the start; use the round trip to align both clocks.
        val editor = prefs.edit().putBoolean("diagnostic_watch_start_pending", false)
        val phoneSentEpoch = prefs.getLong("diagnostic_phone_start_sent_epoch_ms", 0L)
        val phoneSentElapsed = prefs.getLong("diagnostic_phone_start_sent_elapsed_ms", 0L)
        val phoneReceivedElapsed = SystemClock.elapsedRealtime()
        val watchEpoch = status.optLong("watchEpochMs", 0L)
        val watchElapsed = status.optLong("watchElapsedRealtimeMs", 0L)
        if (phoneSentEpoch > 0L && phoneSentElapsed > 0L &&
            phoneReceivedElapsed >= phoneSentElapsed && watchEpoch > 0L && watchElapsed > 0L) {
            val halfRoundTrip = (phoneReceivedElapsed - phoneSentElapsed) / 2L
            val phoneAnchorEpoch = phoneSentEpoch + halfRoundTrip
            editor
                .putLong("diagnostic_clock_anchor_phone_epoch_ms", phoneAnchorEpoch)
                .putLong("diagnostic_clock_anchor_phone_elapsed_ms", phoneSentElapsed + halfRoundTrip)
                .putLong("diagnostic_clock_anchor_watch_elapsed_ms", watchElapsed)
                .putLong("diagnostic_clock_offset_phone_minus_watch_ms", phoneAnchorEpoch - watchEpoch)
                .putLong("diagnostic_clock_uncertainty_ms", halfRoundTrip)
        }
        editor.commit()
    }

    private fun retryPendingControls(connectedNodes: List<Node>) {
        if (connectedNodes.isEmpty()) return
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val sessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (sessionId.isBlank()) return

        val recording = DiagnosticLog.isRecording(this)
        val hasWatchReport = !prefs.getString("watch_session_report", null).isNullOrBlank()
        val operation = when {
            recording && prefs.getBoolean("diagnostic_watch_start_pending", false) -> "start"
            !recording && prefs.getBoolean("diagnostic_waiting_watch", false) && !hasWatchReport -> "stop"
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
            val payload = JSONObject()
                .put("operation", operation)
                .put("sessionId", sessionId)
                .put("phoneSentEpochMs", sentAt)
                .put("phoneElapsedRealtimeMs", sentElapsed)
                .toString()
            Wearable.getMessageClient(this)
                .sendMessage(node.id, SyncProtocol.PATH_DIAGNOSTIC_CONTROL, payload.toByteArray(Charsets.UTF_8))
                .addOnFailureListener { error ->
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
