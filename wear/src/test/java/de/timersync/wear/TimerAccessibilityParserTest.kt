package de.timersync.wear

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.charset.StandardCharsets

class TimerAccessibilityParserTest {
    @Test
    fun parsesGermanSamsungCountdownDescription() {
        assertEquals(
            24L * 60_000L + 47L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("24 Minute 47 Sekunde")
        )
    }

    @Test
    fun parsesGermanHoursMinutesAndSeconds() {
        assertEquals(
            1L * 3_600_000L + 2L * 60_000L + 3L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("1 Stunde 2 Minuten 3 Sekunden")
        )
    }

    @Test
    fun parsesEnglishCountdownDescription() {
        assertEquals(
            5L * 60_000L + 9L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("5 minutes 9 seconds")
        )
    }

    @Test
    fun zeroIsAValidFinishedCountdown() {
        assertEquals(0L, TimerAccessibilityParser.parseRemainingDurationMs("0 Minuten 0 Sekunden"))
    }

    @Test
    fun fallsBackToSamsungSeparateDigitViews() {
        val parts = mapOf(
            "timer_minute_prefix" to "2",
            "timer_minute_postfix" to "4",
            "timer_second_prefix" to "4",
            "timer_second_postfix" to "7"
        )
        assertEquals(24L * 60_000L + 47L * 1_000L,
            TimerAccessibilityParser.parseRemainingDurationMs("", parts))
    }

    @Test
    fun returnsUnavailableWhenNoTimeCanBeRead() {
        assertEquals(-1L, TimerAccessibilityParser.parseRemainingDurationMs("Timer läuft"))
    }

    @Test
    fun detectsRunningStateFromPauseButton() {
        assertEquals(true, TimerAccessibilityParser.parseRunningState(
            listOf("com.samsung.android.watch.timer:id/pause_btn", "cancel_btn")
        ))
    }

    @Test
    fun detectsPausedStateFromResumeButton() {
        assertEquals(false, TimerAccessibilityParser.parseRunningState(
            listOf("com.samsung.android.watch.timer:id/resume_btn", "cancel_btn")
        ))
    }

    @Test
    fun returnsUnknownWhenRunningControlsAreAmbiguousOrMissing() {
        assertNull(TimerAccessibilityParser.parseRunningState(emptyList()))
        assertNull(TimerAccessibilityParser.parseRunningState(listOf("pause_btn", "resume_btn")))
    }
}

class DiagnosticReportChunkCodecTest {
    @Test
    fun splitsAndReassemblesUtf8WithoutLoss() {
        val source = ("Timer-Diagnose 🕒 äöü / ").repeat(3_000)
            .toByteArray(StandardCharsets.UTF_8)
        val transfer = DiagnosticReportChunkCodec.create(source)
        assertNotNull(transfer.chunks)
        val decoded = transfer.chunks.map { chunk ->
            DiagnosticReportChunkCodec.decodeAndVerifyChunk(
                chunk.payloadBase64, chunk.chunkSha256
            )!!
        }
        val rebuilt = DiagnosticReportChunkCodec.assembleAndVerify(decoded, transfer.reportSha256)
        assertNotNull(rebuilt)
        assertEquals(source.toList(), rebuilt!!.toList())
    }

    @Test
    fun rejectsCorruptedChunk() {
        val transfer = DiagnosticReportChunkCodec.create("small report".toByteArray())
        val chunk = transfer.chunks.single()
        assertNull(
            DiagnosticReportChunkCodec.decodeAndVerifyChunk(
                chunk.payloadBase64, "00".repeat(32)
            )
        )
    }

    @Test
    fun rejectsReportWithWrongFinalChecksum() {
        val transfer = DiagnosticReportChunkCodec.create("small report".toByteArray())
        val decoded = transfer.chunks.map {
            DiagnosticReportChunkCodec.decodeAndVerifyChunk(it.payloadBase64, it.chunkSha256)!!
        }
        assertNull(DiagnosticReportChunkCodec.assembleAndVerify(decoded, "ff".repeat(32)))
    }

    @Test
    fun enforcesMaximumReportSize() {
        val tooLarge = ByteArray(DiagnosticReportChunkCodec.MAX_REPORT_BYTES + 1)
        val error = runCatching { DiagnosticReportChunkCodec.create(tooLarge) }.exceptionOrNull()
        assertNotNull(error)
    }
}
