package de.timersync.common

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService

/**
 * Keeps the app working in the background after days without use.
 *
 * - The notification listener reports its binding here. If Android unbinds it
 *   (after an update, a crash, or by the vendor's battery management), the app
 *   asks for a rebind: right away when it notices the disconnect, and on every
 *   later event (a message from the other device, opening the app). There is
 *   no timer or polling for this.
 * - Checks and settings links for the battery optimisation and Android's
 *   "Pause app activity if unused".
 */
object BackgroundHealth {

    enum class ListenerState { CONNECTED, NOT_CONNECTED, MISSING }

    @Volatile
    private var connected = false

    @Volatile
    private var rebindRequestedAt = 0L

    private const val REBIND_INTERVAL_MS = 60_000L

    /** A fresh process has had no time to get the listener bound yet. */
    private const val PROCESS_GRACE_MS = 10_000L

    fun onListenerConnected() {
        connected = true
    }

    fun onListenerDisconnected(context: Context, listener: Class<*>, device: String) {
        connected = false
        rebindRequestedAt = 0L
        requestRebind(context, listener, device, "vom System getrennt")
    }

    /**
     * Asks Android to bind the notification listener again if access is granted
     * but it is not bound. Called on events only; at most once a minute.
     */
    fun ensureListenerBound(context: Context, listener: Class<*>, device: String, reason: String) {
        if (connected || !SystemSettings.isNotificationListenerEnabled(context, listener)) return
        val processAge = processAgeMs()
        if (processAge in 0 until PROCESS_GRACE_MS) {
            // Just started (e.g. by a message): the system may be binding it right now.
            val app = context.applicationContext
            Handler(Looper.getMainLooper()).postDelayed(
                { ensureListenerBound(app, listener, device, reason) },
                PROCESS_GRACE_MS - processAge
            )
            return
        }
        requestRebind(context, listener, device, reason)
    }

    private fun requestRebind(context: Context, listener: Class<*>, device: String, reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (rebindRequestedAt > 0L && now - rebindRequestedAt < REBIND_INTERVAL_MS) return
        rebindRequestedAt = now
        runCatching { NotificationListenerService.requestRebind(ComponentName(context, listener)) }
            .onSuccess {
                DiagnosticLog.record(context, device, "Benachrichtigungszugriff nicht verbunden ($reason): neu angefordert")
            }
            .onFailure {
                DiagnosticLog.record(
                    context, device, "Benachrichtigungszugriff konnte nicht neu angefordert werden",
                    detail = "${it.javaClass.simpleName}: ${it.message.orEmpty()}"
                )
            }
    }

    fun listenerState(context: Context, listener: Class<*>): ListenerState = when {
        !SystemSettings.isNotificationListenerEnabled(context, listener) -> ListenerState.MISSING
        connected || processAgeMs() in 0 until PROCESS_GRACE_MS -> ListenerState.CONNECTED
        else -> ListenerState.NOT_CONNECTED
    }

    private fun processAgeMs(): Long =
        if (Build.VERSION.SDK_INT >= 24) SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime() else -1L

    /** Battery set to "Unrestricted" (exempt from battery optimisation). */
    fun isBatteryUnrestricted(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) ?: true

    /** Asks for "Unrestricted"; falls back to the list of apps and then to the app's info page. */
    fun requestBatteryUnrestricted(activity: Activity) {
        val uri = Uri.fromParts("package", activity.packageName, null)
        val attempts = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, uri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        )
        attempts.firstOrNull { runCatching { activity.startActivity(it) }.isSuccess }
    }

    /**
     * Whether Android may pause the app when unused ("Pause app activity if
     * unused", API 30+): true = exempt, false = may be paused, null = not on
     * this Android version.
     *
     * Exempt either by the user (switch turned off) or by the system: from
     * Android 13 on, apps with an enabled notification listener or
     * accessibility service are never paused, and Settings shows the switch
     * off and greyed out. `isAutoRevokeWhitelisted` only reports the user's
     * choice, so the system case is checked separately.
     */
    fun isExemptFromPausing(context: Context): Boolean? {
        if (Build.VERSION.SDK_INT < 30) return null
        if (isPausingExemptBySystem(context)) return true
        return runCatching { context.packageManager.isAutoRevokeWhitelisted }.getOrNull()
    }

    /** Android 13+: an enabled notification listener or accessibility service of this app exempts it. */
    fun isPausingExemptBySystem(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val resolver = context.contentResolver
        val prefix = context.packageName + "/"
        return listOf("enabled_notification_listeners", Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).any { key ->
            runCatching { Settings.Secure.getString(resolver, key) }.getOrNull().orEmpty()
                .split(':').any { it.startsWith(prefix) }
        }
    }

    fun openPauseSettings(activity: Activity) {
        val uri = Uri.fromParts("package", activity.packageName, null)
        val attempts = listOfNotNull(
            if (Build.VERSION.SDK_INT >= 30) Intent(Intent.ACTION_AUTO_REVOKE_PERMISSIONS, uri) else null,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, uri)
        )
        attempts.firstOrNull { runCatching { activity.startActivity(it) }.isSuccess }
    }

    fun openAppDetails(activity: Activity) {
        runCatching {
            activity.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
            )
        }
    }

    /**
     * Whether the user can change the battery optimisation on this device.
     * Wear OS has no screen for it (only `adb shell dumpsys deviceidle whitelist`).
     * The watch does not need it either: Android binds the notification listener
     * itself, and Google Play services wakes the app for messages from the phone.
     */
    fun isBatterySettingAvailable(context: Context): Boolean =
        !context.packageManager.hasSystemFeature(PackageManager.FEATURE_WATCH)

    /** Both background settings are as recommended (or do not exist here). */
    fun backgroundReady(context: Context): Boolean =
        (isBatteryUnrestricted(context) || !isBatterySettingAvailable(context)) && isExemptFromPausing(context) != false

    /** Short status for the diagnostic report, e.g. `battery=unrestricted, pause=off`. */
    fun describe(context: Context): String {
        val battery = when {
            isBatteryUnrestricted(context) -> "unrestricted"
            !isBatterySettingAvailable(context) -> "default (no setting on watch)"
            else -> "optimized"
        }
        val pause = when (isExemptFromPausing(context)) {
            true -> if (isPausingExemptBySystem(context)) "off (system)" else "off"
            false -> "on"
            null -> "n/a"
        }
        return "battery=$battery, pauseIfUnused=$pause"
    }
}
