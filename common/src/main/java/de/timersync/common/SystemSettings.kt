package de.timersync.common

import android.content.ComponentName
import android.content.Context
import android.provider.Settings

/** Read-only checks of the user-granted special permissions. */
object SystemSettings {
    /** True if the given NotificationListenerService component has notification access. */
    fun isNotificationListenerEnabled(context: Context, service: Class<*>): Boolean =
        containsComponent(
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners"),
            ComponentName(context, service)
        )

    /** True if the given AccessibilityService component is switched on. */
    fun isAccessibilityServiceEnabled(context: Context, service: Class<*>): Boolean =
        containsComponent(
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES),
            ComponentName(context, service)
        )

    private fun containsComponent(enabled: String?, component: ComponentName): Boolean {
        val full = component.flattenToString()
        val short = component.flattenToShortString()
        return enabled.orEmpty().split(':').any {
            it.equals(full, ignoreCase = true) || it.equals(short, ignoreCase = true)
        }
    }
}
