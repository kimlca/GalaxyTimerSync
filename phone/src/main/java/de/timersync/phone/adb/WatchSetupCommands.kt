package de.timersync.phone.adb

import de.timersync.common.Lang.t

/** Runs a shell command on the connected device and returns its output. */
internal fun interface AdbShell {
    fun shell(command: String): String
}

/**
 * The ADB commands that set up the watch app, the same ones the manual
 * instructions in docs/SETUP.md list for a computer.
 */
internal object WatchSetupCommands {
    const val PACKAGE = "de.timersync.phone"
    const val LISTENER = "$PACKAGE/de.timersync.wear.TimerNotificationListener"
    const val ACCESSIBILITY = "$PACKAGE/de.timersync.wear.SamsungTimerAccessibilityService"

    class Result(val ok: Boolean, val detail: String? = null)

    class Step(val title: String, private val action: (AdbShell) -> Result) {
        fun run(shell: AdbShell): Result = runCatching { action(shell) }
            .getOrElse { Result(false, it.message ?: it.javaClass.simpleName) }
    }

    /** versionName of the installed watch app, or `null` if it is not installed. */
    fun installedVersion(shell: AdbShell): String? = parseVersionName(shell.shell("dumpsys package $PACKAGE"))

    internal fun parseVersionName(dumpsys: String): String? =
        dumpsys.lineSequence().map { it.trim() }
            .firstOrNull { it.startsWith("versionName=") }
            ?.substringAfter('=')?.trim()?.takeIf { it.isNotEmpty() }

    fun permissionSteps(): List<Step> = listOf(
        Step(t("Benachrichtigungszugriff", "Notification access")) { adb ->
            silent(adb.shell("cmd notification allow_listener $LISTENER"))
        },
        Step(t("Bedienungshilfe „Timer-Bedienung“", "Accessibility service \"Timer control\"")) { adb ->
            val current = adb.shell("settings get secure enabled_accessibility_services").trim()
            val updated = withService(current, ACCESSIBILITY)
            if (updated != current) {
                val answer = silent(adb.shell("settings put secure enabled_accessibility_services '$updated'"))
                if (!answer.ok) return@Step answer
            }
            silent(adb.shell("settings put secure accessibility_enabled 1"))
        },
        Step(t("Akku nicht eingeschränkt", "Battery unrestricted")) { adb ->
            val answer = adb.shell("dumpsys deviceidle whitelist +$PACKAGE").trim()
            Result(answer.isEmpty() || answer.startsWith("Added") || answer.contains(PACKAGE), answer.ifEmpty { null })
        },
        // Lets a command from the phone turn the watch screen on (ScreenWaker); older
        // watches do not know this operation and do not need it.
        Step(t("Bildschirm für Handy-Befehle einschalten", "Turn the screen on for phone commands")) { adb ->
            val answer = adb.shell("appops set $PACKAGE TURN_SCREEN_ON allow").trim()
            if (answer.contains("Unknown operation", ignoreCase = true)) Result(true, answer.lineSequence().first())
            else silent(answer)
        },
    )

    /** Adds [component] to the colon-separated list of enabled accessibility services, keeping the others. */
    internal fun withService(current: String, component: String): String {
        val services = current.split(':').map { it.trim() }
            .filter { it.isNotEmpty() && it != "null" }
        return if (component in services) services.joinToString(":") else (services + component).joinToString(":")
    }

    /** These commands print nothing on success. */
    private fun silent(output: String): Result {
        val text = output.trim()
        return if (text.isEmpty()) Result(true) else Result(false, text.lineSequence().first())
    }
}
