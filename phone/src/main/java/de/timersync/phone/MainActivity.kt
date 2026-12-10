package de.timersync.phone

import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.view.WindowInsets
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var connection: TextView
    private lateinit var phoneCard: LinearLayout
    private lateinit var watchCard: LinearLayout
    private lateinit var debugView: TextView
    private lateinit var updateStatus: TextView
    private lateinit var diagnosticStatus: TextView
    private lateinit var diagnosticButton: Button
    private lateinit var commandStatus: TextView
    private lateinit var prefs: SharedPreferences
    private var phoneRemainingView: TextView? = null
    private var watchRemainingView: TextView? = null

    private val uiHandler = Handler(Looper.getMainLooper())
    private val countdownTicker = object : Runnable {
        override fun run() {
            updateRemainingCountdown(phoneRemainingView, prefs.getString("local_state", null))
            updateRemainingCountdown(watchRemainingView, prefs.getString("remote_state", null))
            uiHandler.postDelayed(this, 1_000L)
        }
    }

    private val backgroundColor = Color.rgb(13, 19, 30)
    private val surface = Color.rgb(25, 34, 49)
    private val muted = Color.rgb(157, 172, 193)
    private val bright = Color.rgb(241, 246, 255)
    private val accent = Color.rgb(42, 190, 239)
    private val green = Color.rgb(83, 210, 151)

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "local_state" || key == "remote_state") refresh()
        if (key == "last_watch_command_result" || key == "last_watch_command_state_result" ||
            key == "last_phone_to_watch_command_send_status") refreshControlStatus()
        if (key == "diagnostic_recording" || key == "diagnostic_waiting_watch" ||
            key == "watch_session_report" || key == "watch_diagnostic_status" ||
            key == "diagnostic_watch_ack_status" || key == "last_watch_command_result" ||
            key == "last_watch_command_state_result" || key == "last_phone_to_watch_command_send_status") {
            refreshDiagnosticControls()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("sync", MODE_PRIVATE)
        DiagnosticLog.advertiseCapability(this, "phone")

        // Android 15+ draws app content edge-to-edge. Apply system-bar insets
        // so the title and first card never sit underneath the status bar.
        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.setSystemBarsAppearance(
                0,
                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            )
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(24))
            setBackgroundColor(backgroundColor)
            setOnApplyWindowInsetsListener { view, insets ->
                val insetLeft: Int
                val insetTop: Int
                val insetRight: Int
                val insetBottom: Int
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val bars = insets.getInsets(WindowInsets.Type.systemBars())
                    insetLeft = bars.left
                    insetTop = bars.top
                    insetRight = bars.right
                    insetBottom = bars.bottom
                } else {
                    @Suppress("DEPRECATION")
                    run {
                        insetLeft = insets.systemWindowInsetLeft
                        insetTop = insets.systemWindowInsetTop
                        insetRight = insets.systemWindowInsetRight
                        insetBottom = insets.systemWindowInsetBottom
                    }
                }
                view.setPadding(
                    dp(20) + insetLeft,
                    dp(24) + insetTop,
                    dp(20) + insetRight,
                    dp(24) + insetBottom
                )
                insets
            }
        }

        root.addView(TextView(this).apply {
            text = "TIMER SYNC"
            textSize = 12f
            letterSpacing = 0.18f
            setTextColor(accent)
            typeface = Typeface.DEFAULT_BOLD
        })

        root.addView(TextView(this).apply {
            text = "Deine Timer"
            textSize = 30f
            setTextColor(bright)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, dp(4), 0, dp(14))
        })

        connection = TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(surface, 12)
        }
        root.addView(connection, matchWrap())

        root.addView(sectionTitle("SMARTPHONE"))
        phoneCard = timerCard()
        root.addView(phoneCard, matchWrap())

        root.addView(sectionTitle("HANDY-DIAGNOSE"))
        debugView = TextView(this).apply {
            text = "Noch keine Timer-Diagnosedaten vorhanden."
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(muted)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(surface, 14)
        }
        root.addView(debugView, matchWrap())
        root.addView(sectionTitle("DIAGNOSEAUFZEICHNUNG"))
        diagnosticStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(surface, 12)
        }
        root.addView(diagnosticStatus, matchWrap())
        diagnosticButton = actionButton("Diagnose starten") { toggleDiagnosticRecording() }
        root.addView(diagnosticButton, matchWrap())
        root.addView(actionButton("Gesamten Bericht kopieren") { copyDiagnosticReport() }, matchWrap())
        refreshDiagnosticControls()

        root.addView(sectionTitle("GALAXY WATCH"))
        watchCard = timerCard()
        root.addView(watchCard, matchWrap())

        root.addView(TextView(this).apply {
            text = "Steuerung"
            textSize = 18f
            setTextColor(bright)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(22), 0, dp(8))
        })

        root.addView(actionButton("Uhr-Timer pausieren") { sendCommand("pause") })
        root.addView(actionButton("Uhr-Timer fortsetzen") { sendCommand("resume") })
        root.addView(actionButton("Uhr-Timer abbrechen") { sendCommand("cancel") })
        commandStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(muted)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(surface, 12)
        }
        root.addView(commandStatus, matchWrap())

        updateStatus = TextView(this).apply {
            text = "Updates werden nur auf Knopfdruck gesucht."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(8), 0, dp(4))
        }
        root.addView(updateStatus, matchWrap())
        root.addView(actionButton("Nach Updates suchen") {
            ReleaseUpdater.check(this, "phone") { message -> updateStatus.text = message }
        })

        root.addView(Button(this).apply {
            text = "Benachrichtigungszugriff verwalten"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }, matchWrap())

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(root, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        refresh()
        refreshDiagnosticControls()
        val sessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (sessionId.isNotBlank() && DiagnosticLog.isRecording(this) &&
            prefs.getBoolean("diagnostic_watch_start_pending", false)) {
            sendDiagnosticControl("start", sessionId)
        } else if (sessionId.isNotBlank() && prefs.getBoolean("diagnostic_waiting_watch", false)) {
            sendDiagnosticControl("stop", sessionId)
        } else if (sessionId.isNotBlank() &&
            !prefs.getString("watch_session_report", null).isNullOrBlank() &&
            prefs.getString("diagnostic_watch_ack_status", "not_sent") != "confirmed") {
            sendDiagnosticAck(sessionId)
        }
        uiHandler.removeCallbacks(countdownTicker)
        uiHandler.post(countdownTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(countdownTicker)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onPause()
    }

    private fun refresh() {
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        )?.contains(packageName) == true

        connection.text = if (enabled) "●  Benachrichtigungszugriff aktiv" else "○  Benachrichtigungszugriff fehlt"
        connection.setTextColor(if (enabled) green else Color.rgb(255, 183, 91))

        val localState = prefs.getString("local_state", null)
        renderCard(phoneCard, localState, "Noch kein Handy-Timer erkannt")
        renderCard(watchCard, prefs.getString("remote_state", null), "Noch kein Timer von der Uhr empfangen")
        debugView.text = if (localState.isNullOrBlank()) {
            "Noch keine Timer-Benachrichtigung empfangen."
        } else {
            runCatching { JSONObject(localState).toString(2) }.getOrElse { localState }
        }
        refreshControlStatus()
    }

    private fun toggleDiagnosticRecording() {
        when {
            DiagnosticLog.isRecording(this) -> stopDiagnosticRecording()
            prefs.getBoolean("diagnostic_waiting_watch", false) &&
                prefs.getString("watch_session_report", null).isNullOrBlank() ->
                requestWatchFinalReportAgain()
            else -> startDiagnosticRecording()
        }
    }

    private fun startDiagnosticRecording() {
        val pendingReport = prefs.getString("watch_session_report", null)
        if (prefs.getBoolean("diagnostic_waiting_watch", false) && pendingReport.isNullOrBlank()) {
            requestWatchFinalReportAgain()
            Toast.makeText(this, "Die Watch-Antwort steht noch aus. Die Anforderung wird erneut gesendet.", Toast.LENGTH_LONG).show()
            return
        }
        val previousReport = prefs.getString("watch_session_report", null)
        val previousAck = prefs.getString("diagnostic_watch_ack_status", "not_sent")
        if (!previousReport.isNullOrBlank() && previousAck != "confirmed") {
            val previousSessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
            if (previousSessionId.isNotBlank()) sendDiagnosticAck(previousSessionId)
            Toast.makeText(
                this,
                "Der vorherige Watch-Bericht ist noch nicht endgültig quittiert. Ich sichere ihn zuerst.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        val sessionId = "phone-" + System.currentTimeMillis()
        prefs.edit()
            .remove("watch_session_report")
            .remove("watch_diagnostic")
            .remove("watch_diagnostic_status")
            .remove("diagnostic_watch_status")
            .remove("diagnostic_watch_ack_status")
            .remove("watch_report_received_chunk_count")
            .remove("watch_report_received_bytes")
            .remove("diagnostic_watch_ack_confirmed")
            .remove("diagnostic_watch_ack_confirmed_at")
            .putBoolean("diagnostic_waiting_watch", false)
            .putBoolean("diagnostic_watch_start_pending", true)
            .putString("diagnostic_session_id", sessionId)
            .apply()
        val buffered = DiagnosticLog.start(this, sessionId)
        DiagnosticLog.record(
            this, "phone", "Diagnoseaufzeichnung auf dem Handy gestartet; Vorpuffer=" + buffered + " Ereignisse",
            type = "diagnostic_session", action = "start", result = "started"
        )
        sendDiagnosticControl("start", sessionId)
        refreshDiagnosticControls()
        Toast.makeText(this, "Diagnose gestartet – Watch wird eingebunden", Toast.LENGTH_SHORT).show()
    }

    private fun stopDiagnosticRecording() {
        DiagnosticLog.record(
            this, "phone", "Stopp angefordert; warte auf Watch-Abschlussbericht",
            type = "diagnostic_session", action = "stop", result = "requested"
        )
        DiagnosticLog.stop(this)
        prefs.edit().putBoolean("diagnostic_waiting_watch", true).apply()
        requestWatchFinalReportAgain(showToast = false)
        refreshDiagnosticControls()
        Toast.makeText(this, "Aufzeichnung beendet – Watch-Abschlussbericht wird angefordert", Toast.LENGTH_LONG).show()
    }

    private fun requestWatchFinalReportAgain(showToast: Boolean = true) {
        val sessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (sessionId.isBlank()) {
            Toast.makeText(this, "Keine aktive Diagnose-Sitzung gefunden.", Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putBoolean("diagnostic_waiting_watch", true).apply()
        DiagnosticLog.record(
            this, "phone", "Watch-Abschlussbericht erneut angefordert",
            type = "diagnostic_transport", action = "stop", result = "retry_requested"
        )
        sendDiagnosticControl("stop", sessionId)
        refreshDiagnosticControls()
        if (showToast) {
            Toast.makeText(this, "Stopp-Anforderung erneut an die Watch gesendet.", Toast.LENGTH_LONG).show()
        }
    }

    private fun sendDiagnosticControl(operation: String, sessionId: String) {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    DiagnosticLog.record(this, "phone", "Diagnosebefehl '" + operation + "' nicht gesendet: keine verbundene Watch")
                    runOnUiThread { refreshDiagnosticControls() }
                    return@addOnSuccessListener
                }
                nodes.forEach { node ->
                    val phoneSentAt = System.currentTimeMillis()
                    val phoneSentElapsed = android.os.SystemClock.elapsedRealtime()
                    if (operation == "start") {
                        prefs.edit()
                            .putLong("diagnostic_phone_start_sent_epoch_ms", phoneSentAt)
                            .putLong("diagnostic_phone_start_sent_elapsed_ms", phoneSentElapsed)
                            .apply()
                    }
                    val payload = JSONObject()
                        .put("operation", operation)
                        .put("sessionId", sessionId)
                        .put("phoneSentEpochMs", phoneSentAt)
                        .put("phoneElapsedRealtimeMs", phoneSentElapsed)
                        .toString()
                    DiagnosticLog.record(
                        this, "phone", "Diagnosebefehl '" + operation + "' an Watch " + node.displayName + " gesendet",
                        type = "diagnostic_transport", action = operation, result = "sent"
                    )
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, "/diagnostics/control", payload.toByteArray(Charsets.UTF_8))
                        .addOnSuccessListener {
                            DiagnosticLog.record(this, "phone", "Diagnosebefehl '" + operation + "' an Watch übertragen")
                        }
                        .addOnFailureListener { error ->
                            DiagnosticLog.record(this, "phone", "Diagnosebefehl '" + operation + "' fehlgeschlagen: " + error.javaClass.simpleName + ": " + (error.message ?: "keine Details"))
                            runOnUiThread { refreshDiagnosticControls() }
                        }
                }
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(this, "phone", "Watch-Verbindung für Diagnosebefehl '" + operation + "' nicht verfügbar: " + error.javaClass.simpleName)
                runOnUiThread { refreshDiagnosticControls() }
            }
    }

    private fun sendDiagnosticAck(sessionId: String) {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    DiagnosticLog.record(
                        this, "phone", "Watch-Empfangsbestätigung wartet auf Verbindung",
                        type = "diagnostic_transport", action = "final_report_ack", result = "waiting_connection"
                    )
                    return@addOnSuccessListener
                }
                nodes.forEach { node ->
                    val payload = JSONObject()
                        .put("sessionId", sessionId)
                        .put("status", "received")
                        .put("phoneReceivedAtEpochMs", System.currentTimeMillis())
                        .put("retryReason", "phone_activity_resumed")
                        .toString()
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, "/diagnostics/watch/ack", payload.toByteArray(Charsets.UTF_8))
                        .addOnSuccessListener {
                            if (prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                                prefs.edit().putString("diagnostic_watch_ack_status", "sent").commit()
                            }
                            DiagnosticLog.record(
                                this, "phone", "Watch-Empfangsbestätigung erneut übertragen",
                                type = "diagnostic_transport", action = "final_report_ack", result = "sent"
                            )
                            runOnUiThread { refreshDiagnosticControls() }
                        }
                        .addOnFailureListener { error ->
                            if (prefs.getString("diagnostic_watch_ack_status", "") != "confirmed") {
                                prefs.edit().putString("diagnostic_watch_ack_status", "failed").commit()
                            }
                            DiagnosticLog.record(
                                this, "phone", "Erneute Watch-Empfangsbestätigung fehlgeschlagen: " + error.javaClass.simpleName,
                                type = "diagnostic_transport", action = "final_report_ack", result = "failed",
                                detail = error.message ?: ""
                            )
                            runOnUiThread { refreshDiagnosticControls() }
                        }
                }
            }
            .addOnFailureListener { error ->
                DiagnosticLog.record(
                    this, "phone", "Watch-Verbindung für erneute Empfangsbestätigung fehlgeschlagen: " + error.javaClass.simpleName,
                    type = "diagnostic_transport", action = "final_report_ack", result = "failed"
                )
            }
    }

    private fun refreshDiagnosticControls() {
        if (!::diagnosticStatus.isInitialized || !::diagnosticButton.isInitialized) return
        val recording = DiagnosticLog.isRecording(this)
        val waiting = prefs.getBoolean("diagnostic_waiting_watch", false)
        val watchReport = prefs.getString("watch_session_report", null)
        val waitingForReport = waiting && watchReport.isNullOrBlank()
        val watchTransport = runCatching {
            prefs.getString("watch_diagnostic_status", null)?.let { JSONObject(it) }
        }.getOrNull()
        val watchTransportStage = watchTransport?.optString("status").orEmpty()
        diagnosticButton.text = when {
            recording -> "Aufzeichnung beenden"
            waitingForReport -> "Watch-Bericht erneut anfordern"
            !watchReport.isNullOrBlank() && prefs.getString("diagnostic_watch_ack_status", "") != "confirmed" -> "Watch-Bericht bestätigen"
            else -> "Diagnose starten"
        }
        val watchStartPending = prefs.getBoolean("diagnostic_watch_start_pending", false)
        diagnosticStatus.text = when {
            recording && watchStartPending -> "Aufzeichnung läuft auf dem Handy. Die Watch hat den Start noch nicht bestätigt; die Übertragung wird beim nächsten Öffnen erneut versucht."
            recording -> "Aufzeichnung läuft auf Handy und Watch. App-Aktionen und Timer-Ereignisse werden protokolliert."
            waitingForReport && watchTransportStage == "stop_received" ->
                "Die Watch hat den Stopp empfangen und erstellt den Abschlussbericht. Die Übertragung in bestätigten Teilen läuft."
            waitingForReport && watchTransportStage == "report_created" ->
                "Der Watch-Bericht wurde erstellt. Das Handy wartet auf die bestätigten Übertragungsteile."
            waitingForReport && watchTransportStage == "report_too_large" ->
                "Die Watch hat den Bericht erstellt, aber als zu groß gemeldet. Die Übertragung muss geprüft werden."
            waitingForReport -> "Handy-Aufzeichnung beendet. Die Watch hat den Stopp noch nicht bestätigt. Tippe auf „Watch-Bericht erneut anfordern“, um ihn erneut zu senden."
            !watchReport.isNullOrBlank() && prefs.getString("diagnostic_watch_ack_status", "") != "confirmed" ->
                "Watch-Bericht ist gespeichert; die endgültige Empfangsbestätigung steht noch aus."
            waiting && !watchReport.isNullOrBlank() -> "Aufzeichnung beendet. Der Abschlussbericht der Watch ist auf dem Handy angekommen."
            !watchReport.isNullOrBlank() && runCatching { JSONObject(watchReport).optBoolean("watchSessionMatched", true) == false }.getOrDefault(false) ->
                "Watch-Diagnose nur teilweise erfasst. Der Notfallpuffer wurde trotzdem übertragen."
            waiting -> "Handy-Aufzeichnung beendet. Warte auf den Abschlussbericht der Watch. Bei Verbindungsproblemen die App erneut öffnen."
            !watchReport.isNullOrBlank() -> "Letzter Watch-Abschlussbericht ist vorhanden. Eine neue Aufzeichnung kann gestartet werden."
            else -> "Noch keine Aufzeichnung. Beim Start werden zusätzlich die letzten 30 Sekunden vor dem Start übernommen."
        }
    }

    private fun copyDiagnosticReport() {
        val phoneEvents = DiagnosticLog.sessionEvents(this)
        val watchRaw = prefs.getString("watch_session_report", null)
        val watchReport = watchRaw?.let { runCatching { JSONObject(it) }.getOrNull() }
        val watchEvents = watchReport?.optJSONArray("events") ?: org.json.JSONArray()
        val timeline = mutableListOf<JSONObject>()
        val phoneAnchorEpoch = prefs.getLong("diagnostic_clock_anchor_phone_epoch_ms", 0L)
        val phoneAnchorElapsed = prefs.getLong("diagnostic_clock_anchor_phone_elapsed_ms", 0L)
        val watchAnchorElapsed = prefs.getLong("diagnostic_clock_anchor_watch_elapsed_ms", 0L)

        fun addEvents(events: org.json.JSONArray, isWatch: Boolean) {
            for (index in 0 until events.length()) {
                val event = events.optJSONObject(index) ?: continue
                val copy = JSONObject(event.toString())
                val elapsed = copy.optLong("elapsedRealtimeMs", 0L)
                val anchor = if (isWatch) watchAnchorElapsed else phoneAnchorElapsed
                val aligned = if (phoneAnchorEpoch > 0L && anchor > 0L && elapsed > 0L) {
                    phoneAnchorEpoch + elapsed - anchor
                } else copy.optLong("time")
                copy.put("alignedTime", aligned)
                timeline.add(copy)
            }
        }
        addEvents(phoneEvents, false)
        addEvents(watchEvents, true)
        timeline.sortBy { it.optLong("alignedTime", it.optLong("time")) }

        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        val versionCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
        val listenerEnabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")
            ?.contains(packageName) == true
        val clockUncertainty = prefs.getLong("diagnostic_clock_uncertainty_ms", -1L)
        val clockOffset = prefs.getLong("diagnostic_clock_offset_phone_minus_watch_ms", 0L)
        val watchTransport = prefs.getString("watch_diagnostic_status", null)?.let {
            runCatching { JSONObject(it) }.getOrNull()
        }
        val watchSnapshot = watchReport?.optJSONObject("accessibilityObserverSnapshot")
            ?: prefs.getString("watch_diagnostic", null)?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }

        fun timerSummary(raw: String?, label: String): String {
            if (raw.isNullOrBlank()) return "$label: -"
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return "$label: unlesbar"
            val running = if (json.has("timerChronometerRunning")) {
                if (json.optBoolean("timerChronometerRunning")) "läuft" else "pausiert"
            } else json.optString("status", "unbekannt")
            val remaining = json.optLong("remainingAtCaptureMs", -1L)
            val captured = json.optLong("capturedAtEpochMs", 0L)
            val seconds = if (remaining >= 0L && captured > 0L) {
                (remaining - (System.currentTimeMillis() - captured)).coerceAtLeast(0L) / 1000L
            } else -1L
            val countdown = if (seconds >= 0L) " \${seconds / 60L}m \${seconds % 60L}s" else ""
            val display = listOf(
                json.optString("timerDisplayText"),
                json.optString("secondaryInfo"),
                json.optString("text"),
                json.optString("title")
            ).firstOrNull { it.isNotBlank() }.orEmpty().take(75)
            return "$label: $running$countdown" + if (display.isNotBlank()) " | $display" else ""
        }

        fun isFailure(event: JSONObject): Boolean {
            val result = event.optString("result").lowercase()
            val message = event.optString("event").lowercase()
            return result.contains("fail") || result in setOf(
                "error", "no_action", "no_state_change_observed", "stale_action",
                "timer_launch_failed", "timer_window_open_timeout",
                "accessibility_control_not_found", "accessibility_control_not_clickable",
                "session_mismatch", "sent_partial"
            ) || listOf("fehlgeschlagen", "nicht gesendet", "getrennt", "fehler").any {
                message.contains(it)
            }
        }

        // Successful Accessibility snapshots contain verbose UI trees; keep failures only.
        val useful = timeline.filter {
            it.optString("type") != "accessibility_observation" || isFailure(it)
        }
        val compact = mutableListOf<JSONObject>()
        var previousKey = ""
        useful.forEach { event ->
            val key = listOf(
                event.optString("device"), event.optString("type"), event.optString("action"),
                event.optString("result"), event.optString("event"), event.optString("detail")
            ).joinToString("|")
            if (key == previousKey && compact.isNotEmpty()) {
                compact.last().put("repeat", compact.last().optInt("repeat", 1) + 1)
            } else {
                previousKey = key
                compact.add(event)
            }
        }
        val maxEvents = 60
        val omitted = maxOf(0, compact.size - maxEvents)
        val shown = compact.takeLast(maxEvents)

        val report = buildString {
            appendLine("GALAXY TIMER SYNC | DIAGNOSE KOMPAKT v2")
            appendLine("Session: \${prefs.getString("diagnostic_session_id", "?")} | Events: H\${phoneEvents.length()}/W\${watchEvents.length()}")
            appendLine("Phone: \${Build.MODEL} | Android \${Build.VERSION.RELEASE}/\${Build.VERSION.SDK_INT} | App \${packageInfo.versionName} (\$versionCode)")
            appendLine("Phone notification access: \${if (listenerEnabled) "OK" else "MISSING"}")
            appendLine("Watch report: \${if (watchReport != null) "OK" else "MISSING"} | Session match: \${watchReport?.optBoolean("watchSessionMatched", false) ?: false}")
            appendLine("Watch: \${watchReport?.optString("device", "?") ?: "?"} | Android \${watchReport?.optString("android", "?") ?: "?"} | App \${watchReport?.optString("appVersion", "?") ?: "?"} (\${watchReport?.optLong("appVersionCode", -1L) ?: -1L})")
            appendLine("Watch permissions: notification=\${if (watchReport?.optBoolean("notificationListenerAccess") == true) "OK" else "MISSING"}, accessibility=\${if (watchReport?.optBoolean("accessibilityObserverEnabled") == true) "OK" else "MISSING"}")
            appendLine("Clock sync: \${if (clockUncertainty >= 0L) "\${clockOffset}ms +/- \${clockUncertainty}ms" else "unavailable"}")
            appendLine("Transport: \${watchTransport?.optString("status") ?: "unknown"} | ACK: \${prefs.getString("diagnostic_watch_ack_status", "unknown")}")
            appendLine("Dropped: phone=\${DiagnosticLog.sessionDroppedCount(this@MainActivity)}, watch=\${(watchReport?.optInt("eventsDropped", 0) ?: 0) + (watchReport?.optInt("eventsTruncatedForTransfer", 0) ?: 0)}")
            appendLine()
            appendLine("TIMERS")
            appendLine(timerSummary(prefs.getString("local_state", null), "Phone"))
            appendLine(timerSummary(prefs.getString("remote_state", null), "Watch"))
            val timerUi = watchSnapshot?.optJSONObject("timerUi")
                ?: watchSnapshot?.optJSONObject("accessibilityTimerUi")
            if (timerUi != null) {
                appendLine("Watch UI: \${timerUi.optString("countdownDescription", "?")} | controls=\${timerUi.optJSONArray("controlCandidates")?.length() ?: 0} | nodes=\${watchSnapshot?.optInt("nodeCount", 0) ?: 0}")
            } else if (watchSnapshot != null) {
                appendLine("Watch UI: \${watchSnapshot.optString("eventType", "?")} | nodes=\${watchSnapshot.optInt("nodeCount", 0)} | root=\${watchSnapshot.optBoolean("rootAvailable", false)}")
            } else appendLine("Watch UI: no snapshot")
            appendLine()
            appendLine("EVENTS (max $maxEvents; successful UI snapshots omitted)")
            if (shown.isEmpty()) appendLine("No relevant events.")
            shown.forEach { event ->
                val time = event.optLong("alignedTime", event.optLong("time"))
                val clock = if (time > 0L) DateFormat.getTimeInstance().format(Date(time)) else "??:??:??"
                val device = if (event.optString("device") == "watch") "W" else "H"
                val type = event.optString("type").ifBlank { "event" }
                val action = event.optString("action").ifBlank { "-" }
                val result = event.optString("result").ifBlank { "-" }
                val message = event.optString("event").replace(Regex("\\s+"), " ").take(90)
                val detail = event.optString("detail").replace(Regex("\\s+"), " ").take(140)
                val repeat = event.optInt("repeat", 1)
                appendLine("$clock $device/$type $action $result | $message" +
                    (if (detail.isNotBlank()) " | $detail" else "") +
                    (if (repeat > 1) " x$repeat" else ""))
            }
            if (omitted > 0) appendLine("... $omitted older event groups omitted.")
            appendLine()
            appendLine("Compact report: duplicate raw JSON and successful Accessibility view trees are intentionally excluded.")
        }

        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Timer Sync Diagnose kompakt", report))
        Toast.makeText(this, "Kompakte Diagnose kopiert", Toast.LENGTH_SHORT).show()
    }

    private fun renderCard(card: LinearLayout, raw: String?, empty: String) {
        if (card === phoneCard) phoneRemainingView = null
        if (card === watchCard) watchRemainingView = null
        card.removeAllViews()
        if (raw.isNullOrBlank()) {
            addCardLine(card, empty, 16f, bright, true)
            addCardLine(card, "Warte auf eine Timer-Benachrichtigung", 13f, muted)
            return
        }

        try {
            val json = JSONObject(raw)
            val timerStatus = json.optString("status")
            val removed = timerStatus == "notification_removed"
            val remainingAtCapture = json.optLong("remainingAtCaptureMs", -1L)
            val hasRunningState = json.has("timerChronometerRunning") &&
                !json.isNull("timerChronometerRunning")
            val timerRunning = hasRunningState && json.optBoolean("timerChronometerRunning")
            val paused = timerStatus == "paused" ||
                (!timerRunning && hasRunningState && remainingAtCapture >= 0L)
            val finished = removed || timerStatus == "finished" || timerStatus == "notification_removed"
            val statusLabel = when {
                finished -> "BEENDET"
                paused -> "PAUSIERT"
                timerRunning -> "LÄUFT"
                else -> "ERKANNT"
            }
            val statusColor = when {
                finished -> muted
                paused -> accent
                timerRunning -> green
                else -> muted
            }
            val title = listOf("title", "text", "bigText", "infoText", "summaryText")
                .map { json.optString(it) }
                .firstOrNull { it.isNotBlank() }
                ?: if (finished) "Timer beendet oder entfernt" else "Timer erkannt"

            addCardLine(card, statusLabel, 11f, statusColor, true)
            addCardLine(card, title, 19f, bright, true)
            val actions = json.optString("actions")
            val secondaryInfo = json.optString("secondaryInfo")
            val timerDisplayText = json.optString("timerDisplayText")
            if (secondaryInfo.isNotBlank()) addCardLine(card, "Samsung-Anzeige: $secondaryInfo", 15f, accent, true)
            if (timerDisplayText.isNotBlank()) addCardLine(card, "Timer-Anzeige der Watch: $timerDisplayText", 17f, accent, true)
            if (hasRunningState) {
                addCardLine(
                    card,
                    "Samsung-Timer: " + if (timerRunning) "läuft" else "pausiert",
                    12f,
                    if (timerRunning) green else accent
                )
            }
            if (json.optBoolean("timerChronometerViewAvailable")) addCardLine(card, "Chronometer-Ansicht erkannt", 11f, muted)
            if (actions.isNotBlank()) addCardLine(card, "Aktionen: $actions", 13f, muted)
            val capturedAt = json.optLong("capturedAtEpochMs", 0L)
            if (remainingAtCapture >= 0L && capturedAt > 0L) {
                val remainingView = TextView(this).apply {
                    textSize = 22f
                    setTextColor(accent)
                    typeface = Typeface.DEFAULT_BOLD
                    setPadding(0, dp(2), 0, dp(5))
                }
                card.addView(remainingView)
                if (card === watchCard) watchRemainingView = remainingView else phoneRemainingView = remainingView
                updateRemainingCountdown(remainingView, raw)
            } else if (json.optBoolean("usesChronometer") && json.optBoolean("chronometerCountDown")) {
                addCardLine(card, "Countdown erkannt – Restzeit nicht verfügbar", 14f, accent)
            }
            val timerMeta = buildList {
                if (json.optBoolean("usesChronometer")) add("Chronometer")
                if (json.optBoolean("chronometerCountDown")) add("Countdown")
                if (json.optBoolean("ongoing")) add("Benachrichtigung aktiv")
                if (json.optInt("progress", -1) >= 0) add("Fortschritt ${json.optInt("progress")}/${json.optInt("progressMax")}")
            }
            if (timerMeta.isNotEmpty()) addCardLine(card, timerMeta.joinToString(" · "), 12f, accent)
            val time = json.optLong("postedAt", json.optLong("postTime", 0L))
            if (time > 0) addCardLine(card, "Aktualisiert um " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time)), 12f, muted)
            val pkg = json.optString("package")
            if (pkg.isNotBlank()) addCardLine(card, pkg, 10f, muted)
        } catch (_: Exception) {
            addCardLine(card, "Timer-Status empfangen", 16f, bright, true)
            addCardLine(card, "Diagnosedaten konnten nicht gelesen werden", 12f, muted)
        }
    }


    private fun updateRemainingCountdown(view: TextView?, raw: String?) {
        if (view == null || raw.isNullOrBlank()) return
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val remainingAtCapture = json.optLong("remainingAtCaptureMs", -1L)
        val capturedAt = json.optLong("capturedAtEpochMs", 0L)
        if (remainingAtCapture < 0L || capturedAt <= 0L) return
        val runningKnown = json.has("timerChronometerRunning") &&
            !json.isNull("timerChronometerRunning")
        val paused = json.optString("status") == "paused" ||
            (runningKnown && !json.optBoolean("timerChronometerRunning"))
        val elapsedSinceCapture = if (paused) 0L else System.currentTimeMillis() - capturedAt
        val remainingNow = (remainingAtCapture - elapsedSinceCapture).coerceAtLeast(0L)
        view.text = "Noch übrig: ${formatDuration(remainingNow)}" +
            if (paused) " · pausiert" else ""
    }

    private fun formatDuration(milliseconds: Long): String {
        val totalSeconds = (milliseconds / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            String.format(java.util.Locale.GERMANY, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(java.util.Locale.GERMANY, "%02d:%02d", minutes, seconds)
        }
    }

    private fun timerCard(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = rounded(surface, 18)
    }

    private fun addCardLine(card: LinearLayout, value: String, size: Float, color: Int, bold: Boolean = false) {
        card.addView(TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(2), 0, dp(5))
        })
    }

    private fun sectionTitle(value: String) = TextView(this).apply {
        text = value
        textSize = 11f
        letterSpacing = 0.12f
        setTextColor(muted)
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, dp(20), 0, dp(8))
    }

    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(8) }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun refreshControlStatus() {
        val remoteResults = listOf(
            prefs.getString("last_watch_command_result", null),
            prefs.getString("last_watch_command_state_result", null)
        ).mapNotNull { raw -> runCatching { raw?.let { JSONObject(it) } }.getOrNull() }
        val result = remoteResults.maxByOrNull { it.optLong("time", 0L) }
            ?: runCatching {
                prefs.getString("last_phone_to_watch_command_send_status", null)?.let { JSONObject(it) }
            }.getOrNull()
        commandStatus.text = result?.let { item ->
            val stage = item.optString("status")
            val command = item.optString("command")
            val detail = item.optString("detail")
            "Letzte Steuerung: $command – $stage" +
                if (detail.isNotBlank()) "\n$detail" else ""
        } ?: "Warte auf Rückmeldung der Watch."
    }

    private fun sendCommand(command: String) {
        val pending = JSONObject()
            .put("command", command)
            .put("status", "sending")
            .put("time", System.currentTimeMillis())
            .toString()
        prefs.edit()
            .remove("last_watch_command_result")
            .remove("last_watch_command_state_result")
            .putString("last_phone_to_watch_command_send_status", pending)
            .apply()
        refreshControlStatus()
        DiagnosticLog.record(
            this, "phone", "Steuerung in Handy-App gedrückt: " + command,
            type = "timer_control", action = command, result = "pressed"
        )
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    DiagnosticLog.record(this, "phone", "Timer-Befehl nicht übertragen: keine verbundene Watch")
                    prefs.edit().putString(
                        "last_phone_to_watch_command_send_status",
                        JSONObject().put("command", command).put("status", "no_watch_connected")
                            .put("time", System.currentTimeMillis()).toString()
                    ).apply()
                    refreshControlStatus()
                }
                nodes.forEach { node ->
                    Wearable.getMessageClient(this).sendMessage(
                        node.id,
                        "/timer/command",
                        command.toByteArray()
                    ).addOnSuccessListener {
                        prefs.edit().putString(
                            "last_phone_to_watch_command_send_status",
                            JSONObject().put("command", command).put("status", "sent_to_watch")
                                .put("time", System.currentTimeMillis()).toString()
                        ).apply()
                        refreshControlStatus()
                        DiagnosticLog.record(this, "phone", "Timer-Befehl '" + command + "' an Watch gesendet")
                    }.addOnFailureListener { error ->
                        prefs.edit().putString(
                            "last_phone_to_watch_command_send_status",
                            JSONObject().put("command", command).put("status", "send_failed")
                                .put("detail", error.javaClass.simpleName)
                                .put("time", System.currentTimeMillis()).toString()
                        ).apply()
                        refreshControlStatus()
                        DiagnosticLog.record(this, "phone", "Timer-Befehl '" + command + "' fehlgeschlagen: " + error.javaClass.simpleName)
                    }
                }
            }
            .addOnFailureListener { error ->
                prefs.edit().putString(
                    "last_phone_to_watch_command_send_status",
                    JSONObject().put("command", command).put("status", "connection_lookup_failed")
                        .put("detail", error.javaClass.simpleName)
                        .put("time", System.currentTimeMillis()).toString()
                ).apply()
                refreshControlStatus()
                DiagnosticLog.record(this, "phone", "Watch-Verbindung fehlgeschlagen: " + error.javaClass.simpleName)
            }
    }
}
