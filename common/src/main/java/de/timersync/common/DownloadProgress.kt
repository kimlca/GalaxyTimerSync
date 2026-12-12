package de.timersync.common

import java.util.Locale

/**
 * Progress of an update download.
 *
 * @param bytes bytes received so far.
 * @param totalBytes expected size, or `null` if the server sent no length.
 */
data class DownloadProgress(val bytes: Long, val totalBytes: Long?) {
    /** 0–100, or `null` while the total size is unknown. */
    val percent: Int?
        get() = totalBytes?.takeIf { it > 0 }?.let { total ->
            ((bytes.coerceIn(0, total) * 100) / total).toInt()
        }

    /** Short text, e.g. `45 % · 1,8 von 4,2 MB` (German) or `45 % · 1.8 of 4.2 MB`. */
    fun describe(): String {
        val percent = percent
        return if (percent == null || totalBytes == null) {
            "${megabytes(bytes)} MB"
        } else {
            "$percent % · ${megabytes(bytes)}" + Lang.t(" von ", " of ") + "${megabytes(totalBytes)} MB"
        }
    }

    private fun megabytes(value: Long): String =
        String.format(if (Lang.german) Locale.GERMANY else Locale.US, "%.1f", value / 1_048_576.0)
}
