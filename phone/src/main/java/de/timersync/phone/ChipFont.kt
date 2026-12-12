package de.timersync.phone

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * The font the status bar chip text is measured in. Apps get Roboto as Typeface.DEFAULT,
 * whose digits all have the same width, but One UI's status bar draws in Samsung's own
 * system font (SamsungOne), whose digits differ in width. Measured in Roboto the chip
 * text was never padded (1.1.6, 1.1.7), so the chip kept changing width.
 */
internal object ChipFont {
    private const val SIZE = 100f
    private val SAMSUNG_FILE = Regex("samsung ?one", RegexOption.IGNORE_CASE)
    private val FAMILY_NAMES = listOf("sec", "samsungone", "samsung-one", "sec-roboto-light")

    private class Choice(val typeface: Typeface, val source: String)

    private val choice: Choice by lazy { find() }

    val paint: Paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = choice.typeface
            textSize = SIZE
        }
    }

    /**
     * The family "sec" first (One UI 8: OneUISans, measured on the S26 Ultra in 1.1.8): it
     * keeps the system fallback chain for the spaces. A single font file only if no family
     * fits.
     */
    private fun find(): Choice {
        for (name in FAMILY_NAMES) {
            val typeface = runCatching { Typeface.create(name, Typeface.NORMAL) }.getOrNull() ?: continue
            if (typeface != Typeface.DEFAULT && proportionalDigits(typeface)) return Choice(typeface, "family \"$name\"")
        }
        if (Build.VERSION.SDK_INT >= 29) {
            runCatching { samsungSystemFont() }.getOrNull()?.let { return it }
        }
        return Choice(Typeface.DEFAULT, "Typeface.DEFAULT")
    }

    /** Samsung's system font file, regular weight and upright, closest to weight 400. */
    @android.annotation.TargetApi(29)
    private fun samsungSystemFont(): Choice? {
        val font = android.graphics.fonts.SystemFonts.getAvailableFonts()
            .filter { it.file?.name?.let(SAMSUNG_FILE::containsMatchIn) == true }
            .filter { it.style.slant == android.graphics.fonts.FontStyle.FONT_SLANT_UPRIGHT }
            .minByOrNull { kotlin.math.abs(it.style.weight - 400) }
            ?: return null
        val typeface = Typeface.CustomFallbackBuilder(
            android.graphics.fonts.FontFamily.Builder(font).build()
        ).build()
        return Choice(typeface, "file ${font.file?.name} weight ${font.style.weight}")
    }

    private fun proportionalDigits(typeface: Typeface): Boolean {
        val paint = Paint().apply { this.typeface = typeface; textSize = SIZE }
        return ('0'..'9').map { paint.measureText(it.toString()) }.distinct().size > 1
    }

    /** For the notification comparison: the chosen font, its widths, and Samsung's font files. */
    fun report(): JSONObject = JSONObject().apply {
        put("source", choice.source)
        put("sizePx", SIZE.toDouble())
        put("digits", JSONObject().apply {
            ('0'..'9').forEach { put(it.toString(), paint.measureText(it.toString()).toDouble()) }
        })
        put("hairSpace", paint.measureText("\u200A").toDouble())
        put("sixPerEmSpace", paint.measureText("\u2006").toDouble())
        put("fourPerEmSpace", paint.measureText("\u2005").toDouble())
        put("colon", paint.measureText(":").toDouble())
        listOf("00:00", "11:11", "08:47").forEach { clock ->
            val padded = de.timersync.common.FixedWidthText.tabular(clock, paint::measureText)
            put("tabular $clock", JSONObject()
                .put("width", paint.measureText(padded).toDouble())
                .put("codePoints", padded.map { "U+%04X".format(it.code) }.joinToString(" ")))
        }
        if (Build.VERSION.SDK_INT >= 29) {
            put("systemFonts", runCatching {
                JSONArray().apply {
                    android.graphics.fonts.SystemFonts.getAvailableFonts()
                        .mapNotNull { f -> f.file?.name?.let { "$it ${f.style.weight}${if (f.style.slant != 0) " italic" else ""}" } }
                        .filter { Regex("samsung|sec|one", RegexOption.IGNORE_CASE).containsMatchIn(it) }
                        .distinct().sorted().take(40)
                        .forEach { put(it) }
                }
            }.getOrElse { it.toString() })
        }
    }
}
