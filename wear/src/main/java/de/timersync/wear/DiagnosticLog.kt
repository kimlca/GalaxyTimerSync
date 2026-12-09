package de.timersync.wear

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Bounded, local diagnostic buffer. Only an explicitly started session is
 * retained as a session; the rolling buffer keeps at most 300 recent events.
 */
object DiagnosticLog {
    private const val PREFS = "sync"
    private const val ROLLING_KEY = "diagnostic_events"
    private const val SESSION_KEY = "diagnostic_session_events"
    private const val MAX_ROLLING_EVENTS = 300
    private const val MAX_SESSION_EVENTS = 300
    private const val PRE_ROLL_SECONDS_MS = 30_000L

    @Synchronized
    fun record(context: Context, device: String, message: String) {
        runCatching {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            val event = JSONObject()
                .put("time", now)
                .put("device", device)
                .put("event", message)

            val rolling = readArray(prefs.getString(ROLLING_KEY, "[]"))
            rolling.put(event)
            val trimmedRolling = trimArray(rolling, MAX_ROLLING_EVENTS)

            val editor = prefs.edit().putString(ROLLING_KEY, trimmedRolling.toString())
            if (prefs.getBoolean("diagnostic_recording", false)) {
                val session = readArray(prefs.getString(SESSION_KEY, "[]"))
                session.put(JSONObject(event.toString()))
                editor.putString(SESSION_KEY, trimArray(session, MAX_SESSION_EVENTS).toString())
            }
            editor.apply()
        }
    }

    @Synchronized
    fun start(context: Context, sessionId: String): Int {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val rolling = readArray(prefs.getString(ROLLING_KEY, "[]"))
        val session = JSONArray()
        for (index in 0 until rolling.length()) {
            val item = rolling.optJSONObject(index) ?: continue
            if (item.optLong("time") >= now - PRE_ROLL_SECONDS_MS) {
                session.put(JSONObject(item.toString()))
            }
        }
        prefs.edit()
            .putBoolean("diagnostic_recording", true)
            .putString("diagnostic_session_id", sessionId)
            .putLong("diagnostic_session_started_at", now)
            .putLong("diagnostic_session_stopped_at", 0L)
            .putString(SESSION_KEY, session.toString())
            .apply()
        return session.length()
    }

    @Synchronized
    fun stop(context: Context): JSONArray {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val events = readArray(prefs.getString(SESSION_KEY, "[]"))
        prefs.edit()
            .putBoolean("diagnostic_recording", false)
            .putLong("diagnostic_session_stopped_at", now)
            .putString(SESSION_KEY, events.toString())
            .apply()
        return events
    }

    fun isRecording(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean("diagnostic_recording", false)

    fun sessionEvents(context: Context): JSONArray =
        readArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(SESSION_KEY, "[]"))

    fun recentEvents(context: Context): JSONArray =
        readArray(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(ROLLING_KEY, "[]"))

    fun sessionId(context: Context): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("diagnostic_session_id", "").orEmpty()

    private fun readArray(raw: String?): JSONArray =
        runCatching { JSONArray(raw ?: "[]") }.getOrElse { JSONArray() }

    private fun trimArray(source: JSONArray, max: Int): JSONArray {
        val result = JSONArray()
        for (index in maxOf(0, source.length() - max) until source.length()) {
            val item = source.optJSONObject(index) ?: continue
            result.put(JSONObject(item.toString()))
        }
        return result
    }
}
