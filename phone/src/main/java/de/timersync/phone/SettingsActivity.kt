package de.timersync.phone

import de.timersync.common.Lang.t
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
        addHeader(root, t("Einstellungen", "Settings"))

        // Permissions the app depends on.
        root.addView(sectionTitle(t("BERECHTIGUNGEN", "PERMISSIONS")))
        listenerRow = PermissionRow(t("Samsung-Timer lesen", "Read Samsung timer"), t("Benachrichtigungszugriff öffnen", "Open notification access")) {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        root.addView(listenerRow.view, matchWrap())
        notificationRow = PermissionRow(t("Benachrichtigungen senden", "Send notifications"), t("Erlauben", "Allow")) { requestNotificationPermission() }
        root.addView(notificationRow.view, matchWrap())
        clockRow = PermissionRow(t("Samsung-Uhr-App lesen (optional)", "Read Samsung Clock app (optional)"), t("Bedienungshilfen öffnen", "Open accessibility")) {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        clockRow.view.addView(TextView(this).apply {
            text = t(
                "Ist die Samsung-Uhr-App offen, blendet Samsung seine Timer-Benachrichtigung aus. " +
                    "Mit dieser Bedienungshilfe liest die App die Restzeit dann direkt aus der Uhr-App, " +
                    "und die Watch verliert den Timer nicht. Unter „Installierte Apps“ → " +
                    "„Galaxy Timer Sync – Samsung-Uhr lesen“ einschalten. Ist der Schalter gesperrt: " +
                    "App-Info → ⋮ → „Eingeschränkte Einstellungen zulassen“.",
                "While the Samsung Clock app is open, Samsung hides its timer notification. " +
                    "With this accessibility service the app reads the remaining time straight from " +
                    "the Clock app, so the watch does not lose the timer. Under \"Installed apps\" switch on " +
                    "\"Galaxy Timer Sync – Read Samsung Clock\". If the switch is locked: " +
                    "App info → ⋮ → \"Allow restricted settings\"."
            )
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        root.addView(clockRow.view, matchWrap())

        // Background: so the app still reacts after days without being opened.
        root.addView(sectionTitle(t("HINTERGRUND", "BACKGROUND")))
        batteryRow = PermissionRow(t("Akku: nicht eingeschränkt", "Battery: unrestricted"), t("Freigeben", "Allow")) {
            BackgroundHealth.requestBatteryUnrestricted(this)
        }
        batteryRow.view.addView(TextView(this).apply {
            text = t(
                "Zusätzlich empfohlen: Einstellungen → Akku → Hintergrund-Nutzungsbeschränkungen → " +
                    "„Apps, die nie in den Standby-Modus versetzt werden“ → Galaxy Timer Sync hinzufügen. " +
                    "Diese Liste kann die App nicht selbst prüfen.",
                "Also recommended: Settings → Battery → Background usage limits → " +
                    "\"Never sleeping apps\" → add Galaxy Timer Sync. " +
                    "The app cannot check this list itself."
            )
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        batteryRow.view.addView(actionButton(t("App-Info öffnen", "Open app info")) { BackgroundHealth.openAppDetails(this) })
        root.addView(batteryRow.view, matchWrap())
        pauseRow = PermissionRow(t("Nicht pausieren, wenn ungenutzt", "Do not pause when unused"), t("Einstellung öffnen", "Open setting")) {
            BackgroundHealth.openPauseSettings(this)
        }
        root.addView(pauseRow.view, matchWrap())

        // Settings.
        root.addView(sectionTitle(t("EINSTELLUNGEN", "SETTINGS")))
        val settings = card()
        mirrorSwitch = Switch(this).apply {
            text = t("Uhr-Timer als Benachrichtigung", "Watch timer as notification")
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
            text = t("Bei Timerende benachrichtigen", "Notify when the timer ends")
            textSize = 16f
            setTextColor(PhoneUi.BRIGHT)
            setPadding(0, dp(12), 0, 0)
            isChecked = prefs.getBoolean(SyncProtocol.PREF_END_ALERT, true)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(SyncProtocol.PREF_END_ALERT, checked).apply()
            }
        })
        settings.addView(TextView(this).apply {
            text = t(
                "Meldet mit Ton, wenn ein Timer der Uhr abgelaufen ist. Ausgelöst wird das vom " +
                    "tatsächlichen Ende auf der Uhr, nicht von einer Rechnung auf dem Handy.",
                "Alerts with sound when a watch timer has run out. It is triggered by the " +
                    "actual end on the watch, not by a calculation on the phone."
            )
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        if (WatchTimerNotification.isSamsung()) {
            settings.addView(Switch(this).apply {
                text = t("Samsung-Timerkarte in der Now Bar", "Samsung timer card in the Now Bar")
                textSize = 16f
                setTextColor(PhoneUi.BRIGHT)
                setPadding(0, dp(12), 0, 0)
                isChecked = WatchTimerNotification.samsungCardOn(this@SettingsActivity)
                setOnCheckedChangeListener { _, checked ->
                    prefs.edit().putBoolean(WatchTimerNotification.PREF_SAMSUNG_CARD, checked).apply()
                    WatchTimerNotification.refresh(this@SettingsActivity)
                }
            })
            settings.addView(TextView(this).apply {
                text = t(
                    "Zeigt den Uhr-Timer in der Now Bar wie die Samsung-Uhr-App: große, laufende " +
                        "Restzeit mit Pause-Knopf. Der Chip in der Statusleiste bleibt Androids " +
                        "tickende Live-Benachrichtigung. Nutzt nicht dokumentierte Samsung-Felder; " +
                        "verschwindet der Timer aus der Now Bar, schalte das aus.",
                    "Shows the watch timer in the Now Bar like the Samsung Clock app: large, ticking " +
                        "remaining time with a pause button. The status bar chip stays Android's " +
                        "ticking Live Update. Uses undocumented Samsung fields; if the timer " +
                        "disappears from the Now Bar, switch this off."
                )
                textSize = 12f
                setTextColor(PhoneUi.MUTED)
                setPadding(0, dp(6), 0, 0)
            })
        }
        settings.addView(TextView(this).apply {
            text = t(
                "Ein Timer der Uhr erscheint hier als Benachrichtigung mit Pause, Fortsetzen und " +
                    "Abbrechen. Für die Now Bar braucht One UI eventuell die Entwickleroption " +
                    "„Live-Benachrichtigungen für alle Apps“.",
                "A watch timer appears here as a notification with Pause, Resume and Cancel. " +
                    "For the Now Bar, One UI may need the developer option " +
                    "\"Live notifications for all apps\"."
            )
            textSize = 12f
            setTextColor(PhoneUi.MUTED)
            setPadding(0, dp(6), 0, 0)
        })
        settings.addView(actionButton(t("Entwickleroptionen öffnen", "Open developer options")) {
            runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
        })
        root.addView(settings, matchWrap())

        // Watch app: install and set up over Wireless debugging, no computer needed.
        root.addView(sectionTitle(t("UHR-APP", "WATCH APP")))
        root.addView(card().apply {
            addView(TextView(this@SettingsActivity).apply {
                text = t(
                    "Watch-App ohne Computer installieren und auf der Uhr Benachrichtigungszugriff, " +
                        "Bedienungshilfe und Akku freigeben. Die Uhr wird im WLAN automatisch gefunden; " +
                        "du gibst nur den Kopplungscode ein.",
                    "Install the watch app without a computer and grant notification access, the " +
                        "accessibility service and the battery exemption on the watch. The watch is found " +
                        "on the Wi-Fi automatically; you only type the pairing code."
                )
                textSize = 12f
                setTextColor(PhoneUi.MUTED)
            })
            addView(actionButton(t("Uhr per WLAN einrichten", "Set up watch over Wi-Fi")) {
                startActivity(Intent(this@SettingsActivity, WatchSetupActivity::class.java))
            })
        }, matchWrap())

        // Updates.
        root.addView(sectionTitle("UPDATES"))
        val updates = card()
        updateStatus = TextView(this).apply {
            text = t(
                "Version ${installedVersion()} · Updates werden nur auf Knopfdruck gesucht.",
                "Version ${installedVersion()} · Updates are only checked when you tap the button."
            )
            textSize = 13f
            setTextColor(PhoneUi.MUTED)
        }
        updateProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            visibility = View.GONE
        }
        updates.addView(updateStatus)
        updates.addView(updateProgress)
        updates.addView(actionButton(t("Nach Updates suchen", "Check for updates")) {
            ReleaseUpdater.check(this, "phone", preferWifi = false, listener = updateListener)
        })
        root.addView(updates, matchWrap())

        root.addView(sectionTitle(t("FEHLERSUCHE", "TROUBLESHOOTING")))
        root.addView(Button(this).apply {
            text = t("Diagnose öffnen", "Open diagnostics")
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
                listenerRow.show(true, t("Benachrichtigungszugriff aktiv", "Notification access active"), "")
            BackgroundHealth.ListenerState.NOT_CONNECTED -> listenerRow.show(
                false, "",
                t(
                    "Erteilt, aber von Android nicht verbunden. Neu angefordert; sonst Zugriff aus- und wieder einschalten",
                    "Granted, but not connected by Android. Requested again; otherwise switch the access off and on"
                )
            )
            BackgroundHealth.ListenerState.MISSING -> listenerRow.show(
                false, "",
                t(
                    "Benachrichtigungszugriff fehlt: ohne ihn sieht die App den Samsung-Timer nicht",
                    "Notification access is missing: without it the app cannot see the Samsung timer"
                )
            )
        }
        batteryRow.show(
            BackgroundHealth.isBatteryUnrestricted(this),
            t("Nicht eingeschränkt", "Unrestricted"),
            t(
                "Eingeschränkt: One UI kann die App nach Tagen ohne Nutzung schlafen legen",
                "Restricted: One UI may put the app to sleep after days without use"
            )
        )
        val pauseExempt = BackgroundHealth.isExemptFromPausing(this)
        pauseRow.view.visibility = if (pauseExempt == null) View.GONE else View.VISIBLE
        pauseRow.show(
            pauseExempt != false,
            if (BackgroundHealth.isPausingExemptBySystem(this)) {
                t(
                    "Geschützt: Android pausiert Apps mit Benachrichtigungszugriff nie. " +
                        "Darum ist der Schalter „App verwalten, wenn ungenutzt“ ausgegraut.",
                    "Protected: Android never pauses apps with notification access. " +
                        "That is why the switch \"Manage app if unused\" is greyed out."
                )
            } else {
                t("Aus: Android pausiert die App nicht", "Off: Android does not pause the app")
            },
            t(
                "An: Android kann die App nach längerer Nichtnutzung pausieren. „App-Aktivität pausieren“ ausschalten",
                "On: Android may pause the app after a long time without use. Switch off \"Pause app activity\""
            )
        )
        notificationRow.show(
            hasNotificationPermission(),
            t("Erlaubt", "Allowed"),
            t(
                "Nicht erlaubt: der Uhr-Timer kann nicht als Benachrichtigung erscheinen",
                "Not allowed: the watch timer cannot appear as a notification"
            )
        )
        clockRow.show(
            SystemSettings.isAccessibilityServiceEnabled(this, ClockAccessibilityService::class.java),
            t("Aktiv", "Active"),
            t(
                "Aus: bei geöffneter Samsung-Uhr-App verliert die Watch den Handy-Timer",
                "Off: while the Samsung Clock app is open, the watch loses the phone timer"
            )
        )
    }

    private fun hasNotificationPermission(): Boolean = PhonePermissions.canPostNotifications(this)

    private fun requestNotificationPermission() = PhonePermissions.requestNotifications(this, prefs)

    private fun installedVersion(): String =
        runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull().orEmpty()
}
