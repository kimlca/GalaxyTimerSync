package de.timersync.common

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadProgressTest {
    private val mb = 1_048_576L

    @After
    fun resetLanguage() {
        Lang.forceGerman = null
    }

    @Test
    fun percentWithKnownSize() {
        assertEquals(0, DownloadProgress(0, 4 * mb).percent)
        assertEquals(45, DownloadProgress(45, 100).percent)
        // Rounded down: 100 % only once the last byte has arrived.
        assertEquals(99, DownloadProgress(999, 1000).percent)
        assertEquals(100, DownloadProgress(4 * mb, 4 * mb).percent)
        // Never above 100, even if the server under-reports the size.
        assertEquals(100, DownloadProgress(5 * mb, 4 * mb).percent)
    }

    @Test
    fun noPercentWithoutSize() {
        assertNull(DownloadProgress(mb, null).percent)
        assertNull(DownloadProgress(mb, 0).percent)
    }

    @Test
    fun germanDescription() {
        Lang.forceGerman = true
        assertEquals("45 % · 1,8 von 4,0 MB", DownloadProgress(1_887_437, 4 * mb).describe())
        assertEquals("2,5 MB", DownloadProgress(5 * mb / 2, null).describe())
    }

    @Test
    fun englishDescription() {
        Lang.forceGerman = false
        assertEquals("45 % · 1.8 of 4.0 MB", DownloadProgress(1_887_437, 4 * mb).describe())
        assertEquals("2.5 MB", DownloadProgress(5 * mb / 2, null).describe())
    }
}
