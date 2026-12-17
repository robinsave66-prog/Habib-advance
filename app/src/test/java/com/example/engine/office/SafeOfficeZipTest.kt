package com.example.engine.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** H9: decompression limits for untrusted Office packages. */
class SafeOfficeZipTest {

    private fun zipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    /** Reads a package exactly the way the viewer/converter paths do. */
    private fun readAll(bytes: ByteArray, limits: ZipLimits = ZipLimits()): List<String> {
        val counting = CountingInputStream(ByteArrayInputStream(bytes))
        val budget = BoundedZipBudget(limits, compressedBytesProvider = { counting.bytesRead })
        val names = mutableListOf<String>()
        ZipInputStream(counting).use { zip ->
            var entry = zip.nextEntry
            while (entry != null) {
                val safeName = budget.beginEntry(entry.name)
                if (!entry.isDirectory) budget.readEntryBytes(zip, safeName)
                names += safeName
                zip.closeEntry()
                entry = zip.nextEntry
            }
        }
        return names
    }

    private fun assertZipLimit(block: () -> Unit) {
        try {
            block()
            fail("Expected ZipLimitException")
        } catch (expected: ZipLimitException) {
            assertTrue(expected.message.orEmpty().isNotBlank())
        }
    }

    @Test
    fun sanitizeRejectsZipSlipAndAbsoluteNames() {
        listOf(
            "../evil.xml",
            "word/../../evil.xml",
            "/etc/passwd",
            "C:/evil.xml",
            "word\\..\\evil.xml",
            "..",
            ""
        ).forEach { name ->
            try {
                OfficePackageLimits.sanitizeEntryName(name)
                fail("Expected rejection of entry name: $name")
            } catch (expected: IllegalArgumentException) {
                // expected
            }
        }
        assertEquals(
            "word/document.xml",
            OfficePackageLimits.sanitizeEntryName("./word//document.xml")
        )
        assertEquals("word/media/", OfficePackageLimits.sanitizeEntryName("word/media/"))
    }

    @Test
    fun entryCountLimitIsEnforced() {
        val bytes = zipBytes((1..3).map { "word/part$it.xml" to "<x/>".toByteArray() })
        assertZipLimit { readAll(bytes, ZipLimits(maxEntries = 2)) }
        assertEquals(3, readAll(bytes, ZipLimits(maxEntries = 3)).size)
    }

    @Test
    fun duplicateEntriesAreRejected() {
        // ZipOutputStream refuses to write duplicates, so exercise the
        // budget directly (a crafted archive can still contain them).
        val budget = BoundedZipBudget()
        budget.beginEntry("word/document.xml")
        assertZipLimit { budget.beginEntry("word/document.xml") }
    }

    @Test
    fun perEntryLimitIsEnforcedWhileStreaming() {
        val bytes = zipBytes(listOf("word/document.xml" to ByteArray(100_000) { 'a'.code.toByte() }))
        assertZipLimit {
            readAll(bytes, ZipLimits(maxMaterializedEntryBytes = 10_000))
        }
    }

    @Test
    fun totalUncompressedLimitIsEnforcedAcrossEntries() {
        val chunk = ByteArray(8_000) { 'a'.code.toByte() }
        val bytes = zipBytes(listOf("word/a.xml" to chunk, "word/b.xml" to chunk))
        assertZipLimit {
            readAll(
                bytes,
                ZipLimits(maxMaterializedEntryBytes = 100_000, maxTotalUncompressedBytes = 10_000)
            )
        }
    }

    @Test
    fun compressionRatioBombIsRejected() {
        // 3 MiB of zeros deflates to a few KiB: ratio far beyond the cap.
        val bytes = zipBytes(listOf("word/media/bomb.bin" to ByteArray(3 * 1024 * 1024)))
        assertTrue("fixture must actually be highly compressible", bytes.size < 64 * 1024)
        assertZipLimit { readAll(bytes) }
    }

    @Test
    fun declaredSizePreflightRejectsOversizedParts() {
        val budget = BoundedZipBudget()
        assertZipLimit {
            budget.checkDeclaredEntry(
                "word/document.xml",
                declaredSize = OfficePackageLimits.MAX_MATERIALIZED_ENTRY_BYTES + 1,
                compressedSize = 1024,
                materialize = true
            )
        }
        // Streamed (non-materialised) parts may be larger than the in-memory cap.
        budget.checkDeclaredEntry(
            "word/media/video.mp4",
            declaredSize = OfficePackageLimits.MAX_MATERIALIZED_ENTRY_BYTES + 1,
            compressedSize = OfficePackageLimits.MAX_MATERIALIZED_ENTRY_BYTES + 1,
            materialize = false
        )
    }

    @Test
    fun boundedCopyStopsAtLimit() {
        val output = ByteArrayOutputStream()
        assertZipLimit {
            copyBounded(ByteArrayInputStream(ByteArray(50_000)), output, 10_000, "Test file")
        }
        assertTrue(output.size() <= 10_000)
    }

    @Test
    fun sampleSizeFitsDimensionAndPixelCaps() {
        assertEquals(1, OfficePackageLimits.calculateSampleSize(100, 100, 2048, 4_000_000))
        // 8000x6000 -> sample 4 gives 2000x1500 (3M px), inside both caps.
        assertEquals(4, OfficePackageLimits.calculateSampleSize(8000, 6000, 2048, 4_000_000))
        // Very wide panorama is bounded by dimension.
        assertEquals(8, OfficePackageLimits.calculateSampleSize(10_000, 100, 2048, 4_000_000))
        assertEquals(1, OfficePackageLimits.calculateSampleSize(0, 0, 2048, 4_000_000))
    }
}
