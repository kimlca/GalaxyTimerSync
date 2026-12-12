package de.timersync.common

/**
 * Keeps a ticking clock text ("12:41") at one width. The status bar font has
 * proportional digits, so "11:11" is narrower than "08:08" and everything to the
 * right of the text jumps every second.
 */
object FixedWidthText {
    /** Spaces of different widths (a tenth, a sixth and a quarter of an em). */
    const val HAIR_SPACE = ' '
    const val SIX_PER_EM_SPACE = ' '
    const val FOUR_PER_EM_SPACE = ' '

    /**
     * Invisible and not whitespace: ends the text so that a trim() on the receiving side
     * (Kotlin's trim() removes Unicode spaces) cannot take the padding away.
     */
    const val WORD_JOINER = '⁠'

    /** Extra width every text gets, in hair spaces: room for an exact mix. */
    private const val SLACK_HAIR_SPACES = 3
    private const val MAX_EACH = 6

    /**
     * Pads [text] at its end to the width of the same text with the widest digit in
     * every place, plus a little slack. The digits stay as they are; a mix of [spaces]
     * of different widths gets the total within a fraction of the narrowest space. A font
     * whose digits all have one width gets no padding.
     * [measure] gives a string's width in the target font.
     */
    fun pad(
        text: String,
        measure: (String) -> Float,
        spaces: List<Char> = listOf(HAIR_SPACE, SIX_PER_EM_SPACE, FOUR_PER_EM_SPACE),
    ): String {
        if (text.none { it.isDigit() }) return text
        val widths = spaces.distinct().map { it to measure(it.toString()) }.filter { it.second > 0f }
        if (widths.isEmpty()) return text
        val digitWidths = ('0'..'9').associateWith { measure(it.toString()) }
        // A font with digits of one width (Roboto) needs no padding.
        if (digitWidths.values.max() - digitWidths.values.min() < 0.5f) return text
        val widest = digitWidths.maxBy { it.value }.key
        val slack = SLACK_HAIR_SPACES * widths.minOf { it.second }
        val target = measure(text.map { if (it.isDigit()) widest else it }.joinToString("")) + slack
        val mix = bestMix(target - measure(text), widths)
        return if (mix.isEmpty()) text else text + mix + WORD_JOINER
    }

    /** The mix of up to [MAX_EACH] of each space whose width comes closest to [wanted]. */
    private fun bestMix(wanted: Float, spaces: List<Pair<Char, Float>>): String {
        var best = IntArray(spaces.size)
        var bestError = Math.abs(wanted)
        var bestCount = 0
        val counts = IntArray(spaces.size)
        fun search(index: Int) {
            if (index == spaces.size) {
                val width = counts.indices.sumOf { (counts[it] * spaces[it].second).toDouble() }.toFloat()
                val error = Math.abs(wanted - width)
                val count = counts.sum()
                if (error < bestError - 0.01f || (error < bestError + 0.01f && count < bestCount)) {
                    best = counts.copyOf(); bestError = error; bestCount = count
                }
                return
            }
            for (n in 0..MAX_EACH) {
                counts[index] = n
                search(index + 1)
            }
            counts[index] = 0
        }
        search(0)
        return buildString { spaces.forEachIndexed { i, (c, _) -> repeat(best[i]) { append(c) } } }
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
