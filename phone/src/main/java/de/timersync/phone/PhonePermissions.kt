package de.timersync.phone

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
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
