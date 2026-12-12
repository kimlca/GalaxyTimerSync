package de.timersync.phone

import de.timersync.common.Lang.t
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import de.timersync.common.BackgroundHealth
import de.timersync.common.SystemSettings

/** Permission checks shared by the timer overview and the settings screen. */
object PhonePermissions {
    private const val PREF_ASKED = "notification_permission_asked"

    fun canReadTimers(context: Context): Boolean =
        SystemSettings.isNotificationListenerEnabled(context, TimerNotificationListener::class.java)

    fun canPostNotifications(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Everything the everyday features need is granted. */
    fun setupComplete(context: Context): Boolean = canReadTimers(context) && canPostNotifications(context)

    fun listenerState(context: Context): BackgroundHealth.ListenerState =
        BackgroundHealth.listenerState(context, TimerNotificationListener::class.java)

    /**
     * What keeps the timer from reaching the watch, most important first; empty
     * when everything is set up. Shown on the start page.
     */
    fun problems(context: Context): List<String> = buildList {
        when (listenerState(context)) {
            BackgroundHealth.ListenerState.MISSING ->
                add(t("Benachrichtigungszugriff fehlt: ohne ihn sieht die App den Samsung-Timer nicht.",
                    "Notification access is missing: without it the app cannot see the Samsung timer."))
            BackgroundHealth.ListenerState.NOT_CONNECTED ->
                add(t("Benachrichtigungszugriff ist erteilt, aber Android hat ihn nicht verbunden. Neu angefordert; " +
                    "hilft das nicht, den Zugriff einmal aus- und wieder einschalten.",
                    "Notification access is granted, but Android has not connected it. Requested again; " +
                    "if that does not help, switch the access off and on once."))
            BackgroundHealth.ListenerState.CONNECTED -> Unit
        }
        if (!canPostNotifications(context)) add(t("Benachrichtigungen sind nicht erlaubt: der Uhr-Timer erscheint nicht.",
            "Notifications are not allowed: the watch timer does not appear."))
        if (!BackgroundHealth.isBatteryUnrestricted(context)) {
            add(t("Akku ist eingeschränkt: nach Tagen ohne Nutzung kann One UI die App schlafen legen.",
                "Battery is restricted: after days without use One UI may put the app to sleep."))
        }
        if (BackgroundHealth.isExemptFromPausing(context) == false) {
            add(t("Android darf die App pausieren, wenn sie länger nicht geöffnet wird.",
                "Android may pause the app when it is not opened for a while."))
        }
    }

    fun hasAskedBefore(prefs: SharedPreferences): Boolean = prefs.getBoolean(PREF_ASKED, false)

    /** Shows the system dialog, or the app's notification settings once Android stops showing it. */
    fun requestNotifications(activity: Activity, prefs: SharedPreferences) {
        if (Build.VERSION.SDK_INT < 33) return
        if (activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) || !hasAskedBefore(prefs)) {
            prefs.edit().putBoolean(PREF_ASKED, true).apply()
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            activity.startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName)
            )
        }
    }
}
