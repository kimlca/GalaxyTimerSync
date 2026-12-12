package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Test

class FixedWidthTextTest {
    // A proportional font: "1" is narrow, "0" wide, the hair space 1 unit.
    private val widths = mapOf('1' to 4f, '0' to 10f, ':' to 3f, FixedWidthText.HAIR_SPACE to 1f)
    private val measure: (String) -> Float = { s -> s.sumOf { (widths[it] ?: 8f).toDouble() }.toFloat() }

    @Test
    fun everyTextGetsTheWidestWidth() {
        val wide = FixedWidthText.pad("00:00", measure)
        val narrow = FixedWidthText.pad("11:11", measure)
        val mixed = FixedWidthText.pad("10:58", measure)
        assertEquals(measure("00:00"), measure(wide), 0.5f)
        assertEquals(measure("00:00"), measure(narrow), 0.5f)
        assertEquals(measure("00:00"), measure(mixed), 0.5f)
    }

    @Test
    fun paddingIsSplitAroundTheText() {
        val padded = FixedWidthText.pad("11:11", measure)
        assertEquals("11:11", padded.trim { it == FixedWidthText.HAIR_SPACE })
        val before = padded.takeWhile { it == FixedWidthText.HAIR_SPACE }.length
        val after = padded.takeLastWhile { it == FixedWidthText.HAIR_SPACE }.length
        assertEquals(24, before + after)
        assertEquals(12, before)
    }

    @Test
    fun textWithoutDigitsOrUnmeasurableSpaceStaysAsIs() {
        assertEquals("Pausiert", FixedWidthText.pad("Pausiert", measure))
        assertEquals("11:11", FixedWidthText.pad("11:11", { s -> if (s == FixedWidthText.HAIR_SPACE.toString()) 0f else measure(s) }))
    }

    @Test
    fun javaTrimKeepsThePadding() {
        val padded = FixedWidthText.pad("11:11", measure)
        assertEquals(padded, padded.trim { it <= ' ' })
    }
}
