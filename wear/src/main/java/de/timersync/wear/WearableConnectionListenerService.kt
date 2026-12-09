package de.timersync.wear

import android.util.Log
import com.google.android.gms.wearable.CapabilityInfo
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
        resendUnacknowledgedReport(connectedNodes)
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
