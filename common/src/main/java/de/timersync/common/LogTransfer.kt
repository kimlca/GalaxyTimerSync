package de.timersync.common

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Packs the watch's permanent log for one Data Layer message: JSON, gzip-compressed
 * (the log compresses to a fraction, its texts repeat a lot). If it is still too big for
 * a message, the oldest events are dropped until it fits; `eventsOmitted` says how many.
 */
object LogTransfer {
    /** Data Layer messages carry up to about 100 KB. */
    const val MAX_BYTES = 90 * 1024

    fun pack(header: JSONObject, events: JSONArray, maxBytes: Int = MAX_BYTES): ByteArray {
        var from = 0
        while (true) {
            val kept = JSONArray()
            for (i in from until events.length()) kept.put(events.get(i))
            val payload = JSONObject(header.toString())
                .put("events", kept)
                .put("eventsOmitted", from)
            val bytes = gzip(payload.toString())
            val remaining = events.length() - from
            if (bytes.size <= maxBytes || remaining <= 1) return bytes
            from += maxOf(1, remaining / 4)
        }
    }

    fun unpack(bytes: ByteArray): JSONObject =
        JSONObject(GZIPInputStream(ByteArrayInputStream(bytes)).use { it.readBytes() }.toString(Charsets.UTF_8))

    private fun gzip(text: String): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(text.toByteArray(Charsets.UTF_8)) }
        return out.toByteArray()
    }
}
