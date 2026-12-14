package de.timersync.common

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LogTransferTest {
    private fun events(count: Int) = JSONArray().apply {
        repeat(count) { i ->
            put(JSONObject().put("time", 1_000L + i).put("event", "Handy-Befehl empfangen: pause #$i")
                .put("type", "timer_control").put("result", "received").put("level", "info"))
        }
    }

    @Test
    fun roundTripKeepsEverythingThatFits() {
        val packed = LogTransfer.pack(JSONObject().put("device", "watch"), events(500))
        val back = LogTransfer.unpack(packed)
        assertEquals("watch", back.getString("device"))
        assertEquals(500, back.getJSONArray("events").length())
        assertEquals(0, back.getInt("eventsOmitted"))
        assertTrue("500 events packed to ${packed.size} bytes", packed.size < LogTransfer.MAX_BYTES)
    }

    @Test
    fun oldestEventsGoWhenItDoesNotFit() {
        val back = LogTransfer.unpack(LogTransfer.pack(JSONObject(), events(500), maxBytes = 2_000))
        val kept = back.getJSONArray("events")
        assertTrue(kept.length() in 1 until 500)
        assertEquals(500 - kept.length(), back.getInt("eventsOmitted"))
        // The newest event is always kept.
        assertEquals(1_499L, kept.getJSONObject(kept.length() - 1).getLong("time"))
    }
}
