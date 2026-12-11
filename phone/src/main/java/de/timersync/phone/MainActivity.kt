package de.timersync.phone

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import com.google.android.gms.wearable.Wearable
import de.timersync.common.DiagnosticLog
import de.timersync.common.DownloadProgress
import de.timersync.common.ReleaseUpdater
import de.timersync.common.SyncProtocol
import de.timersync.common.SystemSettings
import de.timersync.common.TimerMirror
import de.timersync.common.showUpdateProgress
import de.timersync.phone.PhoneUi.actionButton
import de.timersync.phone.PhoneUi.addHeader
import de.timersync.phone.PhoneUi.card
import de.timersync.phone.PhoneUi.dp
import de.timersync.phone.PhoneUi.matchWrap
import de.timersync.phone.PhoneUi.sectionTitle
import de.timersync.phone.PhoneUi.setupScreen
import org.json.JSONObject

/**
 * Main menu: what the user needs day to day. Current timers at a glance, the
 * permissions the app depends on (with a direct way to fix them), the mirror
 * notification switch and updates. Everything for testing and troubleshooting
 * lives in [DiagnosticsActivity].
 */
class MainActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var watchConnection: TextView
    private lateinit var watchTimer: TextView
    private lateinit var phoneTimer: TextView
    private lateinit var listenerRow: PermissionRow
    private lateinit var notificationRow: PermissionRow
    private lateinit var mirrorSwitch: Switch
    private lateinit var updateStatus: TextView
    private lateinit var updateProgress: ProgressBar

    private val uiHandler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            refreshTimers()
            uiHandler.postDelayed(this, 1_000L)
        }
    }

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "local_state" || key == "remote_state") refreshTimers()
    }

    private val updateListener = object : ReleaseUpdater.Listener {
        override fun onStatus(message: String) {
            updateStatus.text = message
        }

        override fun onProgress(progress: DownloadProgress?) {
            showUpdateProgress(updateProgress, progress)
        }
    }

    /** One permission: label, state line and a button that leads to the fix. */
    private inner class PermissionRow(title: String, private val fixLabel: String, private val fix: () -> Unit) {
        val view: LinearLayout = card()
        private val state = TextView(this@MainActivity).apply { textSize = 13f }
        private val button = actionButton(fixLabel) { fix() }

        init {
            view.addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 16f
                setTextColor(PhoneUi.BRIGHT)
            })
            view.addView(state)
            view.addView(button)
        }

        fun show(ok: Boolean, okText: String, missingText: String) {
            state.text = if (ok) "●  $okText" else "○  $missingText"
            state.setTextColor(if (ok) PhoneUi.GREEN else PhoneUi.WARNING)
            button.visibility = if (ok) View.GONE else View.VISIBLE
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(SyncProtocol.PREFS, MODE_PRIVATE)
        DiagnosticLog.advertiseCapability(this, "phone")
        val root = setupScreen()
        addHeader(root, "Deine Timer")

        // Timers at a glance.
        val timers = card()
        watchConnection = TextView(this).apply {
            textSize = 13f
            setTextColor(PhoneUi.MUTED)
        }
        watchTimer = TextView(this).apply {
            textSize = 18f
            setTextColor(PhoneUi.BRIGHT)
            setPadding(0, dp(8), 0, 0)
        }
        phoneTimer = TextView(this).apply {
            textSize = 18f
            setTextColor(PhoneUi.BRIGHT)
            setPadding(0, dp(4), 0, 0)
        }
        timers.addView(watchConnection)
        timers.addView(watchTimer)
        timers.addView(phoneTimer)
        root.addView(timers, matchWrap())

        // Permissions the app depends on.
        root.addView(sectionTitle("BERECHTIGUNGEN"))
        listenerRow = PermissionRow("Samsung-Timer lesen", "Benachrichtigungszugriff öffnen") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        root.addView(listenerRow.view, matchWrap())
        notificationRow = PermissionRow("Benachrichtigungen senden", "Erlauben") { requestNotificationPermission() }
        root.addView(notificationRow.view, matchWrap())

        // Settings.
        root.addView(sectionTitle("EINSTELLUNGEN"))
        val settings = card()
        mirrorSwitch = Switch(this).apply {
            text = "Uhr-Timer als Benachrichtigung"
            textSize = 16f
            setTextColor(PhoneUi.BRIGHT)
            isChecked = prefs.getBoolean(SyncProtocol.PREF_MIRROR_NOTIFICATION, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(SyncProtocol.PREF_MIRROR_NOTIFICATION, checked).apply()
                WatchTimerNotification.update(this@MainActivity, prefs.getString("remote_state", null))
            }
        }
        settings.addView(mirrorSwitch)
        settings.addView(TextView(this).apply {
            text = "Ein Timer der Uhr erscheint hier als Benachrichtigung mit Pause, Fortsetzen und " +
                "Abbrechen. Für die Now Bar braucht One UI eventuell die Entwickleroption " +
                "„Live-Benachrichtigungen für alle Apps“."
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        settings.addView(actionButton("Entwickleroptionen öffnen") {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        })
        root.addView(settings, matchWrap())

        // Updates.
        root.addView(sectionTitle("UPDATES"))
        val updates = card()
        updateStatus = TextView(this).apply {
            text = "Version ${installedVersion()} · Updates werden nur auf Knopfdruck gesucht."
            textSize = 13f
            setTextColor(PhoneUi.MUTED)
        }
        updateProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        updates.addView(updateStatus)
        updates.addView(updateProgress)
        updates.addView(actionButton("Nach Updates suchen") {
            ReleaseUpdater.check(this, "phone", preferWifi = false, listener = updateListener)
        })
        root.addView(updates, matchWrap())

        root.addView(sectionTitle("FEHLERSUCHE"))
        root.addView(Button(this).apply {
            text = "Diagnose öffnen"
            setOnClickListener { startActivity(Intent(this@MainActivity, DiagnosticsActivity::class.java)) }
        }, matchWrap())

        // Ask once on first start; later the permission row offers the way to the settings.
        if (!hasNotificationPermission() && !hasAskedBefore()) requestNotificationPermission()
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        refreshPermissions()
        refreshWatchConnection()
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
        refreshPermissions()
        // Show a timer that is already running on the watch right away.
        WatchTimerNotification.update(this, prefs.getString("remote_state", null))
    }

    private fun refreshPermissions() {
        listenerRow.show(
            SystemSettings.isNotificationListenerEnabled(this, TimerNotificationListener::class.java),
            "Benachrichtigungszugriff aktiv",
            "Benachrichtigungszugriff fehlt: ohne ihn sieht die App den Samsung-Timer nicht"
        )
        notificationRow.show(
            hasNotificationPermission(),
            "Erlaubt",
            "Nicht erlaubt: der Uhr-Timer kann nicht als Benachrichtigung erscheinen"
        )
    }

    private fun refreshWatchConnection() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                watchConnection.text = if (nodes.isEmpty()) {
                    "○  Keine Uhr verbunden"
                } else {
                    "●  Verbunden mit ${nodes.joinToString { it.displayName }}"
                }
            }
            .addOnFailureListener { watchConnection.text = "○  Verbindung zur Uhr nicht prüfbar" }
    }

    private fun refreshTimers() {
        watchTimer.text = "Uhr: ${summary(prefs.getString("remote_state", null))}"
        phoneTimer.text = "Handy: ${summary(prefs.getString("local_state", null))}"
    }

    private fun summary(raw: String?): String {
        val state = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        return TimerMirror.describe(TimerMirror.evaluate(state, System.currentTimeMillis()))
    }

    private fun hasNotificationPermission(): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) || !hasAskedBefore()) {
            prefs.edit().putBoolean("notification_permission_asked", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            // Android no longer shows the dialog after repeated denials: open the app's settings.
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    private fun hasAskedBefore(): Boolean = prefs.getBoolean("notification_permission_asked", false)

    private fun installedVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
}
