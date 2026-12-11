package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimerCommandSenderTest {
    private val phone = TimerCommandSender.Sender.PHONE

    @Test
    fun reportsOnlyProgressAndProblems() {
        assertEquals("Wird gesendet …", TimerCommandSender.feedbackText("sending", emptyList(), phone))
        assertEquals("Watch nicht verbunden", TimerCommandSender.feedbackText("no_watch_connected", emptyList(), phone))
        assertEquals("Senden fehlgeschlagen", TimerCommandSender.feedbackText("send_failed", emptyList(), phone))
        assertEquals(
            "Keine Reaktion erkannt – bitte erneut versuchen",
            TimerCommandSender.feedbackText("sent_to_watch", listOf("no_state_change_observed"), phone)
        )
        // The watch found no timer: its display on the phone was outdated.
        assertEquals(
            "Auf der Watch läuft kein Timer mehr",
            TimerCommandSender.feedbackText("sent_to_watch", listOf("no_timer"), phone)
        )
        // Delivered or confirmed: the timer display shows the result.
        assertNull(TimerCommandSender.feedbackText("sent_to_watch", emptyList(), phone))
        assertNull(TimerCommandSender.feedbackText("sent_to_watch", listOf("state_changed"), phone))
    }
}
