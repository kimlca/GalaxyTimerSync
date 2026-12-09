package de.timersync.wear

import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

/**
 * Retransmits the Watch's cached final report when the phone becomes reachable.
 * The report is retained until the phone acknowledges persistent receipt.
 */
class WearableConnectionListenerService : WearableListenerService() {
    private val tag = "TimerSyncWearLink"

    override fun onCreate() {
        super.onCreate()
        DiagnosticLog.advertiseCapability(this, "watch")
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        super.onCapabilityChanged(capabilityInfo)
        if (capabilityInfo.name == DiagnosticLog.CAPABILITY_NAME) {
            resendUnacknowledgedReport(capabilityInfo.nodes.toList())
        }
    }

    override fun onConnectedNodes(connectedNodes: List<Node>) {
        super.onConnectedNodes(connectedNodes)
        Wearable.getCapabilityClient(this)
            .getCapability(DiagnosticLog.CAPABILITY_NAME, CapabilityClient.FILTER_REACHABLE)
            .addOnSuccessListener { capability ->
                resendUnacknowledgedReport(capability.nodes.toList())
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "watch",
                    "Timer-Sync-Gegenstelle konnte nicht ermittelt werden: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "capability_lookup", result = "failed",
                    detail = error.message ?: ""
                )
                Log.w(tag, "Could not resolve Timer Sync companion capability", error)
            }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        if (messageEvent.path != "/diagnostics/watch/ack") return

        val ack = runCatching { org.json.JSONObject(String(messageEvent.data, Charsets.UTF_8)) }.getOrNull()
        val ackSession = ack?.optString("sessionId").orEmpty()
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val savedReport = prefs.getString("diagnostic_final_report", null)
        val savedSession = savedReport?.let {
            runCatching { org.json.JSONObject(it).optString("sessionId") }.getOrDefault("")
        }.orEmpty()
        if (ackSession.isBlank() || ackSession != savedSession) {
            DiagnosticLog.record(
                this, "watch", "Unpassende Diagnose-Empfangsbestätigung im Hintergrunddienst verworfen",
                type = "diagnostic_transport", action = "final_report_ack", result = "session_mismatch"
            )
            return
        }

        val acknowledgedAt = System.currentTimeMillis()
        val stored = prefs.edit()
            .putBoolean("diagnostic_final_acknowledged", true)
            .putLong("diagnostic_final_ack_at", acknowledgedAt)
            .commit()
        if (!stored) return
        DiagnosticLog.record(
            this, "watch", "Handy-ACK vom Hintergrunddienst gespeichert",
            type = "diagnostic_transport", action = "final_report_ack", result = "acknowledged",
            detail = "sessionId=$ackSession"
        )
        val confirmation = org.json.JSONObject()
            .put("sessionId", ackSession)
            .put("status", "acknowledged")
            .put("watchConfirmedAtEpochMs", acknowledgedAt)
            .toString()
        Wearable.getMessageClient(this)
            .sendMessage(
                messageEvent.sourceNodeId,
                "/diagnostics/watch/ack_confirmed",
                confirmation.toByteArray(Charsets.UTF_8)
            )
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "watch", "ACK-Bestätigung an Handy fehlgeschlagen: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "ack_confirmation", result = "failed",
                    detail = error.message ?: ""
                )
                Log.e(tag, "Could not confirm Watch report ACK", error)
            }
    }

    private fun resendUnacknowledgedReport(connectedNodes: List<Node>) {
        if (connectedNodes.isEmpty()) return
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val report = prefs.getString("diagnostic_final_report", null) ?: return
        if (prefs.getBoolean("diagnostic_final_acknowledged", false)) return

        connectedNodes.forEach { node ->
            DiagnosticLog.record(
                this, "watch", "Nicht bestätigter Diagnosebericht nach Wiederverbindung erneut gesendet",
                type = "diagnostic_transport", action = "final_report", result = "reconnect_retry",
                detail = node.displayName
            )
            Wearable.getMessageClient(this)
                .sendMessage(node.id, "/diagnostics/watch/final", report.toByteArray(Charsets.UTF_8))
                .addOnSuccessListener {
                    DiagnosticLog.record(
                        this, "watch", "Diagnosebericht nach Wiederverbindung übertragen",
                        type = "diagnostic_transport", action = "final_report", result = "sent"
                    )
                }
                .addOnFailureListener { error ->
                    DiagnosticLog.record(
                        this, "watch", "Erneute Watch-Berichtsübertragung fehlgeschlagen: " + error.javaClass.simpleName,
                        type = "diagnostic_transport", action = "final_report", result = "failed",
                        detail = error.message ?: ""
                    )
                    Log.e(tag, "Could not retry Watch diagnostic report", error)
                }
        }
    }
}
