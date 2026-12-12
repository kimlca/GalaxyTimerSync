package de.timersync.phone

import de.timersync.common.Lang.t
import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.RemoteViews
import de.timersync.common.FixedWidthText
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerCommandReceiver
import de.timersync.common.TimerCommandSender
import de.timersync.common.TimerMirror
import de.timersync.common.TimerStateLogic
import org.json.JSONObject
import de.timersync.common.R as CommonR

/**
 * Shows the Galaxy Watch timer as an ongoing notification on the phone.
 *
 * A running timer uses a count-down chronometer, so the system updates the
 * display every second without the app. The notification requests promotion
 * as an Android 16 "Live Update", which is what Samsung's Now Bar shows for
 * third-party apps (on One UI possibly only with the developer option
 * "Live notifications for all apps").
 *
 * Optionally (setting "Samsung-Timerkarte", off by default) the notification also
 * carries Samsung's private "Live Notification" extras. They ask One UI for the
 * card Samsung's own timer uses, with a large ticking clock. One UI may honour
 * them only for apps Samsung approved, and they may take the notification out of
 * the Now Bar, which is why they are opt-in.
 */
object WatchTimerNotification {
    private const val CHANNEL_ID = "watch_timer"
    private const val END_CHANNEL_ID = "watch_timer_end"
    private const val LAST_ENDED = "last_timer_ended"

    // Android 16 (API 36) extras, set directly because the app compiles against API 35.
    private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    private const val EXTRA_SHORT_CRITICAL_TEXT = "android.shortCriticalText"

    /**
     * Setting for Samsung's timer card, phone-only; on by default on Samsung phones.
     * A new key since 1.1.5: the old "samsung_timer_card" was the experimental switch,
     * often left off from testing, and would have kept the new default from applying.
     */
    const val PREF_SAMSUNG_CARD = "samsung_now_bar_card"
    const val SAMSUNG_CARD_DEFAULT = true

    /**
     * Variants of the Samsung card, switchable in the diagnostics:
     * 0 = default: Samsung's card; the status bar chip text is the remaining time to the
     *     second, posted again every second while the screen is on. (With style = 1 One UI
     *     always draws the chip itself and shows only its fixed text, so leaving the chip
     *     keys out gives a bare hourglass, not Android's chip.)
     * 1 = A: card with Samsung chip (hourglass, remaining minutes as chip text);
     * 2 = B: like Samsung Clock: no Live Update request, no MetricStyle, no chip text;
     * 3 = C: Live Update without MetricStyle and without chip text.
     */
    const val PREF_SAMSUNG_CARD_VARIANT = "samsung_timer_card_mode"
    const val SAMSUNG_CARD_VARIANTS = 4

    fun samsungCardVariantName(variant: Int): String = when (variant) {
        1 -> t("A · mit Samsung-Chip", "A · with Samsung chip")
        2 -> t("B · wie Samsung-Uhr", "B · like Samsung Clock")
        3 -> t("C · ohne Metrik und Chiptext", "C · no metric, no chip text")
        else -> t("Standard · Chip mit Sekunden", "Default · chip with seconds")
    }

    /**
     * How the per-second chip text keeps one width, switchable in the diagnostics:
     * 0 = default: hair spaces next to every narrower digit (like tabular figures);
     * 1 = Unicode monospace digits (one width for sure, but another font);
     * 2 = no compensation (as up to 1.1.5), for comparison.
     */
    const val PREF_CHIP_WIDTH_MODE = "samsung_chip_width_mode"
    const val CHIP_WIDTH_MODES = 3

    fun chipWidthModeName(mode: Int): String = when (mode) {
        1 -> t("Monospace-Ziffern", "monospace digits")
        2 -> t("ohne Ausgleich", "no compensation")
        else -> t("Standard · Ausgleich je Ziffer", "default · padding per digit")
    }

