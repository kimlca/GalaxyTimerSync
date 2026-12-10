package de.timersync.wear

import android.os.Build
import android.provider.Settings
import android.util.Log
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.CapabilityInfo
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Node
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import org.json.JSONArray
import org.json.JSONObject

/**
 * Handles diagnostic session control in the background and retransmits reports
 * until the phone has durably stored and acknowledged them.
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
        val raw = String(messageEvent.data, Charsets.UTF_8)
        when (messageEvent.path) {
            "/diagnostics/control" -> handleDiagnosticControl(messageEvent.sourceNodeId, raw)
            "/diagnostics/watch/chunk_ack" -> receiveChunkAck(messageEvent.sourceNodeId, raw)
            "/diagnostics/watch/ack" -> receiveReportAck(messageEvent, raw)
        }
    }

    private fun handleDiagnosticControl(sourceNodeId: String, raw: String) {
        val command = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val operation = command.optString("operation")
        val sessionId = command.optString("sessionId")
        if (sessionId.isBlank()) return

        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        when (operation) {
            "start" -> {
                val alreadyRecording = DiagnosticLog.isRecording(this) &&
                    DiagnosticLog.sessionId(this) == sessionId
                val buffered = if (alreadyRecording) {
                    DiagnosticLog.sessionEvents(this).length()
                } else {
                    DiagnosticLog.start(this, sessionId)
                }
                if (!alreadyRecording) {
                    DiagnosticLog.record(
                        this, "watch", "Diagnoseaufzeichnung vom Hintergrunddienst gestartet; Vorpuffer=$buffered",
                        type = "diagnostic_session", action = "start", result = "started"
                    )
                }
                val nowEpoch = System.currentTimeMillis()
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                sendToNode(
                    sourceNodeId, "/diagnostics/watch/status",
                    JSONObject()
                        .put("sessionId", sessionId)
                        .put("status", "recording")
                        .put("bufferedEvents", buffered)
                        .put("watchEpochMs", nowEpoch)
                        .put("watchElapsedRealtimeMs", nowElapsed)
                        .put("time", nowEpoch)
                        .toString()
                )
            }
            "stop" -> {
                DiagnosticLog.record(
                    this, "watch", "Diagnose-Stopp vom Handy empfangen",
                    type = "diagnostic_transport", action = "stop", result = "received",
                    detail = "sessionId=$sessionId"
                )
                sendToNode(
                    sourceNodeId, "/diagnostics/watch/status",
                    JSONObject()
                        .put("sessionId", sessionId)
                        .put("status", "stop_received")
                        .put("time", System.currentTimeMillis())
                        .toString()
                )
                val cached = prefs.getString("diagnostic_final_report", null)
                if (!cached.isNullOrBlank() &&
                    runCatching { JSONObject(cached).optString("sessionId") == sessionId }.getOrDefault(false)) {
                    if (prefs.getBoolean("diagnostic_final_acknowledged", false)) {
                        DiagnosticLog.record(
                            this, "watch", "Abschlussbericht für diese Sitzung ist bereits bestätigt",
                            type = "diagnostic_transport", action = "final_report", result = "already_acknowledged"
                        )
                        return
                    }
                    DiagnosticLog.record(
                        this, "watch", "Abschlussbericht erneut angefordert; gespeicherten Bericht sende ich erneut",
                        type = "diagnostic_transport", action = "final_report", result = "retry_requested"
                    )
                    sendFinalReport(cached, sourceNodeId)
                    return
                }

                val sessionMatched = DiagnosticLog.isRecording(this) &&
                    DiagnosticLog.sessionId(this) == sessionId
                val events = if (sessionMatched) {
                    DiagnosticLog.record(
                        this, "watch", "Diagnose-Stopp vom Handy empfangen",
                        type = "diagnostic_session", action = "stop", result = "received"
                    )
                    DiagnosticLog.stop(this)
                } else {
                    DiagnosticLog.record(
                        this, "watch", "Stop ohne passende Watch-Sitzung; rolling buffer wird verwendet",
                        type = "diagnostic_session", action = "stop", result = "session_mismatch"
                    )
                    DiagnosticLog.recentEvents(this)
                }
                val report = buildCompactSessionReport(sessionId, events, sessionMatched)
                sendFinalReport(report.toString(), sourceNodeId)
                sendToNode(
                    sourceNodeId, "/diagnostics/watch/status",
                    JSONObject()
                        .put("sessionId", sessionId)
                        .put("status", if (sessionMatched) "report_created" else "report_created_partial")
                        .put("eventCount", events.length())
                        .put("reportBytes", report.toString().toByteArray(Charsets.UTF_8).size)
                        .put("chunkCount", (report.toString().toByteArray(Charsets.UTF_8).size +
                            DiagnosticReportChunkCodec.CHUNK_BYTES - 1) / DiagnosticReportChunkCodec.CHUNK_BYTES)
                        .put("time", System.currentTimeMillis())
                        .toString()
                )
            }
        }
    }

    private fun buildCompactSessionReport(
        sessionId: String,
        events: JSONArray,
        sessionMatched: Boolean
    ): JSONObject {
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val appVersionCode = if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
        val listenerEnabled = Settings.Secure.getString(
            contentResolver, "enabled_notification_listeners"
        )?.contains(packageName) == true
        val localTimer = compactJsonPreference(prefs.getString("local_state", null), 5_000)
        val phoneTimer = compactJsonPreference(prefs.getString("remote_state", null), 5_000)
        val accessibility = compactJsonPreference(prefs.getString("accessibility_last_snapshot", null), 12_000)
        val compactEvents = JSONArray()
        val startAt = maxOf(0, events.length() - 100)
        for (index in startAt until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            compactEvents.put(JSONObject()
                .put("time", event.optLong("time"))
                .put("elapsedRealtimeMs", event.optLong("elapsedRealtimeMs"))
                .put("bootEpochMs", event.optLong("bootEpochMs"))
                .put("device", event.optString("device"))
                .put("event", event.optString("event").take(200))
                .put("type", event.optString("type"))
                .put("action", event.optString("action"))
                .put("result", event.optString("result"))
                .put("detail", event.optString("detail").take(250)))
        }

        return JSONObject()
            .put("sessionId", sessionId)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("appVersion", packageInfo.versionName ?: "unbekannt")
            .put("appVersionCode", appVersionCode)
            .put("notificationListenerAccess", listenerEnabled)
            .put("accessibilityObserverEnabled", isAccessibilityObserverEnabled())
            .put("accessibilityObserverSnapshot", accessibility ?: JSONObject.NULL)
            .put("sessionStartedAt", DiagnosticLog.sessionStartedAt(this))
            .put("sessionStoppedAt", DiagnosticLog.sessionStoppedAt(this))
            .put("localTimer", localTimer ?: JSONObject.NULL)
            .put("phoneTimer", phoneTimer ?: JSONObject.NULL)
            .put("lastPhoneCommandResult", prefs.getString("last_phone_command_result", null) ?: JSONObject.NULL)
            .put("lastPhoneCommandStateResult", prefs.getString("last_phone_command_state_result", null) ?: JSONObject.NULL)
            .put("lastWatchToPhoneCommandResult", prefs.getString("last_watch_to_phone_command_result", null) ?: JSONObject.NULL)
            .put("lastWatchToPhoneCommandStateResult", prefs.getString("last_watch_to_phone_command_state_result", null) ?: JSONObject.NULL)
            .put("events", compactEvents)
            .put("eventsTruncatedForTransfer", maxOf(0, events.length() - compactEvents.length()))
            .put("eventsDropped", DiagnosticLog.sessionDroppedCount(this))
            .put("watchSessionMatched", sessionMatched)
            .put("diagnosticNote", if (sessionMatched) {
                "Watch-Sitzung regulär beendet; Abschlussbericht vom Hintergrunddienst erstellt."
            } else {
                "Keine passende Watch-Start-Sitzung; begrenzter Ereignispuffer verwendet."
            })
            .put("createdAtEpochMs", System.currentTimeMillis())
    }

    private fun compactJsonPreference(raw: String?, maxChars: Int): JSONObject? {
        if (raw.isNullOrBlank()) return null
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return JSONObject()
            .put("raw", raw.take(maxChars))
        val encoded = parsed.toString()
        if (encoded.length <= maxChars) return parsed

        val compact = JSONObject()
        val keep = listOf(
            "source", "package", "status", "timerDisplayText", "timerChronometerRunning",
            "remainingAtCaptureMs", "capturedAtEpochMs", "remainingSource", "actions",
            "accessibilityTimerUi", "timerUi", "eventType", "eventClass", "rootAvailable",
            "nodeCount", "countdownDescription", "controlCandidates", "readOnly"
        )
        keep.forEach { key -> if (parsed.has(key)) compact.put(key, parsed.opt(key)) }
        compact.put("payloadReduced", true)
        return compact
    }

    private fun isAccessibilityObserverEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ).orEmpty()
        val component = android.content.ComponentName(this, SamsungTimerAccessibilityService::class.java)
            .flattenToString()
        return enabled.split(':').any { it.equals(component, ignoreCase = true) }
    }

    private fun sendFinalReport(rawReport: String, targetNodeId: String) {
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val report = rawReport
        val sessionId = runCatching { JSONObject(report).optString("sessionId") }.getOrDefault("")
        if (sessionId.isBlank()) {
            DiagnosticLog.record(
                this, "watch", "Abschlussbericht hat keine Sitzungskennung",
                type = "diagnostic_transport", action = "final_report", result = "invalid_report"
            )
            return
        }
        val sameCachedReport = prefs.getString("diagnostic_final_report", null) == report
        val alreadyAcknowledged = sameCachedReport &&
            prefs.getBoolean("diagnostic_final_acknowledged", false)
        if (alreadyAcknowledged) {
            DiagnosticLog.record(
                this, "watch", "Watch-Abschlussbericht ist bereits bestätigt; kein erneuter Versand",
                type = "diagnostic_transport", action = "final_report", result = "already_acknowledged"
            )
            return
        }
        val editor = prefs.edit().putString("diagnostic_final_report", report)
        if (!sameCachedReport) editor.putBoolean("diagnostic_final_acknowledged", false)
        val stored = editor.commit()
        val bytes = report.toByteArray(Charsets.UTF_8)
        DiagnosticLog.record(
            this, "watch", "Watch-Abschlussbericht lokal gespeichert",
            type = "diagnostic_transport", action = "final_report",
            result = if (stored) "persisted" else "persist_failed",
            detail = "bytes=${bytes.size}; sessionId=$sessionId"
        )
        if (!stored) return
        if (bytes.size > DiagnosticReportChunkCodec.MAX_REPORT_BYTES) {
            DiagnosticLog.record(
                this, "watch", "Watch-Abschlussbericht überschreitet das sichere Übertragungslimit",
                type = "diagnostic_transport", action = "final_report", result = "too_large",
                detail = "bytes=${bytes.size}; limit=${DiagnosticReportChunkCodec.MAX_REPORT_BYTES}"
            )
            sendToNode(
                targetNodeId, "/diagnostics/watch/status",
                JSONObject().put("sessionId", sessionId).put("status", "report_too_large")
                    .put("reportBytes", bytes.size).toString()
            )
            return
        }

        val transfer = runCatching { DiagnosticReportChunkCodec.create(bytes) }.getOrElse { error ->
            DiagnosticLog.record(
                this, "watch", "Watch-Abschlussbericht konnte nicht in Übertragungsteile zerlegt werden",
                type = "diagnostic_transport", action = "final_report", result = "chunk_encode_failed",
                detail = error.javaClass.simpleName + ": " + (error.message ?: "")
            )
            return
        }
        val transferId = transfer.reportSha256.take(24)
        val ackKey = "diagnostic_final_acked_chunks_$transferId"
        val sameTransfer = prefs.getString("diagnostic_final_transfer_id", null) == transferId
        val acked = if (sameTransfer) {
            prefs.getStringSet(ackKey, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        } else {
            mutableSetOf()
        }
        val storedTransfer = prefs.edit()
            .putString("diagnostic_final_transfer_id", transferId)
            .putString("diagnostic_final_transfer_sha256", transfer.reportSha256)
            .putInt("diagnostic_final_transfer_total", transfer.chunks.size)
            .putStringSet(ackKey, acked)
            .commit()
        if (!storedTransfer) {
            DiagnosticLog.record(
                this, "watch", "Übertragungsstatus des Watch-Berichts konnte nicht gespeichert werden",
                type = "diagnostic_transport", action = "final_report", result = "transfer_state_persist_failed"
            )
            return
        }

        DiagnosticLog.record(
            this, "watch", "Watch-Abschlussbericht wird in bestätigten Einzelteilen übertragen",
            type = "diagnostic_transport", action = "final_report", result = "chunk_transfer_started",
            detail = "bytes=${bytes.size}; chunks=${transfer.chunks.size}; transferId=$transferId"
        )
        transfer.chunks.filterNot { acked.contains(it.index.toString()) }.forEach { chunk ->
            val packet = JSONObject()
                .put("sessionId", sessionId)
                .put("transferId", transferId)
                .put("index", chunk.index)
                .put("total", chunk.total)
                .put("reportSha256", chunk.reportSha256)
                .put("chunkSha256", chunk.chunkSha256)
                .put("payloadBase64", chunk.payloadBase64)
                .toString()
            sendToNode(targetNodeId, "/diagnostics/watch/chunk", packet)
        }
    }

    private fun receiveChunkAck(sourceNodeId: String, raw: String) {
        val ack = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val sessionId = ack.optString("sessionId")
        val transferId = ack.optString("transferId")
        val index = ack.optInt("index", -1)
        val status = ack.optString("status")
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val cached = prefs.getString("diagnostic_final_report", null)
        val cachedSession = cached?.let {
            runCatching { JSONObject(it).optString("sessionId") }.getOrDefault("")
        }.orEmpty()
        if (sessionId.isBlank() || sessionId != cachedSession ||
            transferId.isBlank() || transferId != prefs.getString("diagnostic_final_transfer_id", null)) {
            DiagnosticLog.record(
                this, "watch", "Unpassende Berichtsteil-Bestätigung verworfen",
                type = "diagnostic_transport", action = "report_chunk_ack", result = "session_or_transfer_mismatch"
            )
            return
        }
        val total = prefs.getInt("diagnostic_final_transfer_total", 0)
        if (index !in 0 until total) return
        val key = "diagnostic_final_acked_chunks_$transferId"
        val acked = prefs.getStringSet(key, mutableSetOf())?.toMutableSet() ?: mutableSetOf()
        if (status == "received") {
            acked.add(index.toString())
        } else {
            acked.remove(index.toString())
        }
        val saved = prefs.edit().putStringSet(key, acked).commit()
        DiagnosticLog.record(
            this, "watch",
            "Berichtsteil-Bestätigung $index/$total: $status",
            type = "diagnostic_transport", action = "report_chunk_ack", result = status,
            detail = "transferId=$transferId; persisted=$saved; acknowledged=${acked.size}/$total"
        )
        if (saved && acked.size == total) {
            DiagnosticLog.record(
                this, "watch", "Alle Watch-Berichtsteile wurden vom Handy dauerhaft bestätigt",
                type = "diagnostic_transport", action = "final_report", result = "all_chunks_acknowledged",
                detail = "transferId=$transferId"
            )
        } else if (saved && status != "received") {
            val now = System.currentTimeMillis()
            val lastRetry = prefs.getLong("diagnostic_final_chunk_retry_at", 0L)
            if (now - lastRetry >= 1_000L) {
                prefs.edit().putLong("diagnostic_final_chunk_retry_at", now).commit()
                cached?.let { sendFinalReport(it, sourceNodeId) }
            }
        }
    }

    private fun receiveReportAck(messageEvent: MessageEvent, raw: String) {
        val ack = runCatching { JSONObject(raw) }.getOrNull()
        val ackSession = ack?.optString("sessionId").orEmpty()
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val savedReport = prefs.getString("diagnostic_final_report", null)
        val savedSession = savedReport?.let {
            runCatching { JSONObject(it).optString("sessionId") }.getOrDefault("")
        }.orEmpty()
        if (ackSession.isBlank() || ackSession != savedSession) {
            DiagnosticLog.record(
                this, "watch", "Unpassende Diagnose-Empfangsbestätigung verworfen",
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
            this, "watch", "Handy-ACK gespeichert",
            type = "diagnostic_transport", action = "final_report_ack", result = "acknowledged",
            detail = "sessionId=$ackSession"
        )
        DiagnosticLog.finishTransportCapture(this)
        val confirmation = JSONObject()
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
            .addOnSuccessListener {
                DiagnosticLog.record(
                    this, "watch", "ACK-Bestätigung an Handy übertragen",
                    type = "diagnostic_transport", action = "ack_confirmation", result = "sent"
                )
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "watch", "ACK-Bestätigung an Handy fehlgeschlagen: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "ack_confirmation", result = "failed",
                    detail = error.message ?: ""
                )
                Log.e(tag, "Could not confirm Watch report ACK", error)
            }
    }

    private fun sendToNode(nodeId: String, path: String, payload: String) {
        if (nodeId.isBlank()) {
            Log.w(tag, "No target node for $path")
            DiagnosticLog.record(
                this, "watch", "Diagnosedaten nicht versendet: keine Ziel-Node",
                type = "diagnostic_transport", action = path, result = "no_target"
            )
            return
        }
        val bytes = payload.toByteArray(Charsets.UTF_8)
        Wearable.getMessageClient(this)
            .sendMessage(nodeId, path, bytes)
            .addOnSuccessListener {
                DiagnosticLog.record(
                    this, "watch", "Diagnosedaten übertragen: $path",
                    type = "diagnostic_transport", action = path, result = "sent",
                    detail = "bytes=${bytes.size}"
                )
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "watch", "Diagnosedaten-Übertragung fehlgeschlagen: $path",
                    type = "diagnostic_transport", action = path, result = "failed",
                    detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                )
                Log.e(tag, "Failed sending $path to node $nodeId", error)
            }
    }

    private fun resendUnacknowledgedReport(connectedNodes: List<Node>) {
        if (connectedNodes.isEmpty()) return
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val report = prefs.getString("diagnostic_final_report", null) ?: return
        if (prefs.getBoolean("diagnostic_final_acknowledged", false)) return

        connectedNodes.forEach { node ->
            DiagnosticLog.record(
                this, "watch", "Nicht vollständig bestätigter Diagnosebericht nach Wiederverbindung erneut übertragen",
                type = "diagnostic_transport", action = "final_report", result = "reconnect_retry",
                detail = node.displayName
            )
            sendFinalReport(report, node.id)
        }
    }
}
