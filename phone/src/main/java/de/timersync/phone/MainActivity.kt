package de.timersync.phone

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
        val layout = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(36, 48, 36, 36) }
        status = TextView(this).apply { textSize = 18f }
        state = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 24) }
        layout.addView(TextView(this).apply { text = "Samsung Timer Sync · Handy"; textSize = 24f })
        layout.addView(status)
        layout.addView(Button(this).apply { text = "Benachrichtigungszugriff öffnen"; setOnClickListener { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) } })
        layout.addView(state)
        listOf("pause" to "Uhr-Timer pausieren", "resume" to "Uhr-Timer fortsetzen", "cancel" to "Uhr-Timer abbrechen").forEach { (cmd, label) ->
            layout.addView(Button(this).apply { text = label; setOnClickListener { sendCommand(cmd) } })
        }
        setContentView(layout)
    }

    override fun onResume() { super.onResume(); refresh() }

    private fun refresh() {
        val enabled = Settings.Secure.getString(contentResolver, "enabled_notification_listeners")?.contains(packageName) == true
        status.text = if (enabled) "Benachrichtigungszugriff: aktiviert" else "Benachrichtigungszugriff: noch nicht aktiviert"
        val prefs = getSharedPreferences("sync", MODE_PRIVATE)
        val local = prefs.getString("local_state", "Noch keine Timer-Benachrichtigung erkannt.")
        val remote = prefs.getString("remote_state", "Noch kein Zustand von der Uhr empfangen.")
        state.text = "LOKALER HANDY-TIMER\n${pretty(local)}\n\nTIMER VON DER UHR\n${pretty(remote)}"
    }

    private fun pretty(raw: String?): String = try { JSONObject(raw ?: "{}").toString(2) } catch (_: Exception) { raw ?: "—" }

    private fun sendCommand(command: String) {
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { Wearable.getMessageClient(this).sendMessage(it.id, "/timer/command", command.toByteArray()) }
        }
    }
}
