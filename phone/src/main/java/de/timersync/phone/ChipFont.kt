package de.timersync.phone

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * The font the status bar chip text is measured in, chosen like One UI's status bar does:
 * - With a font style of the user's own (Samsung settings → Font style) every app, the
 *   status bar included, draws in it; the app's Typeface.DEFAULT is then that font.
 * - With the default style apps get Roboto, but the status bar draws in Samsung's system
 *   font, the family "sec" (One UI 8: OneUISans, whose digits differ in width).
 * - Elsewhere (no "sec" family) Typeface.DEFAULT.
 * Measured in Roboto alone (1.1.6, 1.1.7) the chip text was never padded. Chosen anew on
 * every use, so a change of the font style applies without restarting the app.
 */
internal object ChipFont {
    private const val SIZE = 100f
    private val SAMSUNG_FAMILIES = listOf("sec", "samsungone", "samsung-one")
    /** Roboto's digits are all 1150/2048 em wide. */
    private const val ROBOTO_DIGIT = 1150f / 2048f * SIZE

    /** Diagnostics override: 0 = automatic, 1 = Samsung font, 2 = the app's default font. */
    const val AUTO = 0
    const val SAMSUNG = 1
    const val APP_DEFAULT = 2

    private class Choice(val typeface: Typeface, val source: String)

    private val measuring = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = SIZE }

    /** A paint in the font the status bar chip draws in, as far as it can be told. */
    @Synchronized
    fun paint(mode: Int = AUTO): Paint {
        val choice = choose(mode)
        if (measuring.typeface !== choice.typeface) measuring.typeface = choice.typeface
        return measuring
    }

    private fun choose(mode: Int): Choice {
        val samsung = samsungFamily()
        return when {
            mode == APP_DEFAULT -> Choice(Typeface.DEFAULT, "Typeface.DEFAULT (forced)")
            mode == SAMSUNG && samsung != null -> Choice(samsung.first, "family \"${samsung.second}\" (forced)")
            !isStockRoboto(Typeface.DEFAULT) -> Choice(Typeface.DEFAULT, "Typeface.DEFAULT (own font style)")
            samsung != null -> Choice(samsung.first, "family \"${samsung.second}\"")
            else -> Choice(Typeface.DEFAULT, "Typeface.DEFAULT")
        }
    }

    /** Samsung's system font family, if the system has one. */
    private fun samsungFamily(): Pair<Typeface, String>? {
        for (name in SAMSUNG_FAMILIES) {
            val typeface = runCatching { Typeface.create(name, Typeface.NORMAL) }.getOrNull() ?: continue
            // An unknown family name gives Typeface.DEFAULT itself.
            if (typeface !== Typeface.DEFAULT && typeface != Typeface.DEFAULT) return typeface to name
        }
        return null
    }

    /** Whether [typeface] looks like stock Roboto: every digit the same, Roboto's width. */
    private fun isStockRoboto(typeface: Typeface): Boolean {
        val widths = digitWidths(typeface)
        return widths.max() - widths.min() < 0.5f && kotlin.math.abs(widths.first() - ROBOTO_DIGIT) < 1.5f
    }

    private fun digitWidths(typeface: Typeface): List<Float> {
        val paint = Paint().apply { this.typeface = typeface; textSize = SIZE }
        return ('0'..'9').map { paint.measureText(it.toString()) }
    }


    /** For the notification comparison: the chosen font, its widths, and Samsung's font files. */
    fun report(mode: Int = AUTO): JSONObject = JSONObject().apply {
        val paint = paint(mode)
        put("source", choose(mode).source)
        put("appDefaultIsRoboto", isStockRoboto(Typeface.DEFAULT))
        put("samsungFamily", samsungFamily()?.second ?: JSONObject.NULL)
        put("sizePx", SIZE.toDouble())
        put("digits", JSONObject().apply {
            ('0'..'9').forEach { put(it.toString(), paint.measureText(it.toString()).toDouble()) }
        })
        put("hairSpace", paint.measureText("\u200A").toDouble())
        put("sixPerEmSpace", paint.measureText("\u2006").toDouble())
        put("fourPerEmSpace", paint.measureText("\u2005").toDouble())
        put("colon", paint.measureText(":").toDouble())
        listOf("00:00", "11:11", "08:47").forEach { clock ->
            val padded = de.timersync.common.FixedWidthText.pad(clock, paint::measureText)
            put("padded $clock", JSONObject()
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
