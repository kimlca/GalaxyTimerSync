package de.timersync.phone

import java.security.MessageDigest
import java.util.Base64

data class DiagnosticReportChunk(
    val index: Int,
    val total: Int,
    val reportSha256: String,
    val chunkSha256: String,
    val payloadBase64: String
)

data class DiagnosticReportTransfer(
    val reportSha256: String,
    val totalBytes: Int,
    val chunks: List<DiagnosticReportChunk>
)

/**
 * Small, independently verifiable pieces for reliable Wear OS MessageClient transfer.
 * The receiver persists and acknowledges each piece before the sender considers it delivered.
 */
object DiagnosticReportChunkCodec {
    const val CHUNK_BYTES = 8 * 1024
    const val MAX_CHUNKS = 32
    const val MAX_REPORT_BYTES = CHUNK_BYTES * MAX_CHUNKS

    fun create(report: ByteArray): DiagnosticReportTransfer {
        require(report.isNotEmpty()) { "Report must not be empty" }
        require(report.size <= MAX_REPORT_BYTES) { "Report exceeds $MAX_REPORT_BYTES bytes" }
        val reportHash = sha256(report)
        val total = (report.size + CHUNK_BYTES - 1) / CHUNK_BYTES
        val chunks = (0 until total).map { index ->
            val start = index * CHUNK_BYTES
            val end = minOf(report.size, start + CHUNK_BYTES)
            val bytes = report.copyOfRange(start, end)
            DiagnosticReportChunk(
                index = index,
                total = total,
                reportSha256 = reportHash,
                chunkSha256 = sha256(bytes),
                payloadBase64 = Base64.getEncoder().withoutPadding().encodeToString(bytes)
            )
        }
        return DiagnosticReportTransfer(reportHash, report.size, chunks)
    }

    fun decodeAndVerifyChunk(payloadBase64: String, expectedSha256: String): ByteArray? {
        val bytes = runCatching { Base64.getDecoder().decode(payloadBase64) }.getOrNull() ?: return null
        return bytes.takeIf { sha256(it).equals(expectedSha256, ignoreCase = true) }
    }

    fun assembleAndVerify(parts: List<ByteArray>, expectedSha256: String): ByteArray? {
        if (parts.isEmpty()) return null
        val size = parts.sumOf { it.size }
        if (size <= 0 || size > MAX_REPORT_BYTES) return null
        val output = ByteArray(size)
        var offset = 0
        parts.forEach { part ->
            if (part.isEmpty() || offset + part.size > output.size) return null
            part.copyInto(output, offset)
            offset += part.size
        }
        if (offset != output.size) return null
        return output.takeIf { sha256(it).equals(expectedSha256, ignoreCase = true) }
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
