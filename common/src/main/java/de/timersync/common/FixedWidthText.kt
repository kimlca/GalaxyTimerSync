package de.timersync.common

/**
 * Keeps a ticking clock text ("12:41") at one width. The status bar font has
 * proportional digits, so "11:11" is narrower than "08:08" and everything to the
 * right of the text jumps every second.
 */
object FixedWidthText {
    /** Hair space: the narrowest space, for fine padding. */
    const val HAIR_SPACE = ' '

    /**
     * Gives every digit of [text] the width of the widest digit, like tabular figures:
     * each narrower digit gets narrow spaces on both sides. The padding sits inside the
     * text, next to each digit, because a trim() on the receiving side would remove
     * padding at the ends (Kotlin's trim() removes Unicode spaces such as the hair
     * space). [measure] gives a string's width in the target font. Rounding is carried
     * from digit to digit, so the whole text is never off by more than half a space.
     */
    fun tabular(text: String, measure: (String) -> Float, space: Char = HAIR_SPACE): String {
        if (text.none { it.isDigit() }) return text
        val spaceWidth = measure(space.toString())
        if (spaceWidth <= 0f) return text
        val digitWidths = ('0'..'9').associateWith { measure(it.toString()) }
        val widest = digitWidths.values.max()
        val out = StringBuilder()
        var owed = 0f
        fun emit(extra: Float) {
            owed += extra
            val count = Math.round(owed / spaceWidth)
            if (count > 0) {
                repeat(count) { out.append(space) }
                owed -= count * spaceWidth
            }
        }
        for (c in text) {
            val missing = digitWidths[c]?.let { widest - it }
            if (missing == null) {
                out.append(c)
                continue
            }
            emit(missing / 2)
            out.append(c)
            emit(missing / 2)
        }
        return out.toString()
    }

    /**
     * Replaces the digits with Unicode's monospace digits (U+1D7F6…U+1D7FF), which have
     * one width by definition but come from a fallback font and look different.
     */
    fun monospaceDigits(text: String): String = buildString {
        for (c in text) {
            if (c in '0'..'9') appendCodePoint(0x1D7F6 + (c - '0')) else append(c)
        }
    }
}
