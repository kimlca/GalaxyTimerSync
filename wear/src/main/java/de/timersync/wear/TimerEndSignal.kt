package de.timersync.wear

import android.content.Context
import com.google.android.gms.wearable.Wearable
import de.timersync.common.DiagnosticLog
import de.timersync.common.SyncProtocol
import de.timersync.common.TimerMirror

/**
 * Tells the phone that the watch timer ran out, at the moment the Samsung timer
 * itself ends (its notification ends, or its screen shows 00:00). Both sources
 * can report the same end, so a repeat is sent only once.
 */
object TimerEndSignal {
    @Volatile
    private var lastPayload: String? = null

    /** When the last end was reported; the timer rings for a while after that. */
    @Volatile
    private var endedAtEpochMs = 0L

    private const val RINGING_WINDOW_MS = 10 * 60_000L

    /** Within a few minutes after an end: Samsung's notifications now belong to the ringing timer. */
    fun isRinging(nowEpochMs: Long = System.currentTimeMillis()): Boolean =
        endedAtEpochMs > 0L && nowEpochMs - endedAtEpochMs in 0L until RINGING_WINDOW_MS

    fun send(context: Context, previous: TimerMirror.View, source: String) {
        val now = System.currentTimeMillis()
        val payload = TimerMirror.endedPayload(previous, "watch", now)
        synchronized(this) {
            if (TimerMirror.isSameEnd(lastPayload, payload)) return
            lastPayload = payload
            endedAtEpochMs = now
        }
        val label = previous.label.ifBlank { "ohne Namen" }
        DiagnosticLog.record(context, "watch", "Watch-Timer abgelaufen ($label): Ende ans Handy gemeldet, Quelle=$source")
        sendToPhone(context, payload)
    }

    /**
     * The ringing timer was stopped (on the watch or from the phone): the phone
     * removes its "Uhr-Timer abgelaufen" alert.
     */
    fun sendDismissed(context: Context) {
        if (!isRinging()) return
        val payload = org.json.JSONObject(lastPayload ?: "{}").put("dismissed", true).toString()
        endedAtEpochMs = 0L
        DiagnosticLog.record(context, "watch", "Klingelnder Watch-Timer beendet: ans Handy gemeldet")
        sendToPhone(context, payload)
    }

    private fun sendToPhone(context: Context, payload: String) {
        val app = context.applicationContext
        Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node ->
                Wearable.getMessageClient(app)
                    .sendMessage(node.id, SyncProtocol.PATH_TIMER_ENDED, payload.toByteArray(Charsets.UTF_8))
            }
        }
    }
}
