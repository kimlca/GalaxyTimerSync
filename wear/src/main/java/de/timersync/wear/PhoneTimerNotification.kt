package de.timersync.wear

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
        val title = if (view.label.isNotEmpty()) "Handy-Timer · ${view.label}" else "Handy-Timer"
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
            .addAction(action(context, if (running) "pause" else "resume", if (running) "Pause" else "Fortsetzen"))
            .addAction(action(context, "cancel", "Abbrechen"))

        // Ongoing Activity times count on the elapsed-realtime clock, not wall time.
        val nowElapsed = SystemClock.elapsedRealtime()
        val endElapsed = nowElapsed + view.remainingMs
        val timerPart = if (running) {
            val end = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(view.endEpochMs))
            builder.setContentText("Handy · endet um $end")
                .setWhen(view.endEpochMs)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter(view.remainingMs + 5_000L)
            Status.TimerPart(endElapsed)
        } else {
            builder.setContentText("Pausiert · noch ${TimerStateLogic.formatDuration(view.remainingMs)}")
                .setShowWhen(false)
            Status.TimerPart(endElapsed, nowElapsed)
        }
        val status = Status.Builder()
            .addTemplate(if (running) "#t#" else "Pause #t#")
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

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(CHANNEL_ID, "Timer des Handys", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "Zeigt einen laufenden Samsung-Timer des Handys auf der Uhr an."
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
