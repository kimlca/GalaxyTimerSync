package de.timersync.wear

import android.content.Context
import android.os.PowerManager

/**
 * Turns the watch screen on for a moment. A command from the phone that has to tap
 * the Samsung Timer app (no matching notification action) cannot do that while the
 * screen is off: the app's window only appears once the screen is on, so the
 * command waited for the user to raise the wrist.
 */
object ScreenWaker {
    private const val WAKE_MS = 8_000L

    /** Wakes the screen if it is off; returns whether it did. */
    fun wakeIfOff(context: Context): Boolean {
        val power = context.getSystemService(PowerManager::class.java) ?: return false
        if (power.isInteractive) return false
        return runCatching {
            // Deprecated, but the only way for a service without an activity to turn the
            // screen on; needs TURN_SCREEN_ON from Android 14 (declared in the manifest).
            @Suppress("DEPRECATION")
            val lock = power.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                    PowerManager.ACQUIRE_CAUSES_WAKEUP or
                    PowerManager.ON_AFTER_RELEASE,
                "timersync:remote-command"
            )
            lock.acquire(WAKE_MS)
            true
        }.getOrDefault(false)
    }
}
