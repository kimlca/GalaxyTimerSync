package de.timersync.common

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TimerCommandSenderTest {
    private val phone = TimerCommandSender.Sender.PHONE

    @After
    fun resetLanguage() {
        Lang.forceGerman = null
    }

    @Test
    fun englishTexts() {
        Lang.forceGerman = false
        assertEquals("Sending …", TimerCommandSender.feedbackText("sending", emptyList(), phone))
        assertEquals("Watch not connected", TimerCommandSender.feedbackText("no_watch_connected", emptyList(), phone))
        assertEquals(
            "Phone not connected",
            TimerCommandSender.feedbackText("no_phone_connected", emptyList(), TimerCommandSender.Sender.WATCH)
        )
        assertEquals(
            "No timer is running on the watch any more",
            TimerCommandSender.feedbackText("sent_to_watch", listOf("no_timer"), phone)
        )
    }

    @Test
    fun reportsOnlyProgressAndProblems() {
        Lang.forceGerman = true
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
