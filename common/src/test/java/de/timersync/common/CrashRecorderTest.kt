package de.timersync.common

import org.junit.Assert.assertTrue
import org.junit.Test

class CrashRecorderTest {
    @Test
    fun describesTheChainShortly() {
        val error = IllegalStateException("outer", IllegalArgumentException("inner"))
        val text = CrashRecorder.describe(error)
        assertTrue(text, text.startsWith("java.lang.IllegalStateException: outer @ "))
        assertTrue(text, "caused by java.lang.IllegalArgumentException: inner" in text)
        assertTrue(text.length <= 1500)
    }
}
