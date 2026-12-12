package de.timersync.common

/**
 * Keeps a ticking clock text ("12:41") at one width. The status bar font has
 * proportional digits, so "11:11" is narrower than "08:08" and everything to the
 * right of the text jumps every second. The text is padded with narrow spaces up to
 * the width it would have with the widest digit in every place.
 */
object FixedWidthText {
    /** Hair space: the narrowest space, for fine padding. Not removed by trim(). */
    const val HAIR_SPACE = ' '

    /**
     * Pads [text] to the width of the same text with every digit replaced by the widest
     * digit. [measure] gives a string's width in the target font. Half the padding goes
     * before the text and half after it, so the digits stay centred.
     */
    fun pad(text: String, measure: (String) -> Float, space: Char = HAIR_SPACE): String {
        if (text.none { it.isDigit() }) return text
        val spaceWidth = measure(space.toString())
        if (spaceWidth <= 0f) return text
        val widest = ('0'..'9').maxByOrNull { measure(it.toString()) } ?: return text
        val target = measure(text.map { if (it.isDigit()) widest else it }.joinToString(""))
        val missing = target - measure(text)
        val count = Math.round(missing / spaceWidth)
        if (count <= 0) return text
        val before = count / 2
        return space.toString().repeat(before) + text + space.toString().repeat(count - before)
    }
}
