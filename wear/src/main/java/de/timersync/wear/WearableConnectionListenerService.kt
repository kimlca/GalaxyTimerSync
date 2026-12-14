package de.timersync.wear

import de.timersync.common.BackgroundHealth
import de.timersync.common.SystemSettings
import de.timersync.common.DiagnosticLog
import de.timersync.common.LogTransfer
import de.timersync.common.SyncProtocol
import android.os.Build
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
 * Handles diagnostic session control in the background. The final report is a
 * single small message; it is cached and resent after reconnects until the
 * phone has stored and acknowledged it.
 */
class WearableConnectionListenerService : WearableListenerService() {
    private val tag = "TimerSyncWearLink"

    private companion object {
        const val MAX_REPORT_EVENTS = 40
        const val MAX_REPORT_BYTES = 40 * 1024
        const val MAX_SNAPSHOT_CHARS = 3_000
    }

    override fun onCreate() {
        super.onCreate()
        DiagnosticLog.advertiseCapability(this, "watch")
    }

    override fun onCapabilityChanged(capabilityInfo: CapabilityInfo) {
        super.onCapabilityChanged(capabilityInfo)
        BackgroundHealth.ensureListenerBound(this, TimerNotificationListener::class.java, "watch", "Verbindung geändert")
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
                Log.w(tag, "Could not resolve Timer Sync companion capability", error)
            }
    }

    override fun onMessageReceived(messageEvent: MessageEvent) {
        super.onMessageReceived(messageEvent)
        // Self-healing on events, no polling: is the notification listener still bound?
        BackgroundHealth.ensureListenerBound(this, TimerNotificationListener::class.java, "watch", "Nachricht empfangen")
        val raw = String(messageEvent.data, Charsets.UTF_8)
        when (messageEvent.path) {
            SyncProtocol.PATH_DIAGNOSTIC_CONTROL -> handleDiagnosticControl(messageEvent.sourceNodeId, raw)
            SyncProtocol.PATH_DIAGNOSTIC_WATCH_ACK -> receiveReportAck(raw)
            SyncProtocol.PATH_LOG_REQUEST -> sendPermanentLog(messageEvent.sourceNodeId, raw)
            SyncProtocol.PATH_TIMER_STATE -> receivePhoneTimerState(raw)
            SyncProtocol.PATH_TIMER_ENDED -> {
                DiagnosticLog.record(this, "watch", "Handy meldet: Timer abgelaufen")
                PhoneTimerNotification.showEnded(this, raw)
            }
        }
    }

    /**
     * Phone timer state. Registered in the manifest, so the mirror notification
     * appears right away, also when the watch app process had been stopped.
     */
    private fun receivePhoneTimerState(raw: String) {
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val previousStatus = statusOf(prefs.getString("remote_state", null))
        prefs.edit().putString("remote_state", raw).apply()
        // Only status changes are worth a diagnostic event.
        val status = statusOf(raw)
        if (status != previousStatus) {
            DiagnosticLog.record(this, "watch", "Handy-Timer-Daten empfangen: Status=$status")
        }
        PhoneTimerNotification.update(this, raw)
    }

    private fun statusOf(raw: String?): String =
        raw?.let { runCatching { JSONObject(it).optString("status") }.getOrNull() }
            .orEmpty()
            .ifBlank { "unbekannt" }

    private fun handleDiagnosticControl(sourceNodeId: String, raw: String) {
        val command = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val operation = command.optString("operation")
        val sessionId = command.optString("sessionId")
        if (sessionId.isBlank()) return

        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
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
                        this, "watch", "Diagnoseaufzeichnung gestartet; Vorpuffer=$buffered",
                        type = "diagnostic_session", action = "start", result = "started"
                    )
                }
                // The phone uses this reply to align both device clocks.
                val nowEpoch = System.currentTimeMillis()
                sendToNode(
                    sourceNodeId, SyncProtocol.PATH_DIAGNOSTIC_WATCH_STATUS,
                    JSONObject()
                        .put("sessionId", sessionId)
                        .put("status", "recording")
                        .put("watchEpochMs", nowEpoch)
                        .put("watchElapsedRealtimeMs", android.os.SystemClock.elapsedRealtime())
                        .toString()
                )
            }
            "stop" -> {
                val cached = prefs.getString("diagnostic_final_report", null)
                if (!cached.isNullOrBlank() &&
                    runCatching { JSONObject(cached).optString("sessionId") == sessionId }.getOrDefault(false)) {
                    if (!prefs.getBoolean("diagnostic_final_acknowledged", false)) {
                        sendFinalReport(cached, sourceNodeId)
                    }
                    return
                }

                val sessionMatched = DiagnosticLog.isRecording(this) &&
                    DiagnosticLog.sessionId(this) == sessionId
                val events = if (sessionMatched) {
                    DiagnosticLog.record(
                        this, "watch", "Diagnose-Stopp empfangen",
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
                sendFinalReport(buildReport(sessionId, events, sessionMatched).toString(), sourceNodeId)
            }
        }
    }

    /**
     * The phone asked for the watch's permanent log (diagnostics → copy log). The only
     * moment the watch sends it: no syncing in the background. Success is not logged.
     */
    private fun sendPermanentLog(sourceNodeId: String, raw: String) {
        runCatching {
            val requestId = runCatching { JSONObject(raw).optString("requestId") }.getOrDefault("")
            val packageInfo = packageManager.getPackageInfo(packageName, 0)
            val versionCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode
            else @Suppress("DEPRECATION") packageInfo.versionCode.toLong()
            val since = System.currentTimeMillis() - DiagnosticLog.RETENTION_MS
            val problems = DiagnosticLog.problemCount(this, since)
            val header = JSONObject()
                .put("requestId", requestId)
                .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
                .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                .put("appVersion", packageInfo.versionName ?: "unbekannt")
                .put("appVersionCode", versionCode)
                .put("notificationListenerAccess",
                    SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java))
                .put("background", BackgroundHealth.describe(this))
                .put("accessibilityObserverEnabled", isAccessibilityObserverEnabled())
                .put("errors", problems.errors)
                .put("warnings", problems.warnings)
                .put("createdAtEpochMs", System.currentTimeMillis())
            val bytes = LogTransfer.pack(header, DiagnosticLog.permanentEvents(this, "watch"))
            Wearable.getMessageClient(this)
                .sendMessage(sourceNodeId, SyncProtocol.PATH_LOG_WATCH, bytes)
                .addOnFailureListener { error ->
                    DiagnosticLog.record(
                        this, "watch", "Dauerprotokoll nicht gesendet", type = "diagnostic_transport",
                        action = SyncProtocol.PATH_LOG_WATCH, result = "send_failed",
                        detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                    )
                }
        }.onFailure { error ->
            DiagnosticLog.record(
                this, "watch", "Dauerprotokoll konnte nicht erstellt werden", type = "diagnostic_transport",
                action = SyncProtocol.PATH_LOG_WATCH, result = "failed",
                detail = error.javaClass.simpleName + ": " + (error.message ?: "")
            )
        }
    }

    /** Builds the small report; it is trimmed until it fits [MAX_REPORT_BYTES]. */
    private fun buildReport(
        sessionId: String,
        events: JSONArray,
        sessionMatched: Boolean
    ): JSONObject {
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val appVersionCode = if (Build.VERSION.SDK_INT >= 28) {
            packageInfo.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            packageInfo.versionCode.toLong()
        }
        val listenerEnabled = SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java)

        var kept = JSONArray()
        for (index in maxOf(0, events.length() - MAX_REPORT_EVENTS) until events.length()) {
            val event = events.optJSONObject(index) ?: continue
            kept.put(JSONObject()
                .put("time", event.optLong("time"))
                .put("elapsedRealtimeMs", event.optLong("elapsedRealtimeMs"))
                .put("device", event.optString("device"))
                .put("event", event.optString("event").take(120))
                .put("type", event.optString("type"))
                .put("action", event.optString("action"))
                .put("result", event.optString("result"))
                .put("detail", event.optString("detail").take(150)))
        }

        val report = JSONObject()
            .put("sessionId", sessionId)
            .put("device", "${Build.MANUFACTURER} ${Build.MODEL}")
            .put("android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            .put("appVersion", packageInfo.versionName ?: "unbekannt")
            .put("appVersionCode", appVersionCode)
            .put("notificationListenerAccess", listenerEnabled)
            .put(
                "notificationListenerBinding",
                when (BackgroundHealth.listenerState(this, TimerNotificationListener::class.java)) {
                    BackgroundHealth.ListenerState.CONNECTED -> "connected"
                    BackgroundHealth.ListenerState.NOT_CONNECTED -> "not connected"
                    BackgroundHealth.ListenerState.MISSING -> ""
                }
            )
            .put("background", BackgroundHealth.describe(this))
            .put("accessibilityObserverEnabled", isAccessibilityObserverEnabled())
            .put("accessibilityObserverSnapshot",
                compactSnapshot(SamsungTimerAccessibilityService.latestSnapshot(this)) ?: JSONObject.NULL)
            .put("eventsDropped", DiagnosticLog.sessionDroppedCount(this))
            .put("watchSessionMatched", sessionMatched)
            .put("createdAtEpochMs", System.currentTimeMillis())
        report.put("events", kept)

        while (report.toString().toByteArray(Charsets.UTF_8).size > MAX_REPORT_BYTES && kept.length() > 5) {
            val trimmed = JSONArray()
            for (index in kept.length() / 4 until kept.length()) trimmed.put(kept.get(index))
            kept = trimmed
            report.put("events", kept)
        }
        report.put("eventsTruncatedForTransfer", maxOf(0, events.length() - kept.length()))
        return report
    }

    private fun compactSnapshot(raw: String?): JSONObject? {
        if (raw.isNullOrBlank()) return null
        val parsed = runCatching { JSONObject(raw) }.getOrNull()
            ?: return JSONObject().put("raw", raw.take(MAX_SNAPSHOT_CHARS))
        if (parsed.toString().length <= MAX_SNAPSHOT_CHARS) return parsed

        val compact = JSONObject()
        listOf(
            "eventType", "rootAvailable", "nodeCount", "timerUi", "accessibilityTimerUi",
            "countdownDescription", "controlCandidates"
        ).forEach { key -> if (parsed.has(key)) compact.put(key, parsed.opt(key)) }
        compact.put("payloadReduced", true)
        return if (compact.toString().length <= MAX_SNAPSHOT_CHARS) compact else JSONObject()
            .put("payloadReduced", true)
            .put("eventType", parsed.optString("eventType"))
            .put("nodeCount", parsed.optInt("nodeCount"))
    }

    private fun isAccessibilityObserverEnabled(): Boolean {
        return SystemSettings.isAccessibilityServiceEnabled(this, SamsungTimerAccessibilityService::class.java)
    }

    private fun sendFinalReport(report: String, targetNodeId: String) {
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val sessionId = runCatching { JSONObject(report).optString("sessionId") }.getOrDefault("")
        if (sessionId.isBlank()) return
        val sameCachedReport = prefs.getString("diagnostic_final_report", null) == report
        if (sameCachedReport && prefs.getBoolean("diagnostic_final_acknowledged", false)) return

        val editor = prefs.edit().putString("diagnostic_final_report", report)
        if (!sameCachedReport) editor.putBoolean("diagnostic_final_acknowledged", false)
        if (!editor.commit()) {
            DiagnosticLog.record(
                this, "watch", "Watch-Abschlussbericht konnte nicht gespeichert werden",
                type = "diagnostic_transport", action = "final_report", result = "persist_failed"
            )
            return
        }
        sendToNode(targetNodeId, SyncProtocol.PATH_DIAGNOSTIC_WATCH_FINAL, report)
    }

    private fun receiveReportAck(raw: String) {
        val ackSession = runCatching { JSONObject(raw).optString("sessionId") }.getOrDefault("")
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val savedSession = prefs.getString("diagnostic_final_report", null)?.let {
            runCatching { JSONObject(it).optString("sessionId") }.getOrDefault("")
        }.orEmpty()
        if (ackSession.isBlank() || ackSession != savedSession) return

        if (prefs.edit().putBoolean("diagnostic_final_acknowledged", true).commit()) {
            DiagnosticLog.finishTransportCapture(this)
        }
    }

    /** Only failures are logged: successful transport must not fill the diagnostic log itself. */
    private fun sendToNode(nodeId: String, path: String, payload: String) {
        if (nodeId.isBlank()) return
        Wearable.getMessageClient(this)
            .sendMessage(nodeId, path, payload.toByteArray(Charsets.UTF_8))
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "watch", "Diagnoseübertragung fehlgeschlagen: $path",
                    type = "diagnostic_transport", action = path, result = "failed",
                    detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                )
                Log.e(tag, "Failed sending $path to node $nodeId", error)
            }
    }

    private fun resendUnacknowledgedReport(connectedNodes: List<Node>) {
        if (connectedNodes.isEmpty()) return
        val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        val report = prefs.getString("diagnostic_final_report", null) ?: return
        if (prefs.getBoolean("diagnostic_final_acknowledged", false)) return
        connectedNodes.forEach { node -> sendFinalReport(report, node.id) }
    }
}
