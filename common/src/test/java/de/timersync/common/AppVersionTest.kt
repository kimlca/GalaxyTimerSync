package de.timersync.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppVersionTest {
    @Test
    fun parsesTagsAndVersionNames() {
        assertEquals(listOf(0, 1, 10), AppVersion.parse("v0.1.10"))
        assertEquals(listOf(1, 2), AppVersion.parse("1.2-beta.1"))
        assertNull(AppVersion.parse(""))
        assertNull(AppVersion.parse("latest"))
        assertNull(AppVersion.parse("1..2"))
    }

    @Test
    fun comparesNumericallyNotLexically() {
        assertEquals(true, AppVersion.isNewer("v0.1.10", "0.1.9"))
        assertEquals(false, AppVersion.isNewer("v0.1.9", "0.1.10"))
        assertEquals(false, AppVersion.isNewer("v0.1.10", "0.1.10"))
        assertEquals(0, AppVersion.compare("1.0", "1.0.0"))
    }

    @Test
    fun unknownWhenUnparseable() {
        assertNull(AppVersion.isNewer("nightly", "0.1.9"))
        assertNull(AppVersion.compare("0.1.9", "unbekannt"))
    }
}
