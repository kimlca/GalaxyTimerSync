package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedWidthTextTest {
    private val hair = FixedWidthText.HAIR_SPACE

    // A proportional font: "1" is narrow, "0" wide, other digits 8, the hair space 1 unit.
    private val widths = mapOf('1' to 4f, '0' to 10f, ':' to 3f, hair to 1f)
    private val measure: (String) -> Float = { s -> s.sumOf { (widths[it] ?: 8f).toDouble() }.toFloat() }

    @Test
    fun everyTextGetsTheWidthOfTheWidestDigits() {
        for (clock in listOf("00:00", "11:11", "10:58", "1:07:19")) {
            val padded = FixedWidthText.tabular(clock, measure, fineSpaces = emptyList())
            val widest = clock.map { if (it.isDigit()) '0' else it }.joinToString("")
            assertEquals(clock, measure(widest), measure(padded), 0.5f)
        }
    }

    @Test
    fun eachDigitKeepsItsPlace() {
        // Narrow "1": 6 units missing, 3 before and 3 after it. "0" needs nothing.
        assertEquals("$hair$hair${hair}1$hair$hair${hair}0:$hair$hair${hair}1$hair$hair${hair}0",
            FixedWidthText.tabular("10:10", measure, fineSpaces = emptyList()))
    }

    @Test
    fun paddingSurvivesTrimAtTheEnds() {
        val padded = FixedWidthText.tabular("11:11", measure)
        val trimmed = padded.trim()
        assertTrue(measure("00:00") - measure(trimmed) <= 6f)
        assertTrue(trimmed.contains(hair))
    }

    @Test
    fun roundingIsCarriedOver() {
        // A hair space of 4 units: every "1" misses 6, i.e. 1.5 spaces. Per digit rounding
        // would give 2 or 1; carried over the four digits it is 6 spaces = 24 units.
        val coarse: (String) -> Float = { s -> s.sumOf { (if (it == hair) 4f else widths[it] ?: 8f).toDouble() }.toFloat() }
        val padded = FixedWidthText.tabular("11:11", coarse, fineSpaces = emptyList())
        assertEquals(coarse("00:00"), coarse(padded), 2f)
    }

    @Test
    fun textWithoutDigitsOrUnmeasurableSpaceStaysAsIs() {
        assertEquals("Pausiert", FixedWidthText.tabular("Pausiert", measure))
        assertEquals("11:11", FixedWidthText.tabular("11:11", { s -> if (s == hair.toString()) 0f else measure(s) }))
    }

    @Test
    fun monospaceDigitsReplaceOnlyDigits() {
        assertEquals("𝟶𝟷:𝟿", FixedWidthText.monospaceDigits("01:9"))
    }

    /** Widths measured on a Galaxy S26 Ultra in One UI's "sec" font at 100 px (1.1.8). */
    private val oneUi = mapOf(
        '0' to 61f, '1' to 46f, '2' to 58f, '3' to 60f, '4' to 60f, '5' to 59f, '6' to 61f,
        '7' to 56f, '8' to 61f, '9' to 61f, ':' to 25f,
        FixedWidthText.HAIR_SPACE to 10f, FixedWidthText.SIX_PER_EM_SPACE to 100f / 6,
        FixedWidthText.FOUR_PER_EM_SPACE to 25f,
    )
    private val oneUiMeasure: (String) -> Float = { s -> s.sumOf { oneUi.getValue(it).toDouble() }.toFloat() }

    @Test
    fun allClockTextsGetNearlyTheSameWidthInOneUi() {
        val widths = (0 until 3600).map { seconds ->
            val clock = "%02d:%02d".format(seconds / 60, seconds % 60)
            oneUiMeasure(FixedWidthText.tabular(clock, oneUiMeasure))
        }
        // Per-digit padding alone varies by up to a hair space (10); the mix keeps it within 3
        // (about 1 px at the chip's text size).
        assertTrue("spread ${widths.max() - widths.min()}", widths.max() - widths.min() <= 3f)
        val hours = listOf("1:00:00", "1:11:11", "2:47:58").map { oneUiMeasure(FixedWidthText.tabular(it, oneUiMeasure)) }
        assertTrue("spread ${hours.max() - hours.min()}", hours.max() - hours.min() <= 3f)
    }

    @Test
    fun fineCorrectionSitsBeforeTheColon() {
        val padded = FixedWidthText.tabular("11:11", oneUiMeasure)
        assertTrue(padded.trim().first() == '1' || padded.first() == FixedWidthText.HAIR_SPACE)
        val beforeColon = padded.substringBefore(':')
        assertTrue(beforeColon.any { it == FixedWidthText.SIX_PER_EM_SPACE || it == FixedWidthText.FOUR_PER_EM_SPACE || it == FixedWidthText.HAIR_SPACE })
    }
}
