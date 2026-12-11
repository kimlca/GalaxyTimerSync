package de.timersync.phone

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import de.timersync.common.BackgroundHealth
import de.timersync.common.DiagnosticLog
import de.timersync.common.DownloadProgress
import de.timersync.common.ReleaseUpdater
import de.timersync.common.SyncProtocol
import de.timersync.common.SystemSettings
import de.timersync.common.showUpdateProgress
import de.timersync.phone.PhoneUi.actionButton
import de.timersync.phone.PhoneUi.addHeader
import de.timersync.phone.PhoneUi.card
import de.timersync.phone.PhoneUi.dp
import de.timersync.phone.PhoneUi.matchWrap
import de.timersync.phone.PhoneUi.sectionTitle
import de.timersync.phone.PhoneUi.setupScreen

/**
 * Settings, reached from the bottom of the timer overview ([MainActivity]): the
 * permissions the app depends on (with a direct way to fix them), the mirror
 * notification switch and updates. Everything for testing and troubleshooting
 * lives one level deeper in [DiagnosticsActivity].
 */
class SettingsActivity : Activity() {
    private lateinit var prefs: SharedPreferences
    private lateinit var listenerRow: PermissionRow
    private lateinit var notificationRow: PermissionRow
    private lateinit var clockRow: PermissionRow
    private lateinit var batteryRow: PermissionRow
    private lateinit var pauseRow: PermissionRow
    private lateinit var mirrorSwitch: Switch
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

