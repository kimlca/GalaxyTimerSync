package de.timersync.common

import de.timersync.common.ClockScreenParser.Kind
import de.timersync.common.ClockScreenParser.Node
import org.junit.Assert.assertEquals
import org.junit.Test

class ClockScreenParserTest {
    private fun tab(name: String, selected: Boolean) = Node(text = name, clickable = true, selected = selected)
    private val tabs = listOf(tab("Alarm", false), tab("Weltuhr", false), tab("Stoppuhr", false))

    @Test
    fun runningTimerWithEndTime() {
        val screen = ClockScreenParser.parse(
            tabs + tab("Timer", true) + listOf(
                Node(text = "21:06", heightPx = 180),
                Node(text = "16:22", heightPx = 50),
                Node(text = "Abbrechen", clickable = true),
                Node(text = "Pause", clickable = true),
            )
        )
        assertEquals(Kind.RUNNING, screen.kind)
        assertEquals(21 * 60_000L + 6_000L, screen.remainingMs)
    }

    @Test
    fun pausedTimerWithHours() {
        val screen = ClockScreenParser.parse(
            listOf(
                Node(text = "1:05:00", heightPx = 160),
                Node(description = "Abbrechen", clickable = true),
                Node(description = "Fortsetzen", clickable = true),
            )
        )
        assertEquals(Kind.PAUSED, screen.kind)
        assertEquals(3_900_000L, screen.remainingMs)
    }

    @Test
    fun stopwatchIsNotATimer() {
        val selectedTab = ClockScreenParser.parse(
            listOf(tab("Stoppuhr", true), Node(text = "00:12", heightPx = 180), Node(text = "Fortsetzen", clickable = true))
        )
        assertEquals(Kind.OTHER, selectedTab.kind)
        val byButtons = ClockScreenParser.parse(
            listOf(
                Node(text = "00:12", heightPx = 180),
                Node(text = "Zurücksetzen", clickable = true),
                Node(text = "Fortsetzen", clickable = true),
            )
        )
        assertEquals(Kind.OTHER, byButtons.kind)
    }

    @Test
    fun idleTimerTab() {
        val screen = ClockScreenParser.parse(
            tabs + tab("Timer", true) + listOf(
                Node(text = "00:05:00", clickable = true), // preset
                Node(text = "Starten", clickable = true),
            )
        )
        assertEquals(Kind.IDLE, screen.kind)
    }

    @Test
    fun severalTimers() {
        val screen = ClockScreenParser.parse(
            listOf(
                Node(text = "21:06", heightPx = 90),
                Node(text = "04:30", heightPx = 90),
                Node(text = "Pause", clickable = true),
            )
        )
        assertEquals(Kind.SEVERAL, screen.kind)
    }

    @Test
    fun presetListWithPlainTextsIsIdle() {
        // After Abbrechen: the timer tab with presets whose texts are not clickable themselves.
        val screen = ClockScreenParser.parse(
            tabs + tab("Timer", true) + listOf(
                Node(text = "00:01:00", heightPx = 60),
                Node(text = "00:05:00", heightPx = 60),
                Node(text = "00:10:00", heightPx = 60),
                Node(text = "Starten", clickable = true),
            )
        )
        assertEquals(Kind.IDLE, screen.kind)
    }

    @Test
    fun clockTexts() {
        assertEquals(66_000L, ClockScreenParser.clockTextMs("01:06"))
        assertEquals(-1L, ClockScreenParser.clockTextMs("1 min"))
    }
}
