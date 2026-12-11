package de.timersync.common

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Receives the Pause/Resume/Cancel actions of the mirror notification. */
class TimerCommandReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val command = intent.getStringExtra(EXTRA_COMMAND) ?: return
        if (command !in TimerStateLogic.SUPPORTED_COMMANDS) return
        val sender = runCatching {
            TimerCommandSender.Sender.valueOf(intent.getStringExtra(EXTRA_SENDER).orEmpty())
        }.getOrNull() ?: return
        // Sending is asynchronous; keep the receiver alive until the Data Layer has the message.
        val pending = goAsync()
        TimerCommandSender.send(context, sender, command, "Benachrichtigung")
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ pending.finish() }, 3_000L)
    }

    companion object {
        private const val EXTRA_COMMAND = "command"
        private const val EXTRA_SENDER = "sender"

        fun pendingIntent(context: Context, sender: TimerCommandSender.Sender, command: String): PendingIntent {
            val intent = Intent(context, TimerCommandReceiver::class.java)
                .setAction("de.timersync.TIMER_COMMAND.$command")
                .putExtra(EXTRA_COMMAND, command)
                .putExtra(EXTRA_SENDER, sender.name)
            return PendingIntent.getBroadcast(
                context, command.hashCode(), intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
