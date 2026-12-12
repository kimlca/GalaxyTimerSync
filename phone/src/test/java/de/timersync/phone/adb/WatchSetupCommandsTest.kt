package de.timersync.phone.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchSetupCommandsTest {
    @Test
    fun readsTheVersionNameFromDumpsys() {
        val dumpsys = """
            Packages:
              Package [de.timersync.phone] (1234abc):
                versionCode=14 minSdk=30 targetSdk=35
                versionName=0.1.13
        """.trimIndent()
        assertEquals("0.1.13", WatchSetupCommands.parseVersionName(dumpsys))
        assertNull(WatchSetupCommands.parseVersionName("Unable to find package: de.timersync.phone"))
    }

    @Test
    fun addsTheAccessibilityServiceAndKeepsOthers() {
        val ours = WatchSetupCommands.ACCESSIBILITY
        assertEquals(ours, WatchSetupCommands.withService("null", ours))
        assertEquals(ours, WatchSetupCommands.withService("", ours))
        assertEquals("a/.A:$ours", WatchSetupCommands.withService("a/.A", ours))
        assertEquals("a/.A:$ours", WatchSetupCommands.withService("a/.A:$ours", ours))
    }

    @Test
    fun permissionStepsRunTheDocumentedCommands() {
        val commands = ArrayList<String>()
        val shell = AdbShell { command ->
            commands += command
            when {
                command.startsWith("settings get") -> "com.other/.Service\n"
                command.startsWith("dumpsys deviceidle") -> "Added: de.timersync.phone\n"
                else -> ""
            }
        }
        val results = WatchSetupCommands.permissionSteps().map { it.run(shell) }
        assertTrue(results.all { it.ok })
        assertEquals(
            listOf(
                "cmd notification allow_listener de.timersync.phone/de.timersync.wear.TimerNotificationListener",
                "settings get secure enabled_accessibility_services",
                "settings put secure enabled_accessibility_services " +
                    "'com.other/.Service:de.timersync.phone/de.timersync.wear.SamsungTimerAccessibilityService'",
                "settings put secure accessibility_enabled 1",
                "dumpsys deviceidle whitelist +de.timersync.phone",
                "appops set de.timersync.phone TURN_SCREEN_ON allow",
            ),
            commands
        )
    }

    @Test
    fun aStepFailsWhenTheCommandPrintsAnError() {
        val shell = AdbShell { "Error: component not found" }
        val result = WatchSetupCommands.permissionSteps().first().run(shell)
        assertFalse(result.ok)
        assertEquals("Error: component not found", result.detail)
    }

    @Test
    fun screenStepIsFineOnWatchesWithoutTheOperation() {
        val shell = AdbShell { "Error: Unknown operation string: TURN_SCREEN_ON\n" }
        assertTrue(WatchSetupCommands.permissionSteps().last().run(shell).ok)
    }
}
