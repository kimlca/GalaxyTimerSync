package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Test

class LogLevelTest {
    @Test
    fun failuresAreErrors() {
        assertEquals(LogLevel.ERROR, LogLevel.of("timer_control", "timer_window_open_timeout"))
        assertEquals(LogLevel.ERROR, LogLevel.of("diagnostic_transport", "failed"))
        assertEquals(LogLevel.ERROR, LogLevel.of("crash", "crash"))
        assertEquals(LogLevel.ERROR, LogLevel.of("event", "", "Befehl fehlgeschlagen: pause"))
    }

    @Test
    fun expectedDetoursAreWarnings() {
        assertEquals(LogLevel.WARNING, LogLevel.of("timer_control", "accessibility_window_unavailable"))
        assertEquals(LogLevel.WARNING, LogLevel.of("timer_control", "no_timer"))
        assertEquals(LogLevel.WARNING, LogLevel.of("connection", "disconnected"))
    }

    @Test
    fun everythingElseIsInfo() {
        assertEquals(LogLevel.INFO, LogLevel.of("timer_control", "received", "Handy-Befehl empfangen: pause"))
        assertEquals(LogLevel.INFO, LogLevel.of("event", "", "Handy-Timer-Daten empfangen: Status=running"))
        assertEquals(LogLevel.INFO, LogLevel.of("timer_control", "screen_woken"))
    }

    @Test
    fun keysRoundTrip() {
        LogLevel.entries.forEach { assertEquals(it, LogLevel.fromKey(it.key)) }
        assertEquals(LogLevel.INFO, LogLevel.fromKey(null))
    }
}
