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

    fun send(context: Context, previous: TimerMirror.View, source: String) {
        val now = System.currentTimeMillis()
        val payload = TimerMirror.endedPayload(previous, "watch", now)
        synchronized(this) {
            if (TimerMirror.isSameEnd(lastPayload, payload)) return
            lastPayload = payload
        }
        val label = previous.label.ifBlank { "ohne Namen" }
        DiagnosticLog.record(context, "watch", "Watch-Timer abgelaufen ($label): Ende ans Handy gemeldet, Quelle=$source")
        val app = context.applicationContext
        Wearable.getNodeClient(app).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node ->
                Wearable.getMessageClient(app)
                    .sendMessage(node.id, SyncProtocol.PATH_TIMER_ENDED, payload.toByteArray(Charsets.UTF_8))
            }
        }
    }
}
