package de.timersync.phone

import de.timersync.common.SystemSettings
import de.timersync.common.DiagnosticLog
import de.timersync.common.DownloadProgress
import de.timersync.common.ReleaseUpdater
import de.timersync.common.showUpdateProgress
import de.timersync.common.TimerStateLogic
import de.timersync.common.SyncProtocol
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
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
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
    private lateinit var updateProgress: ProgressBar
    private val updateListener = object : ReleaseUpdater.Listener {
        override fun onStatus(message: String) {
            updateStatus.text = message
        }

        override fun onProgress(progress: DownloadProgress?) {
            showUpdateProgress(updateProgress, progress)
        }
    }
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
            key == "watch_session_report" || key == "last_watch_command_result" ||
            key == "last_watch_command_state_result" || key == "last_phone_to_watch_command_send_status") {
            refreshDiagnosticControls()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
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
            text = "GALAXY TIMER SYNC"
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
        updateProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        root.addView(updateProgress, matchWrap())
        root.addView(actionButton("Nach Updates suchen") {
            ReleaseUpdater.check(this, "phone", preferWifi = false, listener = updateListener)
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
                        SyncProtocol.PATH_TIMER_COMMAND,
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