    /** One permission: label, state line and a button that leads to the fix. */
    private inner class PermissionRow(title: String, private val fixLabel: String, private val fix: () -> Unit) {
        val view: LinearLayout = card()
        private val state = TextView(this@SettingsActivity).apply { textSize = 13f }
        private val button = actionButton(fixLabel) { fix() }

        init {
            view.addView(TextView(this@SettingsActivity).apply {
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
        addHeader(root, "Einstellungen")

        // Permissions the app depends on.
        root.addView(sectionTitle("BERECHTIGUNGEN"))
        listenerRow = PermissionRow("Samsung-Timer lesen", "Benachrichtigungszugriff öffnen") {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        root.addView(listenerRow.view, matchWrap())
        notificationRow = PermissionRow("Benachrichtigungen senden", "Erlauben") { requestNotificationPermission() }
        root.addView(notificationRow.view, matchWrap())
        clockRow = PermissionRow("Samsung-Uhr-App lesen (optional)", "Bedienungshilfen öffnen") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        clockRow.view.addView(TextView(this).apply {
            text = "Ist die Samsung-Uhr-App offen, blendet Samsung seine Timer-Benachrichtigung aus. " +
                "Mit dieser Bedienungshilfe liest die App die Restzeit dann direkt aus der Uhr-App, " +
                "und die Watch verliert den Timer nicht. Unter „Installierte Apps“ → " +
                "„Galaxy Timer Sync – Samsung-Uhr lesen“ einschalten. Ist der Schalter gesperrt: " +
                "App-Info → ⋮ → „Eingeschränkte Einstellungen zulassen“."
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        root.addView(clockRow.view, matchWrap())

        // Background: so the app still reacts after days without being opened.
        root.addView(sectionTitle("HINTERGRUND"))
        batteryRow = PermissionRow("Akku: nicht eingeschränkt", "Freigeben") {
            BackgroundHealth.requestBatteryUnrestricted(this)
        }
        batteryRow.view.addView(TextView(this).apply {
            text = "Zusätzlich empfohlen: Einstellungen → Akku → Hintergrund-Nutzungsbeschränkungen → " +
                "„Apps, die nie in den Standby-Modus versetzt werden“ → Galaxy Timer Sync hinzufügen. " +
                "Diese Liste kann die App nicht selbst prüfen."
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        batteryRow.view.addView(actionButton("App-Info öffnen") { BackgroundHealth.openAppDetails(this) })
        root.addView(batteryRow.view, matchWrap())
        pauseRow = PermissionRow("Nicht pausieren, wenn ungenutzt", "Einstellung öffnen") {
            BackgroundHealth.openPauseSettings(this)
        }
        root.addView(pauseRow.view, matchWrap())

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
                WatchTimerNotification.update(this@SettingsActivity, prefs.getString("remote_state", null))
            }
        }
        settings.addView(mirrorSwitch)
        settings.addView(Switch(this).apply {
            text = "Bei Timerende benachrichtigen"
            textSize = 16f
            setTextColor(PhoneUi.BRIGHT)
            setPadding(0, dp(12), 0, 0)
            isChecked = prefs.getBoolean(SyncProtocol.PREF_END_ALERT, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(SyncProtocol.PREF_END_ALERT, checked).apply()
            }
        })
        settings.addView(TextView(this).apply {
            text = "Meldet mit Ton, wenn ein Timer der Uhr abgelaufen ist. Ausgelöst wird das vom " +
                "tatsächlichen Ende auf der Uhr, nicht von einer Rechnung auf dem Handy."
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        if (WatchTimerNotification.isSamsung()) {
            settings.addView(Switch(this).apply {
                text = "Samsung-Timerkarte (experimentell)"
                textSize = 16f
                setTextColor(PhoneUi.BRIGHT)
                setPadding(0, dp(12), 0, 0)
                isChecked = prefs.getBoolean(WatchTimerNotification.PREF_SAMSUNG_CARD, false)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(WatchTimerNotification.PREF_SAMSUNG_CARD, checked).apply()
                    WatchTimerNotification.refresh(this@SettingsActivity)
                }
            })
            settings.addView(TextView(this).apply {
                text = "Fragt One UI nach der Karte der Samsung-Uhr-App mit großer, laufender Restzeit. " +
                    "Samsung zeigt sie eventuell nur für freigegebene Apps. Verschwindet der Timer " +
                    "dadurch aus der Now Bar, schalte das wieder aus."
                textSize = 12f
                setTextColor(PhoneUi.MUTED)
                setPadding(0, dp(6), 0, 0)
            })
        }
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

        // Watch app: install and set up over Wireless debugging, no computer needed.
        root.addView(sectionTitle("UHR-APP"))
        root.addView(card().apply {
            addView(TextView(this@SettingsActivity).apply {
                text = "Watch-App ohne Computer installieren und auf der Uhr Benachrichtigungszugriff, " +
                    "Bedienungshilfe und Akku freigeben. Die Uhr wird im WLAN automatisch gefunden; " +
                    "du gibst nur den Kopplungscode ein."
                textSize = 12f
                setTextColor(PhoneUi.MUTED)
            })
            addView(actionButton("Uhr per WLAN einrichten") {
                startActivity(Intent(this@SettingsActivity, WatchSetupActivity::class.java))
            })
        }, matchWrap())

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
            setOnClickListener { startActivity(Intent(this@SettingsActivity, DiagnosticsActivity::class.java)) }
        }, matchWrap())
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refreshPermissions()
        // Show a timer that is already running on the watch right away.
        WatchTimerNotification.update(this, prefs.getString("remote_state", null))
    }

    private fun refreshPermissions() {
        when (PhonePermissions.listenerState(this)) {
            BackgroundHealth.ListenerState.CONNECTED ->
                listenerRow.show(true, "Benachrichtigungszugriff aktiv", "")
            BackgroundHealth.ListenerState.NOT_CONNECTED -> listenerRow.show(
                false, "",
                "Erteilt, aber von Android nicht verbunden. Neu angefordert; sonst Zugriff aus- und wieder einschalten"
            )
            BackgroundHealth.ListenerState.MISSING -> listenerRow.show(
                false, "",
                "Benachrichtigungszugriff fehlt: ohne ihn sieht die App den Samsung-Timer nicht"
            )
        }
        batteryRow.show(
            BackgroundHealth.isBatteryUnrestricted(this),
            "Nicht eingeschränkt",
            "Eingeschränkt: One UI kann die App nach Tagen ohne Nutzung schlafen legen"
        )
        val pauseExempt = BackgroundHealth.isExemptFromPausing(this)
        pauseRow.view.visibility = if (pauseExempt == null) View.GONE else View.VISIBLE
        pauseRow.show(
            pauseExempt != false,
            if (BackgroundHealth.isPausingExemptBySystem(this)) {
                "Geschützt: Android pausiert Apps mit Benachrichtigungszugriff nie. " +
                    "Darum ist der Schalter „App verwalten, wenn ungenutzt“ ausgegraut."
            } else {
                "Aus: Android pausiert die App nicht"
            },
            "An: Android kann die App nach längerer Nichtnutzung pausieren. „App-Aktivität pausieren“ ausschalten"
        )
        notificationRow.show(
            hasNotificationPermission(),
            "Erlaubt",
            "Nicht erlaubt: der Uhr-Timer kann nicht als Benachrichtigung erscheinen"
        )
        clockRow.show(
            SystemSettings.isAccessibilityServiceEnabled(this, ClockAccessibilityService::class.java),
            "Aktiv",
            "Aus: bei geöffneter Samsung-Uhr-App verliert die Watch den Handy-Timer"
        )
    }

    private fun hasNotificationPermission(): Boolean = PhonePermissions.canPostNotifications(this)

    private fun requestNotificationPermission() = PhonePermissions.requestNotifications(this, prefs)

    private fun installedVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
}