    fun samsungCardOn(context: Context): Boolean = isSamsung() &&
        context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
            .getBoolean(PREF_SAMSUNG_CARD, SAMSUNG_CARD_DEFAULT)

    private const val SAMSUNG = "android.ongoingActivityNoti."
    private const val SAMSUNG_CLOCK_TAG = "timersync_clock"
    /** Solid chip colour: blue like Android's own Live Update chip, readable on any wallpaper. */
    private val CHIP_COLOR = android.graphics.Color.rgb(0x1F, 0x6F, 0xEB)
    private const val TAG = "WatchTimerNotification"

    /** Whether the phone runs One UI, the only system that reads Samsung's card extras. */
    fun isSamsung(): Boolean = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** What is currently shown; the listener service lives as long as the process. */
    @Volatile
    private var shown: TimerMirror.View? = null

    private val handler = Handler(Looper.getMainLooper())
    private var tickContext: Context? = null

    /**
     * Reposts a running mirror while a watch timer runs. With Samsung's card (default)
     * every second while the screen is on: One UI's status bar chip then shows only the
     * fixed `chipExpandedText`, so the app writes the remaining time there itself (the
     * Now Bar ticks on its own). Without the card once a minute, for the minutes in the
     * title. The main-thread handler does not run while the phone sleeps.
     */
    private val minuteTick = Runnable {
        val context = tickContext ?: return@Runnable
        val view = shown?.takeIf { it.kind == TimerMirror.Kind.RUNNING } ?: return@Runnable
        val now = System.currentTimeMillis()
        val current = view.copy(remainingMs = view.endEpochMs - now, computedAtEpochMs = now)
        if (current.remainingMs <= 0L || !canNotify(context)) return@Runnable
        val screenOn = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
        if (!chipTicksEverySecond(context) || screenOn) {
            context.getSystemService(NotificationManager::class.java)
                ?.notify(SyncProtocol.MIRROR_NOTIFICATION_ID, build(context, current))
        }
        scheduleMinuteTick(context, current)
    }

