package de.timersync.phone

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.gms.wearable.Wearable
import de.timersync.common.BackgroundHealth
import de.timersync.common.DiagnosticLog
import de.timersync.common.Lang.t
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerCommandSender
import de.timersync.common.TimerMirror
import de.timersync.common.TimerStateLogic
import de.timersync.phone.PhoneUi.actionButton
import de.timersync.phone.PhoneUi.addHeader
import de.timersync.phone.PhoneUi.card
import de.timersync.phone.PhoneUi.dp
import de.timersync.phone.PhoneUi.matchWrap
import de.timersync.phone.PhoneUi.setupScreen
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/**
 * Start screen, like the Samsung timer app: the Galaxy Watch timer with its
 * remaining time and Pause/Resume/Cancel. Tapping the "Uhr-Timer" notification
 * opens this screen. Permissions, settings, updates and diagnostics are behind
 * "Einstellungen" at the bottom; a hint appears here only if setup is incomplete.
 */
class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var connection: TextView
    private lateinit var label: TextView
    private lateinit var time: TextView
    private lateinit var stateLine: TextView
    private lateinit var controls: LinearLayout
    private lateinit var pauseResume: android.widget.Button
    private lateinit var feedback: TextView
    private lateinit var setupHint: LinearLayout
    private lateinit var setupProblems: TextView
    private var view: TimerMirror.View = TimerMirror.View(TimerMirror.Kind.GONE)

    // While the screen is visible the countdown is redrawn once per second;
    // nothing runs while the app is in the background.
    private val uiHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshTimer()
            uiHandler.postDelayed(this, 1_000L)
        }
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refreshTimer() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        DiagnosticLog.advertiseCapability(this, "phone")
        val root = setupScreen()
        addHeader(root, t("Uhr-Timer", "Watch timer"))

        val timerCard = card().apply { gravity = Gravity.CENTER_HORIZONTAL }
        connection = TextView(this).apply {
            textSize = 13f
            setTextColor(PhoneUi.MUTED)
        }
        label = TextView(this).apply {
            textSize = 16f
            setTextColor(PhoneUi.MUTED)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }
        time = TextView(this).apply {
            textSize = 64f
            setTextColor(PhoneUi.BRIGHT)
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            fontFeatureSettings = "tnum" // digits of equal width: the time does not jump
            gravity = Gravity.CENTER
        }
        stateLine = TextView(this).apply {
            textSize = 15f
            setTextColor(PhoneUi.MUTED)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(12))
        }
        pauseResume = actionButton(t("Pause", "Pause")) { send(if (view.kind == TimerMirror.Kind.RUNNING) "pause" else "resume") }
        controls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // Same order as Samsung's timer: Abbrechen on the left, Pause/Fortsetzen on the right.
            addView(actionButton(t("Abbrechen", "Cancel")) { send("cancel") },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                })
            addView(pauseResume, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        feedback = TextView(this).apply {
            textSize = 13f
            setTextColor(PhoneUi.WARNING)
            gravity = Gravity.CENTER
            setPadding(0, dp(6), 0, 0)
        }
        timerCard.addView(connection, matchWrap())
        timerCard.addView(label, matchWrap())
        timerCard.addView(time, matchWrap())
        timerCard.addView(stateLine, matchWrap())
        timerCard.addView(controls, matchWrap())
        timerCard.addView(feedback, matchWrap())
        root.addView(timerCard, matchWrap())

        // Shown only while something is missing (PhonePermissions.problems).
        setupProblems = TextView(this).apply {
            textSize = 13f
            setTextColor(PhoneUi.MUTED)
        }
        setupHint = card().apply {
            addView(TextView(this@MainActivity).apply {
                text = t("Einrichtung unvollständig", "Setup incomplete")
                textSize = 16f
                setTextColor(PhoneUi.WARNING)
            })
            addView(setupProblems)
            addView(actionButton(t("Einstellungen öffnen", "Open settings")) { openSettings() })
        }
        root.addView(setupHint, matchWrap())

        root.addView(View(this), LinearLayout.LayoutParams(1, dp(16)))
        root.addView(actionButton(t("Einstellungen", "Settings")) { openSettings() }, matchWrap())

        // Ask once on first start; later the settings offer the way to the system settings.
        if (!PhonePermissions.canPostNotifications(this) && !PhonePermissions.hasAskedBefore(prefs)) {
            PhonePermissions.requestNotifications(this, prefs)
        }
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        BackgroundHealth.ensureListenerBound(this, TimerNotificationListener::class.java, "phone", "App geöffnet")
        refreshSetupHint()
        refreshConnection()
        uiHandler.removeCallbacks(ticker)
        uiHandler.post(ticker)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(ticker)
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onPause()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshSetupHint()
        WatchTimerNotification.update(this, prefs.getString("remote_state", null))
    }

    private fun refreshSetupHint() {
        val problems = PhonePermissions.problems(this)
        setupProblems.text = problems.joinToString("\n") { "•  $it" }
        setupHint.visibility = if (problems.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun refreshTimer() {
        val now = System.currentTimeMillis()
        val state = prefs.getString("remote_state", null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        view = TimerMirror.evaluate(state, now)
        val active = view.kind == TimerMirror.Kind.RUNNING || view.kind == TimerMirror.Kind.PAUSED
        label.text = view.label
        label.visibility = if (active && view.label.isNotEmpty()) View.VISIBLE else View.GONE
        when (view.kind) {
            TimerMirror.Kind.RUNNING -> {
                time.text = TimerStateLogic.formatDuration(view.remainingMs)
                stateLine.text = t("Läuft · endet um ", "Running · ends at ") +
                    DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(view.endEpochMs))
                pauseResume.text = t("Pause", "Pause")
            }
            TimerMirror.Kind.PAUSED -> {
                time.text = TimerStateLogic.formatDuration(view.remainingMs)
                stateLine.text = t("Pausiert", "Paused")
                pauseResume.text = t("Fortsetzen", "Resume")
            }
            TimerMirror.Kind.UNCHANGED -> {
                time.text = "00:00"
                stateLine.text = t("Timer erkannt, Restzeit unbekannt", "Timer found, remaining time unknown")
                pauseResume.text = t("Pause", "Pause")
            }
            TimerMirror.Kind.GONE -> {
                time.text = "00:00"
                stateLine.text = t(
                    "Kein Timer auf der Uhr.\nStarte einen in der Timer-App der Uhr.",
                    "No timer on the watch.\nStart one in the watch's timer app."
                )
            }
        }
        time.setTextColor(if (active) PhoneUi.BRIGHT else PhoneUi.MUTED)
        controls.visibility = if (view.kind == TimerMirror.Kind.GONE) View.GONE else View.VISIBLE
        val message = TimerCommandSender.feedback(this, TimerCommandSender.Sender.PHONE, now)
        feedback.text = message.orEmpty()
        feedback.visibility = if (message == null) View.GONE else View.VISIBLE
    }

    private fun refreshConnection() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                connection.text = if (nodes.isEmpty()) t("○  Keine Uhr verbunden", "○  No watch connected")
                else "●  ${nodes.joinToString { it.displayName }}"
                connection.setTextColor(if (nodes.isEmpty()) PhoneUi.WARNING else PhoneUi.GREEN)
            }
            .addOnFailureListener {
                connection.text = t("○  Verbindung zur Uhr nicht prüfbar", "○  Cannot check the watch connection")
                connection.setTextColor(PhoneUi.WARNING)
            }
    }

    private fun send(command: String) {
        TimerCommandSender.send(this, TimerCommandSender.Sender.PHONE, command, "Handy-App") { refreshTimer() }
    }

    private fun openSettings() {
        startActivity(Intent(this, SettingsActivity::class.java))
    }
}
