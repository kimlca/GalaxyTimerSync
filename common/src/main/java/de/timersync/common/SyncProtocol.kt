package de.timersync.common

/**
 * Names shared by the phone and the Watch app. Both apps must agree on these
 * values; changing one is a protocol change and requires releasing both apps
 * together (see docs/PROTOCOL.md).
 */
object SyncProtocol {
    /** Samsung Clock on the phone. */
    const val PHONE_TIMER_PACKAGE = "com.sec.android.app.clockpackage"

    /** Samsung Timer on the Galaxy Watch. */
    const val WATCH_TIMER_PACKAGE = "com.samsung.android.watch.timer"

    val TIMER_PACKAGES = setOf(PHONE_TIMER_PACKAGE, WATCH_TIMER_PACKAGE)

    /** SharedPreferences file used by both apps for state and diagnostics. */
    const val PREFS = "sync"

    /** Wearable capability advertised by both apps (see AndroidManifest intent filters). */
    const val CAPABILITY = "galaxy_timer_sync_diagnostics"

    // Timer state and remote control (MessageClient paths).
    const val PATH_TIMER_STATE = "/timer/state"
    const val PATH_TIMER_COMMAND = "/timer/command"
    const val PATH_TIMER_COMMAND_RESULT = "/timer/command/result"
    const val PATH_TIMER_COMMAND_STATE = "/timer/command/state"

    /** A timer on the sending device reached zero (sent once, at the real end). */
    const val PATH_TIMER_ENDED = "/timer/ended"

    // Joint diagnostic session.
    const val PATH_DIAGNOSTIC_CONTROL = "/diagnostics/control"
    const val PATH_DIAGNOSTIC_WATCH_STATUS = "/diagnostics/watch/status"
    const val PATH_DIAGNOSTIC_WATCH_FINAL = "/diagnostics/watch/final"
    const val PATH_DIAGNOSTIC_WATCH_ACK = "/diagnostics/watch/ack"

    // Permanent log: the phone asks, the watch answers with its log, gzip-compressed JSON.
    const val PATH_LOG_REQUEST = "/log/request"
    const val PATH_LOG_WATCH = "/log/watch"

    /** Preference: show the other device's timer as a notification (default on). */
    const val PREF_MIRROR_NOTIFICATION = "mirror_notification_enabled"

    /** Preference: alert when a timer of the other device has ended (default on). */
    const val PREF_END_ALERT = "end_alert_enabled"

    /** Notification ID of the mirror notification (one timer at a time). */
    const val MIRROR_NOTIFICATION_ID = 2001

    /** Notification ID of the "timer ended" alert. */
    const val END_NOTIFICATION_ID = 2002

        /** GitHub releases queried by the in-app updater. */
    const val RELEASES_URL = "https://api.github.com/repos/kimlca/GalaxyTimerSync/releases?per_page=30"
}
