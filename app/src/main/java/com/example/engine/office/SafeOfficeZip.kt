package com.example.engine.office

import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * Decompression limits for untrusted Office Open XML packages (DOCX/XLSX/PPTX
 * are ZIP archives). Every code path that inflates a package entry must go
 * through [BoundedZipBudget] so a crafted "zip bomb" cannot exhaust memory or
 * disk before any size check runs.
 *
 * The defaults are deliberately generous for real documents while still
 * bounding worst-case work on a phone:
 * - a 256 MiB compressed package is far beyond normal Office files;
 * - 10,000 entries covers presentations with thousands of slides/media;
 * - a single materialised (in-memory) part may be 64 MiB, which is an
 *   enormous XML part; larger parts are only ever streamed, never loaded;
 * - total inflated size is capped at 512 MiB (streamed copies go to disk);
 * - the compression-ratio cap only applies above 1 MiB inflated, so small
 *   highly-compressible XML is unaffected, while classic bombs (ratios in
 *   the thousands) are rejected. Legitimate XML/media rarely exceeds ~50:1.
 */
object OfficePackageLimits {
    const val MAX_SOURCE_BYTES: Long = 256L * 1024 * 1024
    const val MAX_ENTRIES: Int = 10_000
    const val MAX_MATERIALIZED_ENTRY_BYTES: Long = 64L * 1024 * 1024
    const val MAX_TOTAL_UNCOMPRESSED_BYTES: Long = 512L * 1024 * 1024
    const val MAX_COMPRESSION_RATIO: Long = 200L
    const val RATIO_CHECK_THRESHOLD_BYTES: Long = 1024L * 1024
    const val MAX_ENTRY_NAME_LENGTH: Int = 1024

    /** Viewer/converter paths retain parsed content in memory, so they use a tighter total. */
    const val MAX_RETAINED_TOTAL_UNCOMPRESSED_BYTES: Long = 256L * 1024 * 1024

    /**
     * Validates and normalises a ZIP entry name. Rejects anything that could
     * escape a package root if it were ever extracted to disk (zip-slip):
     * absolute paths, drive letters, backslash separators and `..` segments.
     * `.` and empty segments are normalised away.
     */
    fun sanitizeEntryName(rawName: String): String {
        require(rawName.isNotEmpty() && rawName.length <= MAX_ENTRY_NAME_LENGTH) {
            "Office package contains an entry with an invalid name length."
        }
        require(!rawName.contains('\u0000') && !rawName.contains('\\')) {
            "Office package entry name contains illegal characters: $rawName"
        }
        require(!rawName.startsWith("/") && !Regex("^[A-Za-z]:").containsMatchIn(rawName)) {
            "Office package entry name is an absolute path: $rawName"
        }
        val segments = rawName.split('/').filter { it.isNotEmpty() && it != "." }
        require(segments.isNotEmpty() && segments.none { it == ".." }) {
            "Office package entry name escapes the package root: $rawName"
        }
        // Preserve a trailing slash so directory entries stay recognisable.
        return segments.joinToString("/") + if (rawName.endsWith("/")) "/" else ""
    }

    /**
     * Power-of-two sample size for [android.graphics.BitmapFactory] so a
     * decoded image fits [maxDimension] on each side and [maxPixels] overall.
     * Callers must bounds-decode first (`inJustDecodeBounds`) and pass the
     * real dimensions here instead of decoding at full resolution.
     */
    fun calculateSampleSize(width: Int, height: Int, maxDimension: Int, maxPixels: Long): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (width / sample > maxDimension || height / sample > maxDimension ||
            (width / sample).toLong() * (height / sample) > maxPixels
        ) {
            sample *= 2
        }
        return sample
    }
}

/** Thrown when a package exceeds a decompression limit. */
class ZipLimitException(message: String) : IllegalArgumentException(message)

/** Injectable limits so tests can exercise enforcement with small fixtures. */
data class ZipLimits(
    val maxEntries: Int = OfficePackageLimits.MAX_ENTRIES,
    val maxMaterializedEntryBytes: Long = OfficePackageLimits.MAX_MATERIALIZED_ENTRY_BYTES,
    val maxTotalUncompressedBytes: Long = OfficePackageLimits.MAX_TOTAL_UNCOMPRESSED_BYTES,
    val maxCompressionRatio: Long = OfficePackageLimits.MAX_COMPRESSION_RATIO,
    val ratioCheckThresholdBytes: Long = OfficePackageLimits.RATIO_CHECK_THRESHOLD_BYTES
)

/** Counts compressed bytes actually consumed from the underlying stream. */
class CountingInputStream(input: InputStream) : FilterInputStream(input) {
    var bytesRead: Long = 0L
        private set

    override fun read(): Int {
        val value = super.read()
        if (value >= 0) bytesRead++
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count > 0) bytesRead += count
        return count
    }
}

/**
 * Tracks entry count and inflated bytes across one package and enforces
 * [limits] while streaming. [compressedBytesProvider] reports compressed
 * bytes consumed so far (or the total compressed size when known up front,
 * e.g. from a [java.util.zip.ZipFile] on disk) for the ratio check.
 */
