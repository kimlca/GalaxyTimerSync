package de.timersync.wear

import de.timersync.common.SystemSettings
import de.timersync.common.DiagnosticLog
import de.timersync.common.DownloadProgress
import de.timersync.common.ReleaseUpdater
import de.timersync.common.showUpdateProgress
import de.timersync.common.TimerStateLogic
import de.timersync.common.SyncProtocol
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var state: TextView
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
    private lateinit var accessibilityStatus: TextView
    private lateinit var commandStatus: TextView
    private lateinit var prefs: SharedPreferences
    private val uiHandler = Handler(Looper.getMainLooper())
    private val refreshTicker = object : Runnable {
        override fun run() {
            refresh()
            uiHandler.postDelayed(this, 1_000L)
        }
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "local_state" || key == "remote_state") refresh()
        if (key == "last_watch_to_phone_command_result" ||
            key == "last_watch_to_phone_command_state_result" ||
            key == "last_watch_to_phone_command_send_status") refreshCommandStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        DiagnosticLog.advertiseCapability(this, "watch")

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(18, 20, 18, 20)
        }

        content.addView(TextView(this).apply {
            text = "Galaxy Timer Sync"
            textSize = 20f
        })

        status = TextView(this).apply {
            textSize = 13f
            setPadding(0, 8, 0, 8)
        }
        content.addView(status)

        updateStatus = TextView(this).apply {
            text = "Updates werden nur auf Knopfdruck gesucht."
            textSize = 12f
            setPadding(0, 10, 0, 6)
        }
        content.addView(updateStatus)
        updateProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        content.addView(updateProgress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        content.addView(Button(this).apply {
            text = "Nach Updates suchen"
            setOnClickListener {
                // Prefer Wi-Fi: the default route on the watch is usually the slow Bluetooth proxy.
                ReleaseUpdater.check(this@MainActivity, "watch", preferWifi = true, listener = updateListener)
            }
        })
        content.addView(Button(this).apply {
            text = "Samsung-Timer öffnen"
            setOnClickListener { openSamsungTimer() }
        })
        accessibilityStatus = TextView(this).apply {
            textSize = 12f
            setPadding(0, 8, 0, 4)
        }
        content.addView(accessibilityStatus)
        content.addView(Button(this).apply {
            text = "Timer-Oberfläche beobachten aktivieren"
            setOnClickListener {
                runCatching {
                    startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                }.onFailure { error ->
                    accessibilityStatus.text =
                        "Bedienungshilfen-Einstellungen konnten nicht geöffnet werden: ${error.javaClass.simpleName}"
                }
            }
        })

        state = TextView(this).apply {
            textSize = 13f
            setPadding(0, 12, 0, 16)
        }
        content.addView(state)

        listOf(
            "pause" to "Handy-Timer pausieren",
            "resume" to "Handy-Timer fortsetzen",
            "cancel" to "Handy-Timer abbrechen"
        ).forEach { (command, label) ->
            content.addView(Button(this).apply {
                text = label
                setOnClickListener { sendCommand(command) }
            })
        }
        commandStatus = TextView(this).apply {
            textSize = 12f
            setPadding(0, 8, 0, 4)
        }
        content.addView(commandStatus)

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(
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
        refreshCommandStatus()
        uiHandler.removeCallbacks(refreshTicker)
        uiHandler.post(refreshTicker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(refreshTicker)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onPause()
    }

    private fun refresh() {
        val enabled = SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java)

        status.text = if (enabled) {
            "Benachrichtigungszugriff: aktiv"
        } else {
            "Benachrichtigungszugriff: fehlt (ADB-Freigabe erforderlich)"
        }
        val accessibilityEnabled = isTimerAccessibilityEnabled()
        val lastObservation = prefs.getLong("accessibility_last_snapshot_at", 0L)
        accessibilityStatus.text = when {
            accessibilityEnabled && lastObservation > 0L ->
                "Timer-Oberflächenbeobachtung: aktiv · letzte Erfassung " +
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(lastObservation))
            accessibilityEnabled ->
                "Timer-Oberflächenbeobachtung: aktiv · wartet auf geöffnete Samsung-Timer-App"
            else ->
                "Timer-Oberflächenbeobachtung: noch nicht aktiviert"
        }

        val local = prefs.getString("local_state", null)
        val remote = prefs.getString("remote_state", null)

        state.text = "UHR-TIMER\n${formatState(local, "Noch kein Timer erkannt.")}" +
            "\n\nHANDY-TIMER\n${formatState(remote, "Noch kein Handy-Timer empfangen.")}"
    }

    private fun formatState(raw: String?, emptyText: String): String {
        if (raw.isNullOrBlank()) return emptyText
        return try {
            val json = JSONObject(raw)
            val statusValue = TimerStateLogic.effectiveStatus(
                json.optString("status"), json.optString("timerStatus")
            )
            val title = json.optString("title")
            val text = json.optString("text")
            val bigText = json.optString("bigText")
            val infoText = json.optString("infoText")
            val summaryText = json.optString("summaryText")
            val packageName = json.optString("package")
            val postedAt = json.optLong("postedAt", json.optLong("postTime", 0L))
            val actionLabels = json.optString("actions").ifBlank { "Keine Aktionen auslesbar" }
            val secondaryInfo = json.optString("secondaryInfo")
            val timerDisplayText = json.optString("timerDisplayText")
            val runningKnown = json.has("timerChronometerRunning") &&
                !json.isNull("timerChronometerRunning")
            val timerChronometerRunning = json.optBoolean("timerChronometerRunning")
            val remainingAtCapture = json.optLong("remainingAtCaptureMs", -1L)
            // Without a readable remaining time a "false" flag only means "not reported".
            val paused = TimerStateLogic.isPaused(
                statusValue, runningKnown && remainingAtCapture >= 0L, timerChronometerRunning
            )
            val remainingNow = TimerStateLogic.remainingNowMs(
                remainingAtCapture,
                json.optLong("capturedAtEpochMs", 0L),
                paused,
                System.currentTimeMillis()
            )
            val remainingText = if (remainingNow >= 0L) {
                "Restzeit: ${TimerStateLogic.formatDuration(remainingNow)}" +
                    if (paused) " (pausiert)" else ""
            } else {
                "Restzeit nicht auslesbar"
            }
            val flags = buildList {
                if (json.optBoolean("usesChronometer")) add("Chronometer aktiv")
                if (json.optBoolean("chronometerCountDown")) add("Countdown-Chronometer")
                if (json.optBoolean("ongoing")) add("Laufende Benachrichtigung")
                if (json.optInt("progress", -1) >= 0) {
                    add("Fortschritt ${json.optInt("progress")} / ${json.optInt("progressMax")}")
                }
                if (json.optBoolean("progressIndeterminate")) add("Unbestimmter Fortschritt")
            }.joinToString(", ").ifBlank { "Keine Chronometer-/Fortschrittsdaten" }

            val description = when (statusValue) {
                "notification_removed" -> "Timer-Benachrichtigung entfernt"
                else -> listOf(title, text, bigText, infoText, summaryText)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("\n")
                    .ifBlank { "Benachrichtigung erkannt (kein sichtbarer Timertext)" }
            }

            val source = if (json.optString("source") == "watch") "Uhr" else "Handy"
            val time = if (postedAt > 0L) {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(postedAt))
            } else {
                "unbekannt"
            }
            val customBundle = json.optJSONObject("customDisplayBundle")
                ?.toString()
                ?.take(500)
                ?.ifBlank { "leer" } ?: "nicht vorhanden"
            val samsungDisplay = listOf(secondaryInfo, timerDisplayText)
                .filter { it.isNotBlank() }
                .distinct()
                .joinToString(" · ")
                .ifBlank { "nicht vorhanden" }
            val samsungChronometer = when {
                timerChronometerRunning -> "Samsung-Timer: läuft"
                paused -> "Samsung-Timer: pausiert"
                else -> "Samsung-Timer: Laufstatus nicht gemeldet"
            }

            "$description\nQuelle: $source\nPaket: ${packageName.ifBlank { "unbekannt" }}\nAktionen: $actionLabels\nSamsung-Anzeige: $samsungDisplay\n$samsungChronometer\n$remainingText\nTimer-Metadaten: $flags\nSamsung-Zusatzdaten: $customBundle\nZuletzt aktualisiert: $time"
        } catch (_: Exception) {
            raw
        }
    }


    private fun isTimerAccessibilityEnabled(): Boolean {
        return SystemSettings.isAccessibilityServiceEnabled(this, SamsungTimerAccessibilityService::class.java)
    }

    private fun refreshCommandStatus() {
        val candidates = listOf(
            prefs.getString("last_watch_to_phone_command_result", null),
            prefs.getString("last_watch_to_phone_command_state_result", null)
        ).mapNotNull { raw -> runCatching { raw?.let { JSONObject(it) } }.getOrNull() }
        val latest = candidates.maxByOrNull { it.optLong("time", 0L) }
        val sendStatus = runCatching {
            prefs.getString("last_watch_to_phone_command_send_status", null)?.let { JSONObject(it) }
        }.getOrNull()
        val shown = latest ?: sendStatus
        commandStatus.text = shown?.let { result ->
            val detail = result.optString("detail")
            "Handy-Steuerung: ${result.optString("command")} – ${result.optString("status")}" +
                if (detail.isNotBlank()) "\n$detail" else ""
        } ?: "Warte auf Rückmeldung vom Handy."
    }

    private fun openSamsungTimer() {
        val targetPackage = SyncProtocol.WATCH_TIMER_PACKAGE
        val launchIntent = packageManager.getLaunchIntentForPackage(targetPackage)
        if (launchIntent == null) {
            DiagnosticLog.record(
                this, "watch", "Samsung-Timer kann nicht direkt geöffnet werden: keine Launcher-Activity gefunden",
                type = "timer_ui", action = "open", result = "launch_intent_missing",
                detail = "package=$targetPackage"
            )
            state.text = "Samsung-Timer konnte nicht direkt geöffnet werden. Paket installiert, aber keine Launcher-Activity gefunden."
            return
        }

        runCatching {
            startActivity(launchIntent)
        }.onSuccess {
            DiagnosticLog.record(
                this, "watch", "Originale Samsung-Timer-App geöffnet",
                type = "timer_ui", action = "open", result = "launched",
                detail = "package=$targetPackage"
            )
        }.onFailure { error ->
            DiagnosticLog.record(
                this, "watch", "Öffnen der Samsung-Timer-App fehlgeschlagen: " + error.javaClass.simpleName,
                type = "timer_ui", action = "open", result = "failed",
                detail = error.message ?: ""
            )
            state.text = "Samsung-Timer konnte nicht geöffnet werden: " + error.javaClass.simpleName
        }
    }

    private fun sendCommand(command: String) {
        val pending = JSONObject()
            .put("command", command)
            .put("status", "sending")
            .put("time", System.currentTimeMillis())
            .toString()
        prefs.edit()
            .remove("last_watch_to_phone_command_result")
            .remove("last_watch_to_phone_command_state_result")
            .putString("last_watch_to_phone_command_send_status", pending)
            .apply()
        refreshCommandStatus()
        DiagnosticLog.record(
            this, "watch", "Steuerung in Watch-App gedrückt: " + command,
            type = "timer_control", action = command, result = "pressed"
        )
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    DiagnosticLog.record(this, "watch", "Timer-Befehl nicht übertragen: kein verbundenes Handy")
                    prefs.edit().putString(
                        "last_watch_to_phone_command_send_status",
                        JSONObject().put("command", command).put("status", "no_phone_connected")
                            .put("time", System.currentTimeMillis()).toString()
                    ).apply()
                    refreshCommandStatus()
                }
                nodes.forEach { node ->
                    Wearable.getMessageClient(this).sendMessage(
                        node.id,
                        SyncProtocol.PATH_TIMER_COMMAND,
                        command.toByteArray()
                    ).addOnSuccessListener {
                        prefs.edit().putString(
                            "last_watch_to_phone_command_send_status",
                            JSONObject().put("command", command).put("status", "sent_to_phone")
                                .put("time", System.currentTimeMillis()).toString()
                        ).apply()
                        refreshCommandStatus()
                        DiagnosticLog.record(this, "watch", "Timer-Befehl '" + command + "' an Handy gesendet")
                    }.addOnFailureListener { error ->
                        prefs.edit().putString(
                            "last_watch_to_phone_command_send_status",
                            JSONObject().put("command", command).put("status", "send_failed")
                                .put("detail", error.javaClass.simpleName)
                                .put("time", System.currentTimeMillis()).toString()
                        ).apply()
                        refreshCommandStatus()
                        DiagnosticLog.record(this, "watch", "Timer-Befehl '" + command + "' fehlgeschlagen: " + error.javaClass.simpleName)
                    }
                }
            }
            .addOnFailureListener { error ->
                prefs.edit().putString(
                    "last_watch_to_phone_command_send_status",
                    JSONObject().put("command", command).put("status", "connection_lookup_failed")
                        .put("detail", error.javaClass.simpleName)
                        .put("time", System.currentTimeMillis()).toString()
                ).apply()
                refreshCommandStatus()
                DiagnosticLog.record(this, "watch", "Handy-Verbindung fehlgeschlagen: " + error.javaClass.simpleName)
            }
    }
}
