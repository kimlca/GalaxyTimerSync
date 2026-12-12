package de.timersync.common

import java.util.Locale

/**
 * UI language: German when the app's language is German, English otherwise.
 *
 * The apps build their screens in code, so each text sits next to its translation:
 * `t("Einstellungen", "Settings")`. [Locale.getDefault] follows the system language
 * and, on Android 13+, the per-app language chosen in the system settings.
 * Diagnostic log entries and reports stay German; they are meant for development.
 */
object Lang {
    /** Overrides the detected language; for unit tests only. */
    @Volatile
    var forceGerman: Boolean? = null

    val german: Boolean
        get() = forceGerman ?: (Locale.getDefault().language == "de")

    /** [de] in German, [en] otherwise. */
    fun t(de: String, en: String): String = if (german) de else en
}
