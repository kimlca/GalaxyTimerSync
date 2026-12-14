package de.timersync.phone

import de.timersync.common.Lang.t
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
import com.google.android.gms.wearable.MessageClient
import com.google.android.gms.wearable.Wearable
import de.timersync.common.LogTransfer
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
    private lateinit var logStatus: TextView
    private lateinit var logButton: Button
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
        addHeader(root, t("Diagnose", "Diagnostics"))

        connection = TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(surface, 12)
        }
        root.addView(connection, matchWrap())

        root.addView(sectionTitle(t("SMARTPHONE", "PHONE")))
        phoneCard = timerCard()
        root.addView(phoneCard, matchWrap())

        root.addView(sectionTitle(t("HANDY-DIAGNOSE", "PHONE DIAGNOSTICS")))
        debugView = TextView(this).apply {
            text = t("Noch keine Timer-Diagnosedaten vorhanden.", "No timer diagnostic data yet.")
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(muted)
            setTextIsSelectable(true)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(surface, 14)
        }
        root.addView(debugView, matchWrap())
        root.addView(sectionTitle(t("FEHLERPROTOKOLL", "ERROR LOG")))
        logStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(surface, 12)
        }
        root.addView(logStatus, matchWrap())
        logButton = actionButton(t("Protokoll kopieren (Handy + Uhr)", "Copy log (phone + watch)")) { copyPermanentLog() }
        root.addView(logButton, matchWrap())
        root.addView(sectionTitle(t("DIAGNOSEAUFZEICHNUNG", "DIAGNOSTIC RECORDING")))
        diagnosticStatus = TextView(this).apply {
            textSize = 13f
            setTextColor(muted)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = rounded(surface, 12)
        }
        root.addView(diagnosticStatus, matchWrap())
        diagnosticButton = actionButton(t("Diagnose starten", "Start diagnostics")) { toggleDiagnosticRecording() }
        root.addView(diagnosticButton, matchWrap())
        root.addView(actionButton(t("Gesamten Bericht kopieren", "Copy full report")) { copyDiagnosticReport() }, matchWrap())
        root.addView(actionButton(t("Benachrichtigungen vergleichen (Now Bar)", "Compare notifications (Now Bar)")) { copyNotificationComparison() }, matchWrap())
        if (WatchTimerNotification.isSamsung()) {
            val prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
            fun variantLabel() = t("Samsung-Karte: ", "Samsung card: ") +
                WatchTimerNotification.samsungCardVariantName(prefs.getInt(WatchTimerNotification.PREF_SAMSUNG_CARD_VARIANT, 0))
            lateinit var variantButton: android.widget.Button
            variantButton = actionButton(variantLabel()) {
                val next = (prefs.getInt(WatchTimerNotification.PREF_SAMSUNG_CARD_VARIANT, 0) + 1) %
                    WatchTimerNotification.SAMSUNG_CARD_VARIANTS
                prefs.edit().putInt(WatchTimerNotification.PREF_SAMSUNG_CARD_VARIANT, next).apply()
                variantButton.text = variantLabel()
                WatchTimerNotification.refresh(this)
                if (!WatchTimerNotification.samsungCardOn(this)) {
                    Toast.makeText(
                        this,
                        t("Wirkt nur mit eingeschalteter Samsung-Timerkarte", "Only applies with the Samsung timer card on"),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            root.addView(variantButton, matchWrap())
            fun widthLabel() = t("Chip-Breite: ", "Chip width: ") +
                WatchTimerNotification.chipWidthModeName(prefs.getInt(WatchTimerNotification.PREF_CHIP_WIDTH_MODE, 0))
            lateinit var widthButton: android.widget.Button
            widthButton = actionButton(widthLabel()) {
                val next = (prefs.getInt(WatchTimerNotification.PREF_CHIP_WIDTH_MODE, 0) + 1) %
                    WatchTimerNotification.CHIP_WIDTH_MODES
                prefs.edit().putInt(WatchTimerNotification.PREF_CHIP_WIDTH_MODE, next).apply()
                widthButton.text = widthLabel()
                WatchTimerNotification.refresh(this)
            }
            root.addView(widthButton, matchWrap())
        }
        refreshDiagnosticControls()

        root.addView(sectionTitle("GALAXY WATCH"))
        watchCard = timerCard()
        root.addView(watchCard, matchWrap())

        root.addView(TextView(this).apply {
            text = t("Steuerung", "Controls")
            textSize = 18f
            setTextColor(bright)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(22), 0, dp(8))
        })

        root.addView(actionButton(t("Uhr-Timer pausieren", "Pause watch timer")) { sendCommand("pause") })
        root.addView(actionButton(t("Uhr-Timer fortsetzen", "Resume watch timer")) { sendCommand("resume") })
        root.addView(actionButton(t("Uhr-Timer abbrechen", "Cancel watch timer")) { sendCommand("cancel") })
        commandStatus = TextView(this).apply {
            textSize = 12f
            setTextColor(muted)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(surface, 12)
        }
        root.addView(commandStatus, matchWrap())

        root.addView(TextView(this).apply {
            text = t(
                "Die Steuerung hier dient zum Testen. Im Alltag steuerst du den Timer über die " +
                    "Benachrichtigung „Uhr-Timer“.",
                "These controls are for testing. Day to day you control the timer from the " +
                    "\"Watch timer\" notification."
            )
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
        refreshLogStatus()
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

        connection.text = if (enabled) t("●  Benachrichtigungszugriff aktiv", "●  Notification access active")
        else t("○  Benachrichtigungszugriff fehlt", "○  Notification access missing")
        connection.setTextColor(if (enabled) green else Color.rgb(255, 183, 91))

        val localState = prefs.getString("local_state", null)
        renderCard(phoneCard, localState, t("Noch kein Handy-Timer erkannt", "No phone timer detected yet"))
        renderCard(watchCard, prefs.getString("remote_state", null), t("Noch kein Timer von der Uhr empfangen", "No timer received from the watch yet"))
        debugView.text = if (localState.isNullOrBlank()) {
            t("Noch keine Timer-Benachrichtigung empfangen.", "No timer notification received yet.")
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
            Toast.makeText(this, t("Die Watch-Antwort steht noch aus. Die Anforderung wird erneut gesendet.", "The watch has not answered yet. The request is sent again."), Toast.LENGTH_LONG).show()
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
        Toast.makeText(this, t("Diagnose gestartet – Watch wird eingebunden", "Diagnostics started – including the watch"), Toast.LENGTH_SHORT).show()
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
        Toast.makeText(this, t("Aufzeichnung beendet – Watch-Abschlussbericht wird angefordert", "Recording stopped – requesting the watch's final report"), Toast.LENGTH_LONG).show()
    }

    /** Sends the stop request to the watch; [retry] marks a manual repeat by the user. */
    private fun requestWatchFinalReport(retry: Boolean) {
        val sessionId = prefs.getString("diagnostic_session_id", "").orEmpty()
        if (sessionId.isBlank()) {
            Toast.makeText(this, t("Keine aktive Diagnose-Sitzung gefunden.", "No active diagnostic session found."), Toast.LENGTH_LONG).show()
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
            Toast.makeText(this, t("Stopp-Anforderung erneut an die Watch gesendet.", "Stop request sent to the watch again."), Toast.LENGTH_LONG).show()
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

    /** Error counts of the permanent log; the watch's from the last copy. */
    private fun refreshLogStatus() {
        if (!::logStatus.isInitialized) return
        val days = (DiagnosticLog.RETENTION_MS / 86_400_000L).toInt()
        val phone = DiagnosticLog.problemCount(this, System.currentTimeMillis() - DiagnosticLog.RETENTION_MS)
        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        val lastError = if (phone.lastErrorMs > 0) t(", zuletzt ", ", last ") + format.format(Date(phone.lastErrorMs)) else ""
        val watchCheckedAt = prefs.getLong("permanent_log_watch_checked_at", 0L)
        val watchLine = if (watchCheckedAt > 0) {
            t("Uhr beim letzten Kopieren (", "Watch at the last copy (") + format.format(Date(watchCheckedAt)) + "): " +
                prefs.getInt("permanent_log_watch_errors", 0) + t(" Fehler, ", " errors, ") +
                prefs.getInt("permanent_log_watch_warnings", 0) + t(" Warnungen", " warnings")
        } else {
            t("Die Uhr meldet ihre Zahlen beim Kopieren.", "The watch reports its counts when copying.")
        }
        logStatus.text = t(
            "Läuft immer mit, auch ohne Diagnose, ohne zusätzlichen Akkuverbrauch.",
            "Always on, also without diagnostics, at no extra battery cost."
        ) + "\n" + t("Handy, letzte $days Tage: ", "Phone, last $days days: ") +
            phone.errors + t(" Fehler, ", " errors, ") + phone.warnings + t(" Warnungen", " warnings") + lastError +
            "\n" + watchLine
    }

    /**
     * Copies both permanent logs. The watch is asked for its log only now (one message
     * there and back); without an answer within 10 s the phone's log is copied alone.
     */
    private fun copyPermanentLog() {
        logButton.isEnabled = false
        logStatus.text = t("Hole das Protokoll der Uhr …", "Fetching the watch's log …")
        val requestId = java.util.UUID.randomUUID().toString()
        val client = Wearable.getMessageClient(this)
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var listener: MessageClient.OnMessageReceivedListener
        fun finish(watchLog: JSONObject?, reason: String) {
            if (finished) return
            finished = true
            client.removeListener(listener)
            handler.removeCallbacksAndMessages(null)
            if (watchLog != null) {
                prefs.edit()
                    .putLong("permanent_log_watch_checked_at", System.currentTimeMillis())
                    .putInt("permanent_log_watch_errors", watchLog.optInt("errors"))
                    .putInt("permanent_log_watch_warnings", watchLog.optInt("warnings"))
                    .apply()
            }
            val phoneEvents = DiagnosticLog.permanentEvents(this, "phone")
            val text = PermanentLogReport.build(
                PermanentLogReport.Input(
                    phoneInfo = phoneInfo(),
                    phoneEvents = phoneEvents,
                    watchLog = watchLog,
                    watchMissingReason = reason,
                    retentionDays = (DiagnosticLog.RETENTION_MS / 86_400_000L).toInt(),
                    createdAt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM).format(Date()),
                    formatDateTime = { java.text.SimpleDateFormat("dd.MM. HH:mm:ss", java.util.Locale.GERMANY).format(Date(it)) },
                    formatTime = { java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.GERMANY).format(Date(it)) },
                )
            )
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Galaxy Timer Sync Protokoll", text))
            val watchCount = watchLog?.optJSONArray("events")?.length()
            Toast.makeText(
                this,
                if (watchCount != null) t(
                    "Kopiert: ${phoneEvents.length()} Einträge vom Handy, $watchCount von der Uhr",
                    "Copied: ${phoneEvents.length()} entries from the phone, $watchCount from the watch"
                ) else t(
                    "Kopiert: nur das Handy-Protokoll ($reason)",
                    "Copied: the phone's log only ($reason)"
                ),
                Toast.LENGTH_LONG
            ).show()
            logButton.isEnabled = true
            refreshLogStatus()
        }
        listener = MessageClient.OnMessageReceivedListener { event ->
            if (event.path != SyncProtocol.PATH_LOG_WATCH) return@OnMessageReceivedListener
            val log = runCatching { LogTransfer.unpack(event.data) }.getOrNull()
            if (log?.optString("requestId") == requestId) runOnUiThread { finish(log, "") }
        }
        client.addListener(listener)
        handler.postDelayed({
            finish(null, t("die Uhr hat nicht innerhalb von 10 s geantwortet", "the watch did not answer within 10 s"))
        }, 10_000L)
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    finish(null, t("keine Uhr verbunden", "no watch connected"))
                    return@addOnSuccessListener
                }
                val payload = JSONObject().put("requestId", requestId).toString().toByteArray(Charsets.UTF_8)
                nodes.forEach { node -> client.sendMessage(node.id, SyncProtocol.PATH_LOG_REQUEST, payload) }
            }
            .addOnFailureListener { error ->
                finish(null, t("Wear-Verbindung nicht verfügbar", "Wear connection unavailable") + " (${error.javaClass.simpleName})")
            }
    }

    private fun phoneInfo(): String {
        val packageInfo = packageManager.getPackageInfo(packageName, 0)
        @Suppress("DEPRECATION")
        val versionCode = if (Build.VERSION.SDK_INT >= 28) packageInfo.longVersionCode else packageInfo.versionCode.toLong()
        val access = SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java)
        return "${Build.MODEL} | Android ${Build.VERSION.RELEASE}/${Build.VERSION.SDK_INT} | " +
            "App ${packageInfo.versionName} ($versionCode) | " +
            "Benachrichtigungszugriff ${if (access) "OK" else "FEHLT"} | ${BackgroundHealth.describe(this)}"
    }

    private fun refreshDiagnosticControls() {
        if (!::diagnosticStatus.isInitialized || !::diagnosticButton.isInitialized) return
        val recording = DiagnosticLog.isRecording(this)
        val waiting = prefs.getBoolean("diagnostic_waiting_watch", false)
        val watchReport = prefs.getString("watch_session_report", null)
        val hasReport = !watchReport.isNullOrBlank()
        val waitingForReport = waiting && !hasReport
        diagnosticButton.text = when {
            recording -> t("Aufzeichnung beenden", "Stop recording")
            waitingForReport -> t("Watch-Bericht erneut anfordern", "Request watch report again")
            else -> t("Diagnose starten", "Start diagnostics")
        }
        val watchStartPending = prefs.getBoolean("diagnostic_watch_start_pending", false)
        diagnosticStatus.text = when {
            recording && watchStartPending -> t(
                "Aufzeichnung läuft auf dem Handy. Die Watch hat den Start noch nicht bestätigt; die Übertragung wird beim nächsten Öffnen erneut versucht.",
                "Recording on the phone. The watch has not confirmed the start yet; it is tried again the next time this screen opens."
            )
            recording -> t(
                "Aufzeichnung läuft auf Handy und Watch. App-Aktionen und Timer-Ereignisse werden protokolliert.",
                "Recording on phone and watch. App actions and timer events are logged."
            )
            waitingForReport -> t(
                "Handy-Aufzeichnung beendet. Warte auf den Bericht der Watch. Bei Verbindungsproblemen tippe auf „Watch-Bericht erneut anfordern“.",
                "Phone recording stopped. Waiting for the watch's report. If the connection fails, tap \"Request watch report again\"."
            )
            hasReport && runCatching { JSONObject(watchReport!!).optBoolean("watchSessionMatched", true) == false }.getOrDefault(false) ->
                t(
                    "Watch-Diagnose nur teilweise erfasst. Der Notfallpuffer wurde trotzdem übertragen.",
                    "Watch diagnostics only partly recorded. The emergency buffer was sent anyway."
                )
            hasReport -> t(
                "Watch-Bericht ist vorhanden. Eine neue Aufzeichnung kann gestartet werden.",
                "The watch report is here. A new recording can be started."
            )
            else -> t(
                "Noch keine Aufzeichnung. Beim Start werden zusätzlich die letzten 30 Sekunden vor dem Start übernommen.",
                "No recording yet. Starting one also keeps the last 30 seconds before the start."
            )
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
        Toast.makeText(this, t("Kompakte Diagnose kopiert", "Compact diagnostics copied"), Toast.LENGTH_SHORT).show()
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
            .put("chipFont", runCatching { WatchTimerNotification.chipFontReport(this) }.getOrElse { it.toString() })
            .toString(1)
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Galaxy Timer Sync Benachrichtigungen", text))
        val count = samsung?.length() ?: 0
        Toast.makeText(
            this,
            t(
                "Kopiert: $count Samsung- und ${ours.length()} eigene Benachrichtigung(en)",
                "Copied: $count Samsung and ${ours.length()} own notification(s)"
            ),
            Toast.LENGTH_LONG
        ).show()
    }

    private fun renderCard(card: LinearLayout, raw: String?, empty: String) {
        if (card === phoneCard) phoneRemainingView = null
        if (card === watchCard) watchRemainingView = null
        card.removeAllViews()
        if (raw.isNullOrBlank()) {
            addCardLine(card, empty, 16f, bright, true)
            addCardLine(card, t("Warte auf eine Timer-Benachrichtigung", "Waiting for a timer notification"), 13f, muted)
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
                finished -> t("BEENDET", "FINISHED")
                paused -> t("PAUSIERT", "PAUSED")
                timerRunning -> t("LÄUFT", "RUNNING")
                else -> t("ERKANNT", "DETECTED")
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
                ?: if (finished) t("Timer beendet oder entfernt", "Timer finished or removed") else t("Timer erkannt", "Timer detected")

            addCardLine(card, statusLabel, 11f, statusColor, true)
            addCardLine(card, title, 19f, bright, true)
            val actions = json.optString("actions")
            val secondaryInfo = json.optString("secondaryInfo")
            val timerDisplayText = json.optString("timerDisplayText")
            if (secondaryInfo.isNotBlank()) addCardLine(card, t("Samsung-Anzeige: ", "Samsung display: ") + secondaryInfo, 15f, accent, true)
            if (timerDisplayText.isNotBlank()) addCardLine(card, t("Timer-Anzeige der Watch: ", "Watch timer display: ") + timerDisplayText, 17f, accent, true)
            if (hasRunningState) {
                addCardLine(
                    card,
                    "Samsung Timer: " + if (timerRunning) t("läuft", "running") else t("pausiert", "paused"),
                    12f,
                    if (timerRunning) green else accent
                )
            }
            if (json.optBoolean("timerChronometerViewAvailable")) addCardLine(card, t("Chronometer-Ansicht erkannt", "Chronometer view detected"), 11f, muted)
            if (actions.isNotBlank()) addCardLine(card, t("Aktionen: ", "Actions: ") + actions, 13f, muted)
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
                addCardLine(card, t("Countdown erkannt – Restzeit nicht verfügbar", "Countdown detected – remaining time unavailable"), 14f, accent)
            }
            val timerMeta = buildList {
                if (json.optBoolean("usesChronometer")) add("Chronometer")
                if (json.optBoolean("chronometerCountDown")) add("Countdown")
                if (json.optBoolean("ongoing")) add(t("Benachrichtigung aktiv", "Notification active"))
                if (json.optInt("progress", -1) >= 0) add(t("Fortschritt ", "Progress ") + "${json.optInt("progress")}/${json.optInt("progressMax")}")
            }
            if (timerMeta.isNotEmpty()) addCardLine(card, timerMeta.joinToString(" · "), 12f, accent)
            val time = json.optLong("postedAt", json.optLong("postTime", 0L))
            if (time > 0) addCardLine(card, t("Aktualisiert um ", "Updated at ") + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(time)), 12f, muted)
            val pkg = json.optString("package")
            if (pkg.isNotBlank()) addCardLine(card, pkg, 10f, muted)
        } catch (_: Exception) {
            addCardLine(card, t("Timer-Status empfangen", "Timer state received"), 16f, bright, true)
            addCardLine(card, t("Diagnosedaten konnten nicht gelesen werden", "Diagnostic data could not be read"), 12f, muted)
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
        view.text = t("Noch übrig: ", "Remaining: ") + TimerStateLogic.formatDuration(remainingNow) +
            if (paused) t(" · pausiert", " · paused") else ""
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
            t("Letzte Steuerung: ", "Last command: ") + "$command – $stage" +
                if (detail.isNotBlank()) "\n$detail" else ""
        } ?: t("Warte auf Rückmeldung der Watch.", "Waiting for the watch's answer.")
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
