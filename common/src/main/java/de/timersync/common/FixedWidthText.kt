package de.timersync.common

/**
 * Keeps a ticking clock text ("12:41") at one width. The status bar font has
 * proportional digits, so "11:11" is narrower than "08:08" and everything to the
 * right of the text jumps every second.
 */
object FixedWidthText {
    /** Hair space: the narrowest space, for fine padding. */
    const val HAIR_SPACE = '\u200A'

    /** Six-per-em and four-per-em spaces: other widths, to fine-tune the total width. */
    const val SIX_PER_EM_SPACE = '\u2006'
    const val FOUR_PER_EM_SPACE = '\u2005'

    /** Extra width every text gets, in hair spaces: room for the fine correction. */
    private const val SLACK_SPACES = 3
    private const val MAX_FINE_EACH = 4

    /**
     * Gives every digit of [text] the width of the widest digit, like tabular figures:
     * each narrower digit gets hair spaces on both sides. The padding sits inside the
     * text, next to each digit. [measure] gives a string's width in the target font.
     *
     * A hair space is about a tenth of an em, coarser than the difference between two
     * digits, so the per-digit padding alone is off by up to half a hair space. A small
     * mix of [fineSpaces] of other widths before the colon then brings every text to the
     * same total width (widest digits plus [SLACK_SPACES] hair spaces) within a fraction
     * of that.
     */
    fun tabular(
        text: String,
        measure: (String) -> Float,
        space: Char = HAIR_SPACE,
        fineSpaces: List<Char> = listOf(HAIR_SPACE, SIX_PER_EM_SPACE, FOUR_PER_EM_SPACE),
    ): String {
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
        val padded = out.toString()

        val fine = fineSpaces.distinct().map { it to measure(it.toString()) }.filter { it.second > 0f }
        if (fine.isEmpty()) return padded
        val target = measure(text.map { if (it.isDigit()) digitWidths.maxBy { e -> e.value }.key else it }
            .joinToString("")) + SLACK_SPACES * spaceWidth
        val correction = bestMix(target - measure(padded), fine)
        if (correction.isEmpty()) return padded
        val at = padded.indexOf(':').takeIf { it >= 0 } ?: (padded.length / 2)
        return padded.substring(0, at) + correction + padded.substring(at)
    }

    /** The mix of up to [MAX_FINE_EACH] of each space whose width comes closest to [wanted]. */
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
            for (n in 0..MAX_FINE_EACH) {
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
