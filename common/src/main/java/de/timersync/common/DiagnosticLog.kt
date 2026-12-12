package de.timersync.common

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableStatusCodes
import org.json.JSONArray
import org.json.JSONObject

/**
 * SQLite-backed diagnostic event store used by both apps.
 *
 * Every event goes into a rolling buffer (session id ""), capped at 100
 * events. While a diagnostic session is recording (or its transport is still
 * being captured) the event is also stored under the session id, capped at
 * 150 events. Starting a session copies the last 30 seconds of the rolling
 * buffer as pre-roll; at most two sessions are kept.
 *
 * Event fields: device ("phone"/"watch"), event (human readable text), type,
 * action, result and detail; see docs/DIAGNOSTICS.md.
 */
object DiagnosticLog {
    const val CAPABILITY_NAME = SyncProtocol.CAPABILITY
    private const val PREFS = SyncProtocol.PREFS
    private const val DB_NAME = "timer_diagnostics.db"
    private const val DB_VERSION = 1
    private const val TABLE = "events"
    private const val MAX_ROLLING_EVENTS = 100
    private const val MAX_SESSION_EVENTS = 150
    private const val MAX_STORED_SESSIONS = 2
    private const val PRE_ROLL_MS = 30_000L

    private class Store(context: Context) : SQLiteOpenHelper(
        context.applicationContext, DB_NAME, null, DB_VERSION
    ) {
        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                """CREATE TABLE $TABLE (
                    _id INTEGER PRIMARY KEY AUTOINCREMENT,
                    session_id TEXT NOT NULL,
                    time_ms INTEGER NOT NULL,
                    elapsed_ms INTEGER NOT NULL,
                    boot_epoch_ms INTEGER NOT NULL,
                    device TEXT NOT NULL,
                    event TEXT NOT NULL,
                    event_type TEXT NOT NULL,
                    action TEXT NOT NULL,
                    result TEXT NOT NULL,
                    detail TEXT NOT NULL
                )""".trimIndent()
            )
            db.execSQL("CREATE INDEX idx_events_session_id ON $TABLE(session_id, _id)")
            db.execSQL("CREATE INDEX idx_events_time ON $TABLE(time_ms)")
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
    }

    @Volatile
    private var database: Store? = null

    private fun store(context: Context): Store {
        database?.let { return it }
        return synchronized(this) {
            database ?: Store(context.applicationContext).also { database = it }
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun advertiseCapability(context: Context, device: String) {
        Wearable.getCapabilityClient(context).addLocalCapability(CAPABILITY_NAME)
            .addOnFailureListener { error ->
                val duplicate = error is ApiException &&
                    error.statusCode == WearableStatusCodes.DUPLICATE_CAPABILITY
                if (!duplicate) {
                    record(
                        context, device, "Diagnosefähigkeit konnte nicht veröffentlicht werden",
                        type = "diagnostic_transport", action = "capability", result = "failed",
                        detail = error.javaClass.simpleName + ": " + (error.message ?: "")
                    )
                    Log.w("TimerSyncDiagnostics", "Could not advertise Wearable capability", error)
                }
            }
    }

    @Synchronized
    fun record(
        context: Context,
        device: String,
        message: String,
        type: String = "event",
        action: String = "",
        result: String = "",
        detail: String = ""
    ) {
        runCatching {
            val now = System.currentTimeMillis()
            val elapsed = SystemClock.elapsedRealtime()
            val p = prefs(context)
            val sessionId = if (
                p.getBoolean("diagnostic_recording", false) ||
                p.getBoolean("diagnostic_session_collect_transport", false)
            ) {
                p.getString("diagnostic_session_id", "").orEmpty()
            } else ""

            val db = store(context).writableDatabase
            db.beginTransaction()
            try {
                insertEvent(db, "", now, elapsed, now - elapsed, device, message, type, action, result, detail)
                prune(db, "", MAX_ROLLING_EVENTS)
                if (sessionId.isNotBlank()) {
                    val currentCount = count(db, sessionId)
                    if (currentCount >= MAX_SESSION_EVENTS) {
                        p.edit().putInt(
                            "diagnostic_session_events_dropped",
                            p.getInt("diagnostic_session_events_dropped", 0) + 1
                        ).apply()
                    }
                    insertEvent(db, sessionId, now, elapsed, now - elapsed, device, message, type, action, result, detail)
                    prune(db, sessionId, MAX_SESSION_EVENTS)
                }
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
        }.onFailure { error ->
            Log.e("TimerSyncDiagnostics", "Could not store diagnostic event", error)
        }
    }

    @Synchronized
    fun start(context: Context, sessionId: String): Int {
        require(sessionId.isNotBlank()) { "sessionId must not be blank" }
        val now = System.currentTimeMillis()
        val p = prefs(context)
        val db = store(context).writableDatabase
        var copied = 0
        db.beginTransaction()
        try {
            db.delete(TABLE, "session_id = ?", arrayOf(sessionId))
            val bufferedRows = mutableListOf<ContentValues>()
            val cursor = db.query(
                TABLE,
                arrayOf("time_ms", "elapsed_ms", "boot_epoch_ms", "device", "event",
                    "event_type", "action", "result", "detail"),
                "session_id = ? AND time_ms >= ?",
                arrayOf("", (now - PRE_ROLL_MS).toString()),
                null, null, "_id ASC"
            )
            cursor.use {
                while (it.moveToNext()) {
                    bufferedRows += ContentValues().apply {
                        put("session_id", sessionId)
                        put("time_ms", it.getLong(0))
                        put("elapsed_ms", it.getLong(1))
                        put("boot_epoch_ms", it.getLong(2))
                        put("device", it.getString(3))
                        put("event", it.getString(4))
                        put("event_type", it.getString(5))
                        put("action", it.getString(6))
                        put("result", it.getString(7))
                        put("detail", it.getString(8))
                    }
                }
            }
            bufferedRows.forEach { values ->
                db.insertOrThrow(TABLE, null, values)
                copied++
            }
            prune(db, sessionId, MAX_SESSION_EVENTS)
            pruneOldSessions(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        val saved = p.edit()
            .putBoolean("diagnostic_recording", true)
            .putBoolean("diagnostic_session_collect_transport", true)
            .putString("diagnostic_session_id", sessionId)
            .putLong("diagnostic_session_started_at", now)
            .putLong("diagnostic_session_stopped_at", 0L)
            .putInt("diagnostic_session_events_dropped", maxOf(0, copied - MAX_SESSION_EVENTS))
            .commit()
        if (!saved) Log.e("TimerSyncDiagnostics", "Could not persist diagnostic session state")
        return copied
    }

    @Synchronized
    fun stop(context: Context): JSONArray {
        prefs(context).edit()
            .putBoolean("diagnostic_recording", false)
            .putLong("diagnostic_session_stopped_at", System.currentTimeMillis())
            .commit()
        return sessionEvents(context)
    }

    /**
     * Close the session event stream only after the Watch has acknowledged
     * durable receipt of its final report. Transport events after the user
     * taps Stop must remain part of the same diagnostic session.
     */
    @Synchronized
    fun finishTransportCapture(context: Context) {
        prefs(context).edit()
            .putBoolean("diagnostic_session_collect_transport", false)
            .commit()
    }

    fun isRecording(context: Context): Boolean =
        prefs(context).getBoolean("diagnostic_recording", false)

    @Synchronized
    fun sessionEvents(context: Context): JSONArray =
        readEvents(store(context).readableDatabase, prefs(context).getString("diagnostic_session_id", "").orEmpty())

    @Synchronized
    fun recentEvents(context: Context): JSONArray =
        readEvents(store(context).readableDatabase, "")

    fun sessionId(context: Context): String =
        prefs(context).getString("diagnostic_session_id", "").orEmpty()

    fun sessionDroppedCount(context: Context): Int =
        prefs(context).getInt("diagnostic_session_events_dropped", 0)

    fun sessionStartedAt(context: Context): Long =
        prefs(context).getLong("diagnostic_session_started_at", 0L)

    fun sessionStoppedAt(context: Context): Long =
        prefs(context).getLong("diagnostic_session_stopped_at", 0L)

    private fun insertEvent(
        db: SQLiteDatabase,
        sessionId: String,
        time: Long,
        elapsed: Long,
        bootEpoch: Long,
        device: String,
        message: String,
        type: String,
        action: String,
        result: String,
        detail: String
    ) {
        val values = ContentValues().apply {
            put("session_id", sessionId)
            put("time_ms", time)
            put("elapsed_ms", elapsed)
            put("boot_epoch_ms", bootEpoch)
            put("device", device)
            put("event", message)
            put("event_type", type)
            put("action", action)
            put("result", result)
            put("detail", detail)
        }
        db.insertOrThrow(TABLE, null, values)
    }

    private fun count(db: SQLiteDatabase, sessionId: String): Int {
        db.rawQuery("SELECT COUNT(*) FROM $TABLE WHERE session_id = ?", arrayOf(sessionId)).use {
            return if (it.moveToFirst()) it.getInt(0) else 0
        }
    }

    private fun prune(db: SQLiteDatabase, sessionId: String, max: Int) {
        db.delete(
            TABLE,
            "_id NOT IN (SELECT _id FROM $TABLE WHERE session_id = ? ORDER BY _id DESC LIMIT ?)"
            + " AND session_id = ?",
            arrayOf(sessionId, max.toString(), sessionId)
        )
    }

    private fun pruneOldSessions(db: SQLiteDatabase) {
        db.delete(
            TABLE,
            "session_id <> '' AND session_id NOT IN (" +
                "SELECT session_id FROM $TABLE WHERE session_id <> '' " +
                "GROUP BY session_id ORDER BY MAX(_id) DESC LIMIT ?)",
            arrayOf(MAX_STORED_SESSIONS.toString())
        )
    }

    private fun readEvents(db: SQLiteDatabase, sessionId: String): JSONArray {
        val result = JSONArray()
        db.query(
            TABLE,
            arrayOf("time_ms", "elapsed_ms", "boot_epoch_ms", "device", "event",
                "event_type", "action", "result", "detail"),
            "session_id = ?",
            arrayOf(sessionId),
            null, null, "_id ASC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                result.put(
                    JSONObject()
                        .put("time", cursor.getLong(0))
                        .put("elapsedRealtimeMs", cursor.getLong(1))
                        .put("bootEpochMs", cursor.getLong(2))
                        .put("device", cursor.getString(3))
                        .put("event", cursor.getString(4))
                        .put("type", cursor.getString(5))
                        .put("action", cursor.getString(6))
                        .put("result", cursor.getString(7))
                        .put("detail", cursor.getString(8))
                )
            }
        }
        return result
    }
}
