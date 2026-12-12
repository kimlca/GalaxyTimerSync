package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedWidthTextTest {
    /** Widths measured on a Galaxy S26 Ultra in One UI's "sec" font at 100 px (1.1.8). */
    private val oneUi = mapOf(
        '0' to 61f, '1' to 46f, '2' to 58f, '3' to 60f, '4' to 60f, '5' to 59f, '6' to 61f,
        '7' to 56f, '8' to 61f, '9' to 61f, ':' to 25f,
        FixedWidthText.HAIR_SPACE to 10f, FixedWidthText.SIX_PER_EM_SPACE to 100f / 6,
        FixedWidthText.FOUR_PER_EM_SPACE to 25f, FixedWidthText.WORD_JOINER to 0f,
    )
    private val measure: (String) -> Float = { s -> s.sumOf { oneUi.getValue(it).toDouble() }.toFloat() }

    private fun spread(widths: List<Float>) = widths.max() - widths.min()

    @Test
    fun allClockTextsGetNearlyTheSameWidthInOneUi() {
        val minutes = (0 until 3600).map { s -> measure(FixedWidthText.pad("%02d:%02d".format(s / 60, s % 60), measure)) }
        // Unpadded the width varies by 60 units (four "1" against four "0"); padded within 3,
        // about 1 px at the chip's text size (the space widths allow steps of 1.67).
        assertTrue("spread ${spread(minutes)}", spread(minutes) <= 3f)
        val hours = (0 until 3600 step 7).map { s ->
            measure(FixedWidthText.pad("1:%02d:%02d".format(s / 60, s % 60), measure))
        }
        assertTrue("spread ${spread(hours)}", spread(hours) <= 3f)
    }

    @Test
    fun digitsStayUntouchedAndPaddingGoesToTheEnd() {
        val padded = FixedWidthText.pad("11:11", measure)
        assertTrue(padded.startsWith("11:11"))
        assertEquals(FixedWidthText.WORD_JOINER, padded.last())
        assertTrue(padded.drop(5).dropLast(1).all {
            it == FixedWidthText.HAIR_SPACE || it == FixedWidthText.SIX_PER_EM_SPACE || it == FixedWidthText.FOUR_PER_EM_SPACE
        })
    }

    @Test
    fun trimKeepsThePadding() {
        val padded = FixedWidthText.pad("11:11", measure)
        assertEquals(padded, padded.trim())
        assertEquals(padded, padded.trim { it <= ' ' }) // Java's String.trim()
    }

    @Test
    fun textWithoutDigitsOrUnmeasurableSpacesStaysAsIs() {
        assertEquals("Pausiert", FixedWidthText.pad("Pausiert", measure))
        val noSpaces: (String) -> Float = { s -> if (s.length == 1 && s[0] in "   ") 0f else measure(s) }
        assertEquals("11:11", FixedWidthText.pad("11:11", noSpaces))
    }

    @Test
    fun monospaceDigitsReplaceOnlyDigits() {
        assertEquals("𝟶𝟷:𝟿", FixedWidthText.monospaceDigits("01:9"))
    }

    @Test
    fun fontWithEqualDigitsGetsNoPadding() {
        // Roboto: every digit 1150/2048 em.
        val roboto: (String) -> Float = { s -> s.sumOf { (if (it.isDigit()) 56.15f else 10f).toDouble() }.toFloat() }
        assertEquals("11:11", FixedWidthText.pad("11:11", roboto))
        assertEquals("08:47", FixedWidthText.pad("08:47", roboto))
    }
}
