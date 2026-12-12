package de.timersync.wear

import de.timersync.common.Lang.t
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.wear.ongoing.OngoingActivity
import androidx.wear.ongoing.Status
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerCommandReceiver
import de.timersync.common.TimerCommandSender
import de.timersync.common.TimerMirror
import de.timersync.common.TimerStateLogic
import org.json.JSONObject
import de.timersync.common.R as CommonR

/**
 * Shows the phone's Samsung Clock timer on the watch: an ongoing notification
 * with a count-down chronometer, published as a Wear OS Ongoing Activity so
 * the watch face / One UI Watch Now Bar can show it while it runs.
 */
object PhoneTimerNotification {
    private const val CHANNEL_ID = "phone_timer"
    private const val END_CHANNEL_ID = "phone_timer_end"

    /** What is currently shown; the listener service lives as long as the process. */
    @Volatile
    private var shown: TimerMirror.View? = null

    /** Updates the notification from a phone timer state; `null` removes it. */
    fun update(context: Context, rawState: String?) {
        val manager = NotificationManagerCompat.from(context)
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(SyncProtocol.PREF_MIRROR_NOTIFICATION, true)) {
            manager.cancel(SyncProtocol.MIRROR_NOTIFICATION_ID)
            shown = null
            return
        }
        val state = rawState?.let { runCatching { JSONObject(it) }.getOrNull() }
        val view = TimerMirror.evaluate(state, System.currentTimeMillis())
        if (view.kind != TimerMirror.Kind.GONE && !TimerMirror.needsUpdate(shown, view)) return
        when (view.kind) {
            TimerMirror.Kind.GONE -> {
                manager.cancel(SyncProtocol.MIRROR_NOTIFICATION_ID)
                shown = null
            }
            TimerMirror.Kind.UNCHANGED -> Unit
            TimerMirror.Kind.RUNNING, TimerMirror.Kind.PAUSED -> if (post(context, manager, view)) shown = view
        }
    }

    private fun post(context: Context, manager: NotificationManagerCompat, view: TimerMirror.View): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        ensureChannel(context)

        val running = view.kind == TimerMirror.Kind.RUNNING
        val title = t("Handy-Timer", "Phone timer") + if (view.label.isNotEmpty()) " · ${view.label}" else ""
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(CommonR.drawable.ic_stat_timer)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setLocalOnly(true)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(action(context, if (running) "pause" else "resume", if (running) t("Pause", "Pause") else t("Fortsetzen", "Resume")))
            .addAction(action(context, "cancel", t("Abbrechen", "Cancel")))

        // Ongoing Activity times count on the elapsed-realtime clock, not wall time.
        val nowElapsed = SystemClock.elapsedRealtime()
        val endElapsed = nowElapsed + view.remainingMs
        val timerPart = if (running) {
            val end = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(view.endEpochMs))
            builder.setContentText(t("Handy · endet um $end", "Phone · ends at $end") + othersText(view))
                .setWhen(view.endEpochMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter(view.remainingMs + 5_000L)
            Status.TimerPart(endElapsed)
        } else {
            builder.setContentText(
                t("Pausiert · noch ", "Paused · ") + TimerStateLogic.formatDuration(view.remainingMs) + t("", " left") + othersText(view)
            )
                .setShowWhen(false)
            Status.TimerPart(endElapsed, nowElapsed)
        }
        val status = Status.Builder()
            .addTemplate(if (running) "#t#" else t("Pause #t#", "Paused #t#"))
            .addPart("t", timerPart)
            .build()
        OngoingActivity.Builder(context, SyncProtocol.MIRROR_NOTIFICATION_ID, builder)
            .setStaticIcon(CommonR.drawable.ic_stat_timer)
            .setTouchIntent(open)
            .setStatus(status)
            .setCategory(NotificationCompat.CATEGORY_STOPWATCH)
            .build()
            .apply(context)
        manager.notify(SyncProtocol.MIRROR_NOTIFICATION_ID, builder.build())
        return true
    }


    /**
     * Alert that the phone's timer ran out. Sent by the phone when its Samsung timer
     * actually ends, not computed here, so the alert matches the real end. Shown
     * once per end; it goes away when tapped, swiped, or after five minutes.
     */
    fun showEnded(context: Context, rawEnded: String) {
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(SyncProtocol.PREF_END_ALERT, true)) return
        if (TimerMirror.isSameEnd(prefs.getString(LAST_ENDED, null), rawEnded)) return
        prefs.edit().putString(LAST_ENDED, rawEnded).apply()
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val ended = runCatching { JSONObject(rawEnded) }.getOrNull() ?: return
        val label = ended.optString("label")
        val end = ended.optLong("endEpochMs", System.currentTimeMillis())
        val manager = NotificationManagerCompat.from(context)
        ensureEndChannel(context)
        // The countdown is over; the alert replaces it.
        manager.cancel(SyncProtocol.MIRROR_NOTIFICATION_ID)
        shown = null
        val open = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, END_CHANNEL_ID)
            .setSmallIcon(CommonR.drawable.ic_stat_timer)
            .setContentTitle(t("Handy-Timer abgelaufen", "Phone timer finished"))
            .setContentText(if (label.isNotEmpty()) "$label · " + t("Handy", "Phone") else t("Handy", "Phone"))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            // Counts up from the end, like Samsung's ringing timer.
            .setWhen(end)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setTimeoutAfter(5 * 60_000L)
            .build()
        manager.notify(SyncProtocol.END_NOTIFICATION_ID, notification)
    }

    private const val LAST_ENDED = "last_timer_ended"

    private fun othersText(view: TimerMirror.View): String = when (view.others) {
        0 -> ""
        1 -> t(" · +1 weiterer Timer", " · +1 more timer")
        else -> t(" · +${view.others} weitere Timer", " · +${view.others} more timers")
    }

    private fun ensureEndChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Created again each time: that only updates name and description, so they follow
        // the current language; the user's channel settings stay.
        val channel = NotificationChannel(
            END_CHANNEL_ID, t("Handy-Timer abgelaufen", "Phone timer finished"), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = t(
                "Meldet, wenn ein Samsung-Timer des Handys abgelaufen ist.",
                "Alerts when a Samsung timer on the phone has run out."
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // Updating an existing channel only changes name and description (current language).
        val channel = NotificationChannel(
            CHANNEL_ID, t("Timer des Handys", "Phone timer"), NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = t(
                "Zeigt einen laufenden Samsung-Timer des Handys auf der Uhr an.",
                "Shows a running Samsung timer of the phone on the watch."
            )
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun action(context: Context, command: String, label: String): NotificationCompat.Action =
        NotificationCompat.Action.Builder(
            CommonR.drawable.ic_stat_timer,
            label,
            TimerCommandReceiver.pendingIntent(context, TimerCommandSender.Sender.WATCH, command)
        ).build()
}