    /** Measures in the system font, which the status bar chip uses. */
    private val chipPaint by lazy {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            typeface = android.graphics.Typeface.DEFAULT
            textSize = 100f
        }
    }

    /** The remaining time for the chip, kept at one width so the chip does not change size. */
    private fun chipClockText(context: Context, remainingMs: Long): String {
        val clock = TimerStateLogic.formatDuration(remainingMs)
        val mode = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
            .getInt(PREF_CHIP_WIDTH_MODE, 0)
        return when (mode) {
            1 -> FixedWidthText.monospaceDigits(clock)
            2 -> clock
            else -> runCatching { FixedWidthText.tabular(clock, chipPaint::measureText) }.getOrDefault(clock)
        }
    }

    /**
     * For the notification comparison in the diagnostics: digit and space widths in the
     * font the chip text is measured with, and the chip text as code points.
     */
    fun chipFontReport(): org.json.JSONObject = org.json.JSONObject().apply {
        put("typeface", "Typeface.DEFAULT, 100 px")
        put("digits", org.json.JSONObject().apply {
            ('0'..'9').forEach { put(it.toString(), chipPaint.measureText(it.toString()).toDouble()) }
        })
        put("hairSpace", chipPaint.measureText(FixedWidthText.HAIR_SPACE.toString()).toDouble())
        put("thinSpace", chipPaint.measureText("\u2009").toDouble())
        put("colon", chipPaint.measureText(":").toDouble())
        listOf("00:00", "11:11", "08:47").forEach { clock ->
            val padded = FixedWidthText.tabular(clock, chipPaint::measureText)
            put("tabular $clock", org.json.JSONObject()
                .put("width", chipPaint.measureText(padded).toDouble())
                .put("codePoints", padded.map { "U+%04X".format(it.code) }.joinToString(" ")))
        }
    }

    /** Samsung card in its default variant: the chip text is the remaining time to the second. */
    private fun chipTicksEverySecond(context: Context): Boolean = samsungCardOn(context) &&
        context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).getInt(PREF_SAMSUNG_CARD_VARIANT, 0) == 0

    private fun scheduleMinuteTick(context: Context, view: TimerMirror.View?) {
        handler.removeCallbacks(minuteTick)
        if (view?.kind != TimerMirror.Kind.RUNNING) return
        val delay = if (chipTicksEverySecond(context)) {
            // Just after the displayed second changes.
            if (view.remainingMs <= 0L) -1L else view.remainingMs % 1_000L + 30L
        } else {
            TimerMirror.nextMinuteChangeInMs(view.remainingMs)
        }
        if (delay <= 0L) return
        tickContext = context.applicationContext
        handler.postDelayed(minuteTick, delay)
    }

    /** Rebuilds the notification after a setting changed, even if the timer did not. */
    fun refresh(context: Context) {
        shown = null
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        update(context, prefs.getString("remote_state", null))
    }

    /** Updates the notification from a watch timer state; `null` removes it. */
    fun update(context: Context, rawState: String?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(SyncProtocol.PREF_MIRROR_NOTIFICATION, true)) {
            manager.cancel(SyncProtocol.MIRROR_NOTIFICATION_ID)
            shown = null
            scheduleMinuteTick(context, null)
            return
        }
        val state = rawState?.let { runCatching { JSONObject(it) }.getOrNull() }
        val view = TimerMirror.evaluate(state, System.currentTimeMillis())
        if (view.kind != TimerMirror.Kind.GONE && !TimerMirror.needsUpdate(shown, view)) return
        when (view.kind) {
            TimerMirror.Kind.GONE -> {
                manager.cancel(SyncProtocol.MIRROR_NOTIFICATION_ID)
                shown = null
                scheduleMinuteTick(context, null)
            }
            TimerMirror.Kind.UNCHANGED -> Unit
            TimerMirror.Kind.RUNNING, TimerMirror.Kind.PAUSED -> {
                if (!canNotify(context)) return
                ensureChannel(manager)
                manager.notify(SyncProtocol.MIRROR_NOTIFICATION_ID, build(context, view))
                shown = view
                scheduleMinuteTick(context, view)
            }
        }
    }


    /**
     * Alert that the watch's timer ran out. Sent by the watch when its Samsung timer
     * actually ends, not computed here, so the alert matches the real end. Shown
     * once per end; it goes away when tapped, swiped, or after five minutes.
     */
    fun showEnded(context: Context, rawEnded: String) {
        // The watch stopped ringing (there, or by "Beenden" here): the alert goes.
        if (runCatching { JSONObject(rawEnded).optBoolean("dismissed") }.getOrDefault(false)) {
            dismissEnded(context)
            return
        }
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(SyncProtocol.PREF_END_ALERT, true)) return
        if (TimerMirror.isSameEnd(prefs.getString(LAST_ENDED, null), rawEnded)) return
        prefs.edit().putString(LAST_ENDED, rawEnded).apply()
        postEnded(context, rawEnded, note = null)
    }

    /**
     * The watch could not stop its ringing timer on "Beenden": say so in the alert,
     * without sounding again.
     */
    fun markDismissFailed(context: Context) {
        val raw = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE).getString(LAST_ENDED, null) ?: return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.activeNotifications.none { it.id == SyncProtocol.END_NOTIFICATION_ID }) return
        postEnded(context, raw, note = t(
            "Beenden hat nicht geklappt – bitte an der Uhr stoppen",
            "Dismiss did not work – please stop it on the watch"
        ))
    }

    private fun postEnded(context: Context, rawEnded: String, note: String?) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (!canNotify(context)) return
        val ended = runCatching { JSONObject(rawEnded) }.getOrNull() ?: return
        val label = ended.optString("label")
        val end = ended.optLong("endEpochMs", System.currentTimeMillis())
        ensureEndChannel(manager)
        // The countdown is over; the alert replaces it.
        manager.cancel(SyncProtocol.MIRROR_NOTIFICATION_ID)
        shown = null
        val open = PendingIntent.getActivity(
            context, 1,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = note ?: if (label.isNotEmpty()) "$label · Galaxy Watch" else "Galaxy Watch"
        val notification = Notification.Builder(context, END_CHANNEL_ID)
            .setSmallIcon(CommonR.drawable.ic_stat_timer)
            .setContentTitle(t("Uhr-Timer abgelaufen", "Watch timer finished"))
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true) // an update (note) does not sound again
            .setLocalOnly(true) // the watch rings itself
            .setCategory(Notification.CATEGORY_REMINDER)
            // Counts up from the end, like Samsung's ringing timer.
            .setWhen(end)
            .setShowWhen(true)
            .setUsesChronometer(true)
            .setTimeoutAfter(5 * 60_000L)
            // Stops the ringing timer on the watch (TimerNotificationListener.dismissRingingTimer there).
            .addAction(action(context, "dismiss", t("Beenden", "Dismiss"), R.drawable.ic_action_cancel))
            .build()
        manager.notify(SyncProtocol.END_NOTIFICATION_ID, notification)
    }

    /** Removes the "Uhr-Timer abgelaufen" alert. */
    fun dismissEnded(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.cancel(SyncProtocol.END_NOTIFICATION_ID)
    }

    private fun ensureEndChannel(manager: NotificationManager) {
        // Created again each time: that only updates name and description, so they follow
        // the current language; the user's channel settings stay.
        val channel = NotificationChannel(
            END_CHANNEL_ID, t("Uhr-Timer abgelaufen", "Watch timer finished"), NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = t(
                "Meldet, wenn ein Samsung-Timer der Galaxy Watch abgelaufen ist.",
                "Alerts when a Samsung timer on the Galaxy Watch has run out."
            )
            enableVibration(true)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun canNotify(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun ensureChannel(manager: NotificationManager) {
        // Default importance: Live Updates are not promoted from MIN channels. Sound and
        // vibration are off, the notification is updated silently.
        // Updating an existing channel only changes name and description (current language).
        val channel = NotificationChannel(
            CHANNEL_ID, t("Timer der Uhr", "Watch timer"), NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = t(
                "Zeigt einen laufenden Samsung-Timer der Galaxy Watch auf dem Handy an.",
                "Shows a running Samsung timer of the Galaxy Watch on the phone."
            )
            setSound(null, null)
            enableVibration(false)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun build(context: Context, view: TimerMirror.View): Notification {
        val running = view.kind == TimerMirror.Kind.RUNNING
        val name = view.label.ifEmpty { t("Uhr-Timer", "Watch timer") }
        // Samsung's Now Bar shows the title, not the ticking clock: running, the title
        // carries the remaining minutes (updated once a minute by minuteTick).
        val prefs = context.getSharedPreferences(SyncProtocol.PREFS, Context.MODE_PRIVATE)
        val card = samsungCardOn(context)
        val variant = if (card) prefs.getInt(PREF_SAMSUNG_CARD_VARIANT, 0) else 0
        val likeSamsung = variant == 2
        // With the card the Now Bar shows its own ticking clock; the name is enough.
        val title = if (running && !card) {
            val left = TimerMirror.minutesLeftText(view.remainingMs)
            if (view.label.isNotEmpty()) "${view.label} · $left" else left
        } else {
            name
        }
        val end = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(view.endEpochMs))
        val text = if (running) t("Galaxy Watch · endet um $end", "Galaxy Watch · ends at $end")
        else t("Pausiert · noch ", "Paused · ") + TimerStateLogic.formatDuration(view.remainingMs) + t("", " left")
        val open = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(CommonR.drawable.ic_stat_timer)
            .setContentTitle(title)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setLocalOnly(true) // never bridge this back to the watch
            .setCategory(Notification.CATEGORY_STOPWATCH)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            // Same order as Samsung's own timer notification: Abbrechen, then Pause/Fortsetzen.
            .addAction(action(context, "cancel", t("Abbrechen", "Cancel"), R.drawable.ic_action_cancel))
            .addAction(
                if (running) action(context, "pause", t("Pause", "Pause"), R.drawable.ic_action_pause)
                else action(context, "resume", t("Fortsetzen", "Resume"), R.drawable.ic_action_play)
            )
            .setContentText(text)

        if (running) {
            builder.setWhen(view.endEpochMs)
                .setShowWhen(true)
                // Samsung Clock's card has no standard chronometer (variant B).
                .setUsesChronometer(!likeSamsung)
                .setChronometerCountDown(!likeSamsung)
                // Safety net if the watch stops sending (e.g. connection lost): drop the
                // notification shortly after the timer should have ended.
                .setTimeoutAfter(view.remainingMs + 5_000L)
        } else {
            builder.setShowWhen(false)
        }

        // Android 17: the system's own timer template, which shows the countdown large
        // and ticking in the notification, the status bar chip, the lock screen and the
        // Now Bar. Without it (older Android, or if it fails) the chronometer above stays.
        val metricStyle = (variant == 0 || variant == 1) && Build.VERSION.SDK_INT >= 37 && applyMetricStyle(builder, view, end)
        val extras = Bundle().apply {
            if (!likeSamsung) putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true)
            // The chip would show a short critical text instead of the metric's clock.
            if (!running && !metricStyle) {
                putCharSequence(EXTRA_SHORT_CRITICAL_TEXT, TimerStateLogic.formatDuration(view.remainingMs))
            }
        }
        builder.addExtras(extras)
        if (card) {
            val chip = when (variant) {
                // Fixed width: the font's digits differ in width, so the notification icons
                // right of the chip moved every second.
                0 -> if (running) chipClockText(context, view.remainingMs) else t("Pausiert", "Paused")
                1 -> if (running) TimerMirror.minutesLeftShort(view.remainingMs) else t("Pausiert", "Paused")
                else -> null
            }
            samsungCard(context, view, name, text, samsungChip = variant <= 1, chipText = chip)
                ?.let { builder.addExtras(it) }
        }
        return builder.build()
    }

    /**
     * Sets Android 17's `Notification.MetricStyle` (API 37). The app compiles against
     * API 35, so the classes are reached by reflection; on any failure the
     * notification is posted without the style. Metrics: the countdown (critical
     * metric, the one the status bar chip shows) and, while running, the end time.
     */
    private fun applyMetricStyle(builder: Notification.Builder, view: TimerMirror.View, end: String): Boolean =
        try {
            val metricClass = Class.forName("android.app.Notification\$Metric")
            val valueClass = Class.forName("android.app.Notification\$Metric\$MetricValue")
            val timeDifference = Class.forName("android.app.Notification\$Metric\$TimeDifference")
            val fixedText = Class.forName("android.app.Notification\$Metric\$FixedText")
            val styleClass = Class.forName("android.app.Notification\$MetricStyle")
            val format = timeDifference.getField("FORMAT_CHRONOMETER").getInt(null)
            val newMetric = metricClass.getConstructor(valueClass, CharSequence::class.java)
            val running = view.kind == TimerMirror.Kind.RUNNING
            val clock = if (running) {
                timeDifference.getMethod("forTimer", java.time.Instant::class.java, Int::class.javaPrimitiveType)
                    .invoke(null, java.time.Instant.ofEpochMilli(view.endEpochMs), format)
            } else {
                timeDifference.getMethod("forPausedTimer", java.time.Duration::class.java, Int::class.javaPrimitiveType)
                    .invoke(null, java.time.Duration.ofMillis(view.remainingMs), format)
            }
            val style = styleClass.getConstructor().newInstance()
            val addMetric = styleClass.getMethod("addMetric", metricClass)
            // Labels: Android asks for 10 characters or fewer.
            addMetric.invoke(style, newMetric.newInstance(clock, if (running) t("Restzeit", "Remaining") else t("Pausiert", "Paused")))
            if (running) {
                val endText = fixedText.getConstructor(CharSequence::class.java).newInstance(end)
                addMetric.invoke(style, newMetric.newInstance(endText, t("Ende", "Ends")))
            }
            styleClass.getMethod("setCriticalMetric", Int::class.javaPrimitiveType).invoke(style, 0)
            builder.setStyle(style as Notification.Style)
            true
        } catch (e: Exception) {
            Log.w(TAG, "MetricStyle nicht gesetzt", e)
            false
        } catch (e: LinkageError) {
            Log.w(TAG, "MetricStyle nicht gesetzt", e)
            false
        }

    /**
     * Samsung's "Live Notification" card: title and text lines plus a ticking clock
     * (a RemoteViews Chronometer, so One UI updates it without the app). An
     * experiment: if it cannot be built, the notification goes without it.
     */
    private fun samsungCard(
        context: Context,
        view: TimerMirror.View,
        title: String,
        text: String,
        samsungChip: Boolean,
        chipText: String?
    ): Bundle? =
        try {
            val running = view.kind == TimerMirror.Kind.RUNNING
            Bundle().apply {
                putInt("${SAMSUNG}style", 1)
                putString("${SAMSUNG}primaryInfo", title)
                putString("${SAMSUNG}secondaryInfo", text)
                // One UI shows this fixed text in the status bar chip, and only the hourglass
                // without it; minuteTick posts it again as the time runs. Samsung's own Clock
                // app ticks there by a means not known yet.
                chipText?.let { putString("${SAMSUNG}chipExpandedText", it) }
                putString("${SAMSUNG}nowbarPrimaryInfo", title)
                putString("${SAMSUNG}nowbarSecondaryInfo", text)
                // Status bar chip: the white hourglass on one solid colour, like Samsung's
                // own timer chip (without the colour One UI draws it see-through).
                val hourglass = Icon.createWithResource(context, CommonR.drawable.ic_stat_timer)
                if (samsungChip) {
                    putParcelable("${SAMSUNG}chipIcon", hourglass)
                    putInt("${SAMSUNG}chipBgColor", CHIP_COLOR)
                }
                // Now Bar: the same white hourglass instead of the colourful app icon,
                // and the actions as icon buttons (Pause/Fortsetzen on the right).
                putParcelable("${SAMSUNG}nowbarIcon", hourglass)
                putInt("${SAMSUNG}actionType", 0)
                putInt("${SAMSUNG}actionPrimarySet", 1)
                putInt("${SAMSUNG}chronometerRemoteViewPosition", 1)
                putString("${SAMSUNG}chronometerRemoteViewTag", SAMSUNG_CLOCK_TAG)
                putInt("${SAMSUNG}nowbarChronometerPosition", 1)
                val clock = RemoteViews(context.packageName, R.layout.samsung_chronometer)
                // A paused clock is stopped at the remaining time.
                clock.setChronometer(R.id.samsungClock, SystemClock.elapsedRealtime() + view.remainingMs, null, running)
                clock.setChronometerCountDown(R.id.samsungClock, true)
                putParcelable("${SAMSUNG}chronometerRemoteView", clock)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Samsung-Timerkarte nicht erstellt", e)
            null
        }

    private fun action(context: Context, command: String, label: String, icon: Int): Notification.Action =
        Notification.Action.Builder(
            Icon.createWithResource(context, icon),
            label,
            TimerCommandReceiver.pendingIntent(context, TimerCommandSender.Sender.PHONE, command)
        ).build()
}
