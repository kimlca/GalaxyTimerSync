package de.timersync.phone

import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.google.android.gms.wearable.Wearable
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var state: TextView
    private lateinit var prefs: SharedPreferences

    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "local_state" || key == "remote_state") refresh()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences("sync", MODE_PRIVATE)

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(36, 36, 36, 36)
        }

        content.addView(TextView(this).apply {
            text = "Samsung Timer Sync · Handy"
            textSize = 24f
        })

        status = TextView(this).apply {
            textSize = 18f
            setPadding(0, 12, 0, 12)
        }
        content.addView(status)

        content.addView(Button(this).apply {
            text = "Benachrichtigungszugriff öffnen"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        })

        state = TextView(this).apply {
            textSize = 14f
            setPadding(0, 20, 0, 20)
        }
        content.addView(state)

        listOf(
            "pause" to "Uhr-Timer pausieren",
            "resume" to "Uhr-Timer fortsetzen",
            "cancel" to "Uhr-Timer abbrechen"
        ).forEach { (command, label) ->
            content.addView(Button(this).apply {
                text = label
                setOnClickListener { sendCommand(command) }
            })
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        refresh()
    }

    override fun onPause() {
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        super.onPause()
    }

    private fun refresh() {
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        )?.contains(packageName) == true

        status.text = if (enabled) {
            "Benachrichtigungszugriff: aktiviert"
        } else {
            "Benachrichtigungszugriff: noch nicht aktiviert"
        }

        val local = prefs.getString("local_state", null)
        val remote = prefs.getString("remote_state", null)

        state.text = "LOKALER HANDY-TIMER\n${formatState(local, "Noch keine Timer-Benachrichtigung erkannt.")}" +
            "\n\nTIMER VON DER UHR\n${formatState(remote, "Noch kein Zustand von der Uhr empfangen.")}"
    }

    private fun formatState(raw: String?, emptyText: String): String {
        if (raw.isNullOrBlank()) return emptyText
        return try {
            val json = JSONObject(raw)
            val statusValue = json.optString("status")
            val title = json.optString("title")
            val text = json.optString("text")
            val bigText = json.optString("bigText")
            val packageName = json.optString("package")
            val postedAt = json.optLong("postedAt", json.optLong("when", 0L))

            val description = when (statusValue) {
                "notification_removed" -> "Timer-Benachrichtigung beendet oder entfernt"
                else -> listOf(title, text, bigText)
                    .filter { it.isNotBlank() }
                    .distinct()
                    .joinToString("\n")
                    .ifBlank { "Timer-Benachrichtigung erkannt" }
            }

            val source = if (json.optString("source") == "watch") "Uhr" else "Handy"
            val time = if (postedAt > 0L) {
                DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(postedAt))
            } else {
                "unbekannt"
            }

            "$description\nQuelle: $source\nPaket: ${packageName.ifBlank { "unbekannt" }}\nZuletzt aktualisiert: $time"
        } catch (_: Exception) {
            raw
        }
    }

    private fun sendCommand(command: String) {
        Wearable.getNodeClient(this).connectedNodes.addOnSuccessListener { nodes ->
            nodes.forEach { node ->
                Wearable.getMessageClient(this).sendMessage(
                    node.id,
                    "/timer/command",
                    command.toByteArray()
                )
            }
        }
    }
}
