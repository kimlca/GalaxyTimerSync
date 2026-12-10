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
            "/diagnostics/watch/chunk" -> receiveWatchReportChunk(messageEvent.sourceNodeId, raw)
            "/diagnostics/watch/final" -> receiveWatchFinalReport(messageEvent.sourceNodeId, raw)
            "/diagnostics/watch/ack_confirmed" -> receiveWatchAckConfirmation(raw)
            "/diagnostics/watch/status" -> receiveWatchStatus(raw)
        }
    }

    private fun receiveWatchReportChunk(sourceNodeId: String, raw: String) {
        val chunk = runCatching { JSONObject(raw) }.getOrNull()
        if (chunk == null) {
            DiagnosticLog.record(
                this, "phone", "Ungültiger Watch-Berichtsteil empfangen",
                type = "diagnostic_transport", action = "report_chunk", result = "invalid_json"
            )
            return
        }

        val sessionId = chunk.optString("sessionId")
        val transferId = chunk.optString("transferId")
        val index = chunk.optInt("index", -1)
        val total = chunk.optInt("total", 0)
        val reportSha = chunk.optString("reportSha256")
        val chunkSha = chunk.optString("chunkSha256")
        val payload = chunk.optString("payloadBase64")
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val currentSession = prefs.getString("diagnostic_session_id", "").orEmpty()

        if (sessionId.isBlank() || sessionId != currentSession ||
            transferId.isBlank() || reportSha.isBlank() ||
            total !in 1..DiagnosticReportChunkCodec.MAX_CHUNKS ||
            index !in 0 until total || payload.isBlank() ||
            payload.length > 16 * 1024) {
            DiagnosticLog.record(
                this, "phone", "Watch-Berichtsteil wegen ungültiger Sitzung oder Metadaten verworfen",
                type = "diagnostic_transport", action = "report_chunk", result = "invalid_metadata",
                detail = "session=$sessionId; index=$index; total=$total"
            )
            return
        }

        val decoded = DiagnosticReportChunkCodec.decodeAndVerifyChunk(payload, chunkSha)
        if (decoded == null || decoded.size > DiagnosticReportChunkCodec.CHUNK_BYTES) {
            DiagnosticLog.record(
                this, "phone", "Prüfsumme eines Watch-Berichtsteils stimmt nicht",
                type = "diagnostic_transport", action = "report_chunk", result = "chunk_checksum_failed",
                detail = "transferId=$transferId; index=$index"
            )
            sendChunkAcknowledgement(
                sourceNodeId, sessionId, transferId, index, "checksum_failed"
            )
            return
        }

        val metaKey = "watch_report_transfer_meta_${sessionId}_${transferId}"
        val chunkPrefix = "watch_report_chunk_${sessionId}_${transferId}_"
        val oldMeta = prefs.getString(metaKey, null)?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        if (oldMeta != null &&
            (oldMeta.optInt("total") != total || oldMeta.optString("reportSha256") != reportSha)) {
            DiagnosticLog.record(
                this, "phone", "Widersprüchliche Metadaten für Watch-Berichtstransfer erkannt",
                type = "diagnostic_transport", action = "report_chunk", result = "metadata_mismatch"
            )
            return
        }

        val chunkKey = chunkPrefix + index
        val stored = prefs.edit()
            .putString(metaKey, JSONObject()
                .put("sessionId", sessionId)
                .put("transferId", transferId)
                .put("total", total)
                .put("reportSha256", reportSha)
                .toString())
            .putString(chunkKey, payload)
            .commit()
        if (!stored) {
            DiagnosticLog.record(
                this, "phone", "Watch-Berichtsteil konnte nicht dauerhaft gespeichert werden",
                type = "diagnostic_transport", action = "report_chunk", result = "persist_failed",
                detail = "transferId=$transferId; index=$index"
            )
            return
        }

        sendChunkAcknowledgement(sourceNodeId, sessionId, transferId, index, "received")
        DiagnosticLog.record(
            this, "phone", "Watch-Berichtsteil gespeichert",
            type = "diagnostic_transport", action = "report_chunk", result = "persisted",
            detail = "transferId=$transferId; index=$index; total=$total; bytes=${decoded.size}"
        )

        val encodedParts = (0 until total).map { partIndex ->
            prefs.getString(chunkPrefix + partIndex, null)
        }
        if (encodedParts.any { it.isNullOrBlank() }) return

        val decodedParts = encodedParts.map { encoded ->
            runCatching {
                java.util.Base64.getDecoder().decode(encoded ?: "")
            }.getOrNull()
        }
        if (decodedParts.any { it == null || it.size > DiagnosticReportChunkCodec.CHUNK_BYTES }) {
            DiagnosticLog.record(
                this, "phone", "Gespeicherte Watch-Berichtsteile konnten nicht vollständig gelesen werden",
                type = "diagnostic_transport", action = "report_chunk", result = "stored_chunk_invalid"
            )
            return
        }

        val reportBytes = DiagnosticReportChunkCodec.assembleAndVerify(
            decodedParts.filterNotNull(), reportSha
        )
        if (reportBytes == null) {
            DiagnosticLog.record(
                this, "phone", "Gesamtprüfsumme des Watch-Berichts stimmt nicht",
                type = "diagnostic_transport", action = "final_report", result = "report_checksum_failed",
                detail = "transferId=$transferId; chunks=$total"
            )
            for (partIndex in 0 until total) {
                sendChunkAcknowledgement(
                    sourceNodeId, sessionId, transferId, partIndex, "checksum_failed"
                )
            }
            return
        }

        val reportRaw = String(reportBytes, Charsets.UTF_8)
        val report = runCatching { JSONObject(reportRaw) }.getOrNull()
        if (report == null || report.optString("sessionId") != sessionId) {
            DiagnosticLog.record(
                this, "phone", "Zusammengesetzter Watch-Bericht hat ungültige Sitzung oder JSON",
                type = "diagnostic_transport", action = "final_report", result = "invalid_report"
            )
            return
        }

        val alreadyConfirmed = prefs.getString("diagnostic_watch_ack_status", "") == "confirmed"
        val finalStored = prefs.edit()
            .putString("watch_session_report", reportRaw)
            .putBoolean("diagnostic_waiting_watch", false)
            .putBoolean("diagnostic_watch_start_pending", false)
            .putString("diagnostic_watch_ack_status", if (alreadyConfirmed) "confirmed" else "pending")
            .putInt("watch_report_received_chunk_count", total)
            .putInt("watch_report_received_bytes", reportBytes.size)
            .commit()
        if (!finalStored) {
            DiagnosticLog.record(
                this, "phone", "Zusammengesetzter Watch-Abschlussbericht konnte nicht gespeichert werden",
                type = "diagnostic_transport", action = "final_report", result = "persist_failed"
            )
            return
        }

        // All chunks and the complete report are now on disk. Only now send the final report ACK.
        val ack = JSONObject()
            .put("sessionId", sessionId)
            .put("status", "received")
            .put("phoneReceivedAtEpochMs", System.currentTimeMillis())
            .put("reportBytes", reportBytes.size)
            .put("transferId", transferId)
            .put("chunkCount", total)
            .toString()
        Wearable.getMessageClient(this)
            .sendMessage(sourceNodeId, "/diagnostics/watch/ack", ack.toByteArray(Charsets.UTF_8))
            .addOnSuccessListener {
                if (prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                    prefs.edit().putString("diagnostic_watch_ack_status", "sent").commit()
                }
                DiagnosticLog.record(
                    this, "phone", "Vollständiger Watch-Bericht gespeichert; finaler ACK gesendet",
                    type = "diagnostic_transport", action = "final_report_ack", result = "sent",
                    detail = "transferId=$transferId; chunks=$total; bytes=${reportBytes.size}"
                )
            }
            .addOnFailureListener { error ->
                if (prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                    prefs.edit().putString("diagnostic_watch_ack_status", "failed").commit()
                }
                DiagnosticLog.record(
                    this, "phone", "Finaler Watch-Bericht-ACK fehlgeschlagen: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "final_report_ack", result = "failed",
                    detail = error.message ?: ""
                )
                Log.e(tag, "Could not acknowledge chunked Watch diagnostic report", error)
            }

        // Remove temporary chunk storage only after the complete report has been persisted.
        val cleanup = prefs.edit().remove(metaKey)
        for (partIndex in 0 until total) cleanup.remove(chunkPrefix + partIndex)
        cleanup.commit()
        Log.i(tag, "Received Watch report $transferId in $total verified chunks")
    }

    private fun sendChunkAcknowledgement(
        nodeId: String,
        sessionId: String,
        transferId: String,
        index: Int,
        status: String
    ) {
        val payload = JSONObject()
            .put("sessionId", sessionId)
            .put("transferId", transferId)
            .put("index", index)
            .put("status", status)
            .put("time", System.currentTimeMillis())
            .toString()
        Wearable.getMessageClient(this)
            .sendMessage(nodeId, "/diagnostics/watch/chunk_ack", payload.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "phone", "Berichtsteil-ACK konnte nicht an Watch gesendet werden",
                    type = "diagnostic_transport", action = "report_chunk_ack", result = "send_failed",
                    detail = "index=$index; " + (error.message ?: error.javaClass.simpleName)
                )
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
            .putInt("watch_report_received_chunk_count", 0)
            .putInt("watch_report_received_bytes", raw.toByteArray(Charsets.UTF_8).size)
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