class BoundedZipBudget(
    private val limits: ZipLimits = ZipLimits(),
    private val compressedBytesProvider: () -> Long = { Long.MAX_VALUE }
) {
    var entryCount: Int = 0
        private set
    var totalUncompressedBytes: Long = 0L
        private set

    private val seenNames = mutableSetOf<String>()

    /**
     * Registers the next entry, returning its sanitised name. Rejects unsafe
     * names, duplicates (a valid Office package never repeats a part) and
     * entry-count overflow before any inflation happens.
     */
    fun beginEntry(rawName: String): String {
        val name = OfficePackageLimits.sanitizeEntryName(rawName)
        entryCount++
        if (entryCount > limits.maxEntries) {
            throw ZipLimitException(
                "Office package has more than ${limits.maxEntries} entries; refusing to open it."
            )
        }
        if (!seenNames.add(name)) {
            throw ZipLimitException("Office package contains a duplicate entry: $name")
        }
        return name
    }

    /**
     * Pre-flight check using sizes declared in the ZIP central directory.
     * Declared sizes can lie, so streaming checks still run; this only fails
     * fast before decompressing anything.
     */
    fun checkDeclaredEntry(name: String, declaredSize: Long, compressedSize: Long, materialize: Boolean) {
        if (declaredSize < 0) return
        if (materialize && declaredSize > limits.maxMaterializedEntryBytes) {
            throw ZipLimitException(
                "Office package part $name is ${declaredSize / (1024 * 1024)} MiB, over the " +
                    "${limits.maxMaterializedEntryBytes / (1024 * 1024)} MiB per-part limit."
            )
        }
        if (declaredSize > limits.maxTotalUncompressedBytes) {
            throw ZipLimitException("Office package part $name exceeds the total size limit.")
        }
        checkRatio(name, declaredSize, compressedSize)
    }

    private fun account(name: String, entryBytesSoFar: Long, chunk: Int, compressedSize: Long) {
        totalUncompressedBytes += chunk
        if (totalUncompressedBytes > limits.maxTotalUncompressedBytes) {
            throw ZipLimitException(
                "Office package expands beyond ${limits.maxTotalUncompressedBytes / (1024 * 1024)} MiB; " +
                    "refusing to decompress further (possible zip bomb)."
            )
        }
        // Per-entry ratio when the compressed size is known exactly
        // (ZipFile); otherwise the package-wide ratio against compressed
        // bytes consumed so far, which bounds the same attack.
        if (compressedSize > 0) {
            checkRatio(name, entryBytesSoFar, compressedSize)
        } else {
            val compressed = compressedBytesProvider()
            if (compressed in 1 until Long.MAX_VALUE) {
                checkRatio(name, totalUncompressedBytes, compressed)
            }
        }
    }

    private fun checkRatio(name: String, uncompressed: Long, compressed: Long) {
        if (compressed <= 0 || uncompressed <= limits.ratioCheckThresholdBytes) return
        if (uncompressed > compressed * limits.maxCompressionRatio + limits.ratioCheckThresholdBytes) {
            throw ZipLimitException(
                "Office package part $name has an unsafe compression ratio " +
                    "(${uncompressed / compressed}:1); refusing to decompress it (possible zip bomb)."
            )
        }
    }

    /**
     * Streams one entry fully into memory with per-entry, total and ratio
     * caps enforced as bytes arrive (never `readBytes()` on trust).
     */
    fun readEntryBytes(
        input: InputStream,
        name: String,
        compressedSize: Long = -1L,
        maxEntryBytes: Long = limits.maxMaterializedEntryBytes
    ): ByteArray {
        val output = ByteArrayOutputStream()
        copyEntry(input, output, name, compressedSize, maxEntryBytes)
        return output.toByteArray()
    }

    /** Streams one entry to [output] without materialising it. */
    fun copyEntry(
        input: InputStream,
        output: OutputStream,
        name: String,
        compressedSize: Long = -1L,
        maxEntryBytes: Long = limits.maxTotalUncompressedBytes
    ): Long {
        val buffer = ByteArray(64 * 1024)
        var entryBytes = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            if (count == 0) continue
            entryBytes += count
            if (entryBytes > maxEntryBytes) {
                throw ZipLimitException(
                    "Office package part $name exceeds the ${maxEntryBytes / (1024 * 1024)} MiB limit."
                )
            }
            account(name, entryBytes, count, compressedSize)
            output.write(buffer, 0, count)
        }
        return entryBytes
    }

    /** Drains an entry we do not need, still counting it against the budget. */
    fun skipEntry(input: InputStream, name: String, compressedSize: Long = -1L): Long {
        val sink = object : OutputStream() {
            override fun write(b: Int) {}
            override fun write(b: ByteArray, offset: Int, length: Int) {}
        }
        return copyEntry(input, sink, name, compressedSize)
    }
}

/**
 * Bounded stream copy for copying an untrusted source file (compressed
 * package or PDF) into the cache. Throws [ZipLimitException] past
 * [maxBytes] instead of filling the disk.
 */
fun copyBounded(input: InputStream, output: OutputStream, maxBytes: Long, label: String): Long {
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val count = input.read(buffer)
        if (count < 0) break
        if (count == 0) continue
        total += count
        if (total > maxBytes) {
            throw ZipLimitException(
                "$label exceeds the ${maxBytes / (1024 * 1024)} MiB size limit."
            )
        }
        output.write(buffer, 0, count)
    }
    return total
}
