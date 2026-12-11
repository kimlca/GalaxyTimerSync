package de.timersync.phone

import de.timersync.common.BackgroundHealth
import de.timersync.common.SystemSettings
import de.timersync.common.DiagnosticLog
import de.timersync.common.TimerCommandSender
import de.timersync.common.TimerStateLogic
import de.timersync.common.SyncProtocol
import android.app.Activity
import de.timersync.phone.PhoneUi.actionButton
import de.timersync.phone.PhoneUi.addHeader
import de.timersync.phone.PhoneUi.dp
import de.timersync.phone.PhoneUi.matchWrap
import de.timersync.phone.PhoneUi.rounded
import de.timersync.phone.PhoneUi.sectionTitle
import de.timersync.phone.PhoneUi.setupScreen
import android.content.ClipData
import android.content.ClipboardManager
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Diagnose screen: detailed timer data of both devices, manual remote control
 * for testing, the joint diagnostic recording and the compact report.
 */
class DiagnosticsActivity : Activity() {
    private lateinit var connection: TextView
    private lateinit var phoneCard: LinearLayout
    private lateinit var watchCard: LinearLayout
    private lateinit var debugView: TextView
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

    private val surface = PhoneUi.SURFACE
    private val muted = PhoneUi.MUTED
    private val bright = PhoneUi.BRIGHT
    private val accent = PhoneUi.ACCENT
    private val green = PhoneUi.GREEN

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "local_state" || key == "remote_state") refresh()
        if (key == "last_watch_command_result" || key == "last_watch_command_state_result" ||
            key == "last_phone_to_watch_command_send_status") refreshControlStatus()
        if (key == "diagnostic_recording" || key == "diagnostic_waiting_watch" ||
            key == "watch_session_report" || key == "last_watch_command_result" ||
            key == "last_watch_command_state_result" || key == "last_phone_to_watch_command_send_status") {
            refreshDiagnosticControls()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        DiagnosticLog.advertiseCapability(this, "phone")
        val root = setupScreen()
        addHeader(root, "Diagnose")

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
        root.addView(actionButton("Benachrichtigungen vergleichen (Now Bar)") { copyNotificationComparison() }, matchWrap())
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

        root.addView(TextView(this).apply {
            text = "Die Steuerung hier dient zum Testen. Im Alltag steuerst du den Timer über die " +
                "Benachrichtigung „Uhr-Timer“."
            textSize = 12f
            setTextColor(muted)
            setPadding(0, dp(8), 0, dp(4))
        }, matchWrap())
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
        val enabled = SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java)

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
                requestWatchFinalReport(retry = true)
            else -> startDiagnosticRecording()
        }
    }

    private fun startDiagnosticRecording() {
        val pendingReport = prefs.getString("watch_session_report", null)
        if (prefs.getBoolean("diagnostic_waiting_watch", false) && pendingReport.isNullOrBlank()) {
            requestWatchFinalReport(retry = true)
            Toast.makeText(this, "Die Watch-Antwort steht noch aus. Die Anforderung wird erneut gesendet.", Toast.LENGTH_LONG).show()
            return
        }
        val sessionId = "phone-" + System.currentTimeMillis()
        prefs.edit()
            .remove("watch_session_report")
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
        requestWatchFinalReport(retry = false)
        refreshDiagnosticControls()
        Toast.makeText(this, "Aufzeichnung beendet – Watch-Abschlussbericht wird angefordert", Toast.LENGTH_LONG).show()
    }

    /** Sends the stop request to the watch; [retry] marks a manual repeat by the user. */
    private fun requestWatchFinalReport(retry: Boolean) {
        val sessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (sessionId.isBlank()) {
            Toast.makeText(this, "Keine aktive Diagnose-Sitzung gefunden.", Toast.LENGTH_LONG).show()
            return
        }
        prefs.edit().putBoolean("diagnostic_waiting_watch", true).apply()
        if (retry) {
            DiagnosticLog.record(
                this, "phone", "Watch-Abschlussbericht erneut angefordert",
                type = "diagnostic_transport", action = "stop", result = "retry_requested"
            )
        }
        sendDiagnosticControl("stop", sessionId)
        refreshDiagnosticControls()
        if (retry) {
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
                    Wearable.getMessageClient(this)
                        .sendMessage(node.id, SyncProtocol.PATH_DIAGNOSTIC_CONTROL, payload.toByteArray(Charsets.UTF_8))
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

    private fun refreshDiagnosticControls() {
        if (!::diagnosticStatus.isInitialized || !::diagnosticButton.isInitialized) return
        val recording = DiagnosticLog.isRecording(this)
        val waiting = prefs.getBoolean("diagnostic_waiting_watch", false)
        val watchReport = prefs.getString("watch_session_report", null)
        val hasReport = !watchReport.isNullOrBlank()
        val waitingForReport = waiting && !hasReport
        diagnosticButton.text = when {
            recording -> "Aufzeichnung beenden"
            waitingForReport -> "Watch-Bericht erneut anfordern"
            else -> "Diagnose starten"
        }
        val watchStartPending = prefs.getBoolean("diagnostic_watch_start_pending", false)
        diagnosticStatus.text = when {
            recording && watchStartPending -> "Aufzeichnung läuft auf dem Handy. Die Watch hat den Start noch nicht bestätigt; die Übertragung wird beim nächsten Öffnen erneut versucht."
            recording -> "Aufzeichnung läuft auf Handy und Watch. App-Aktionen und Timer-Ereignisse werden protokolliert."
            waitingForReport -> "Handy-Aufzeichnung beendet. Warte auf den Bericht der Watch. Bei Verbindungsproblemen tippe auf „Watch-Bericht erneut anfordern“."
            hasReport && runCatching { JSONObject(watchReport!!).optBoolean("watchSessionMatched", true) == false }.getOrDefault(false) ->
                "Watch-Diagnose nur teilweise erfasst. Der Notfallpuffer wurde trotzdem übertragen."
            hasReport -> "Watch-Bericht ist vorhanden. Eine neue Aufzeichnung kann gestartet werden."
            else -> "Noch keine Aufzeichnung. Beim Start werden zusätzlich die letzten 30 Sekunden vor dem Start übernommen."
        }
    }

    private fun copyDiagnosticReport() {
        val watchReport = prefs.getString("watch_session_report", null)
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        @Suppress("DEPRECATION")
        val versionCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
        val timeFormat = DateFormat.getTimeInstance()
        val report = DiagnosticReport.build(
            DiagnosticReport.Input(
                sessionId = prefs.getString("diagnostic_session_id", "").orEmpty(),
                phoneEvents = DiagnosticLog.sessionEvents(this),
                watchReport = watchReport,
                phoneDevice = Build.MODEL,
                phoneAndroid = "${Build.VERSION.RELEASE}/${Build.VERSION.SDK_INT}",
                phoneAppVersion = "${packageInfo.versionName} ($versionCode)",
                phoneNotificationAccess = SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java),
                phoneListenerBinding = bindingText(BackgroundHealth.listenerState(this, TimerNotificationListener::class.java)),
                phoneBackground = BackgroundHealth.describe(this),
                phoneEventsDropped = DiagnosticLog.sessionDroppedCount(this),
                phoneTimerState = prefs.getString("local_state", null),
                watchTimerState = prefs.getString("remote_state", null),
                clockSync = DiagnosticReport.ClockSync(
                    phoneAnchorEpochMs = prefs.getLong("diagnostic_clock_anchor_phone_epoch_ms", 0L),
                    phoneAnchorElapsedMs = prefs.getLong("diagnostic_clock_anchor_phone_elapsed_ms", 0L),
                    watchAnchorElapsedMs = prefs.getLong("diagnostic_clock_anchor_watch_elapsed_ms", 0L),
                    offsetPhoneMinusWatchMs = prefs.getLong("diagnostic_clock_offset_phone_minus_watch_ms", 0L),
                    uncertaintyMs = prefs.getLong("diagnostic_clock_uncertainty_ms", -1L)
                ),
                nowEpochMs = System.currentTimeMillis(),
                formatTime = { timeFormat.format(Date(it)) }
            )
        )
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Galaxy Timer Sync Diagnose", report))
        Toast.makeText(this, "Kompakte Diagnose kopiert", Toast.LENGTH_SHORT).show()
    }

    /**
     * Copies Samsung Clock's own timer notifications next to ours, with icons, color,
     * actions and all extras. Shows what One UI gets from each for the status bar
     * chip and the Now Bar. Start a timer on the phone and one on the watch first.
     */
    private fun copyNotificationComparison() {
        val samsung = TimerNotificationListener.timerAppNotifications()
        val ours = org.json.JSONArray().apply {
            getSystemService(android.app.NotificationManager::class.java)?.activeNotifications.orEmpty()
                .forEach { put(NotificationDump.describe(this@DiagnosticsActivity, packageName, it.notification)) }
        }
        val text = JSONObject()
            .put("device", "${Build.MODEL} Android ${Build.VERSION.RELEASE}/${Build.VERSION.SDK_INT}")
            .put("samsungClock", samsung ?: "Benachrichtigungszugriff nicht verbunden")
            .put("galaxyTimerSync", ours)
            .toString(1)
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Galaxy Timer Sync Benachrichtigungen", text))
        val count = samsung?.length() ?: 0
        Toast.makeText(
            this,
            "Kopiert: $count Samsung- und ${ours.length()} eigene Benachrichtigung(en)",
            Toast.LENGTH_LONG
        ).show()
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
            val timerStatus = TimerStateLogic.effectiveStatus(json.optString("status"), json.optString("timerStatus"))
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
        val runningKnown = json.has("timerChronometerRunning") &&
            !json.isNull("timerChronometerRunning")
        val paused = TimerStateLogic.isPaused(
            TimerStateLogic.effectiveStatus(json.optString("status"), json.optString("timerStatus")),
            runningKnown,
            json.optBoolean("timerChronometerRunning")
        )
        val remainingNow = TimerStateLogic.remainingNowMs(
            json.optLong("remainingAtCaptureMs", -1L),
            json.optLong("capturedAtEpochMs", 0L),
            paused,
            System.currentTimeMillis()
        )
        if (remainingNow < 0L) return
        view.text = "Noch übrig: ${TimerStateLogic.formatDuration(remainingNow)}" +
            if (paused) " · pausiert" else ""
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
        TimerCommandSender.send(this, TimerCommandSender.Sender.PHONE, command, "Handy-App") {
            refreshControlStatus()
        }
    }

    private fun bindingText(state: BackgroundHealth.ListenerState): String = when (state) {
        BackgroundHealth.ListenerState.CONNECTED -> "connected"
        BackgroundHealth.ListenerState.NOT_CONNECTED -> "not connected"
        BackgroundHealth.ListenerState.MISSING -> ""
    }
}
