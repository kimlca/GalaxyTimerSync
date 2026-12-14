package de.timersync.common

import android.content.Context

/**
 * Writes an uncaught exception into the permanent log before the app goes down, then
 * hands it on to Android's own handler (which shows or reports the crash as usual).
 * Costs nothing until a crash happens.
 */
object CrashRecorder {
    private const val MAX_DETAIL = 1500

    fun install(context: Context, device: String) {
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, device, previous))
    }

    private class Handler(
        private val context: Context,
        private val device: String,
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            runCatching {
                DiagnosticLog.record(
                    context, device, "Absturz: ${error.javaClass.simpleName}",
                    type = "crash", action = thread.name, result = "crash",
                    detail = describe(error)
                )
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Exception chain and the first stack frames, short enough for the log. */
    fun describe(error: Throwable): String = buildString {
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < 3) {
            if (depth > 0) append(" | caused by ")
            append(current.javaClass.name).append(": ").append(current.message.orEmpty())
            current.stackTrace.take(if (depth == 0) 8 else 3).forEach { append(" @ ").append(it) }
            current = current.cause?.takeIf { it !== current }
            depth++
        }
    }.take(MAX_DETAIL)
}
