package de.timersync.wear

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var state: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 24, 18, 18) }
        status = TextView(this).apply { textSize = 14f }
        state = TextView(this).apply { textSize = 12f; setPadding(0, 12, 0, 12) }
        layout.addView(TextView(this).apply { text = "Timer Sync"; textSize = 20f })
        layout.addView(status)
        layout.addView(Button(this).apply { text = "Benachrichtigungszugriff"; setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } })
        layout.addView(state)
        listOf("pause" to "Handy-Timer pausieren", "resume" to "Handy-Timer fortsetzen", "cancel" to "Handy-Timer abbrechen").forEach { (cmd, label) ->
            layout.addView(Button(this).apply { text = label; setOnClickListener { sendCommand(cmd) } })
        }
        setContentView(layout)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true
        status.text = if (enabled) "Benachrichtigungszugriff aktiv" else "Benachrichtigungszugriff fehlt"
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val local = prefs.getString("local_state", "Noch kein Timer erkannt.")
        val remote = prefs.getString("remote_state", "Noch kein Handy-Timer empfangen.")
        state.text = "UHR-TIMER\n${pretty(local)}\n\nHANDY-TIMER\n${pretty(remote)}"
    }

    private fun pretty(raw: String?): String = try { JSONObject(raw ?: "{}").toString(2) } catch (_: Exception) { raw ?: "—" }

    private fun sendCommand(command: String) {
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { Wearable.getMessageClient(this).sendMessage(it.id, "/timer/command", command.toByteArray()) }
        }
    }
}
