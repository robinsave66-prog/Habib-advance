package com.example.engine.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import com.example.engine.ocr.OcrLanguage
import com.example.engine.ocr.OfflineTesseractOcrEngine
import com.example.engine.office.OfficePackageLimits
import com.example.engine.office.copyBounded
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.max

data class DetectedPdfWord(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val bounds: RectF, // PDF points, top-left origin
    val pageIndex: Int,
    val fontSizePt: Float = 14f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val textColor: Long = 0xFF000000,
    /** True when this word was recognized from page pixels rather than stored PDF text. */
    val isOcr: Boolean = false
)

data class DetectedPdfLine(
    val id: String = UUID.randomUUID().toString(),
    val text: String,
    val bounds: RectF,
    val words: List<DetectedPdfWord>
)

/**
 * A paragraph / line-block of detected words: consecutive visual lines that
 * belong together (similar font size, normal line spacing, shared column),
 * so a tap can open the whole block for Word-like editing and the edited
 * text can reflow inside the block instead of being squeezed into one word.
 * Formatting is the block's dominant formatting (median size, majority
 * bold/italic); mixed-format runs inside the block keep their own formatting
 * on the native path because the engine splices the edit into the original
 * paragraph runs.
 */
data class DetectedPdfParagraph(
    val words: List<DetectedPdfWord>,
    val bounds: RectF,
    val text: String,
    val lineCount: Int,
    val fontSizePt: Float,
    val isBold: Boolean,
    val isItalic: Boolean,
    val textColor: Long,
    val isOcr: Boolean
)

/**
 * Extraction outcome that distinguishes "page genuinely has no text" from
 * "the PDF/OCR engine failed", so callers can surface an error instead of
 * silently showing an empty, unselectable page.
 */
data class PdfTextExtractionResult(
    val words: List<DetectedPdfWord>,
    /** Non-null when native PDF text could not be read (corrupt/oversized/unopenable). */
    val nativeParseError: String? = null,
    /** Non-null when OCR was attempted and failed. */
    val ocrError: String? = null
)

object PdfTextExtractionEngine {
    /**
     * Native text at or above both thresholds is treated as a complete text
     * layer and OCR is skipped: running Tesseract on every rendered page of
     * a born-digital document is slow, battery-heavy, and only adds duplicate
     * detections. Pages below the threshold (scanned, or a native header over
     * a scanned body) still get OCR merged in.
     */
    internal const val MIN_NATIVE_WORDS_TO_SKIP_OCR = 25
    internal const val MIN_NATIVE_CHARS_TO_SKIP_OCR = 150

    internal fun nativeTextIsSufficient(words: List<DetectedPdfWord>): Boolean =
        words.size >= MIN_NATIVE_WORDS_TO_SKIP_OCR &&
            words.sumOf { it.text.count { ch -> !ch.isWhitespace() } } >= MIN_NATIVE_CHARS_TO_SKIP_OCR

    /**
     * Extract actual native PDF glyph positions first. For scanned pages, fall back
     * to offline Tesseract Bengali and English OCR. Never return fabricated sample words.
     */
    suspend fun extractWordsFromPage(
        context: Context,
        pageBitmap: Bitmap?,
        pageIndex: Int,
        pageWidthPt: Int,
        pageHeightPt: Int,
        sourceUri: Uri?
    ): List<DetectedPdfWord> = extractWordsFromPageDetailed(
        context, pageBitmap, pageIndex, pageWidthPt, pageHeightPt, sourceUri
    ).words

    /** Same extraction as [extractWordsFromPage], with parse/OCR errors surfaced. */
    suspend fun extractWordsFromPageDetailed(
        context: Context,
        pageBitmap: Bitmap?,
        pageIndex: Int,
        pageWidthPt: Int,
        pageHeightPt: Int,
        sourceUri: Uri?
    ): PdfTextExtractionResult = withContext(Dispatchers.IO) {
        require(pageIndex >= 0) { "Page index cannot be negative." }
        require(pageWidthPt > 0 && pageHeightPt > 0) { "Page dimensions must be positive." }

        val native = if (sourceUri != null) {
            extractNativePdfWords(context, sourceUri, pageIndex)
        } else {
            PdfTextExtractionResult(emptyList())
        }
        val nativeWords = native.words
        if (pageBitmap == null || pageBitmap.isRecycled || nativeTextIsSufficient(nativeWords)) {
            return@withContext native
        }
        currentCoroutineContext().ensureActive()

        try {
            OfflineTesseractOcrEngine.openSession(context, OcrLanguage.BENGALI_AND_ENGLISH).use { session ->
                val scaleX = pageWidthPt.toFloat() / pageBitmap.width.toFloat()
                val scaleY = pageHeightPt.toFloat() / pageBitmap.height.toFloat()
                val ocrWords = session.recognizeWords(pageBitmap).map { word ->
                    val left = word.bounds.left * scaleX
                    val top = word.bounds.top * scaleY
                    val right = word.bounds.right * scaleX
                    val bottom = word.bounds.bottom * scaleY
                    DetectedPdfWord(
                        text = word.text,
                        bounds = RectF(left, top, right, bottom),
                        pageIndex = pageIndex,
                        fontSizePt = ((bottom - top) * 0.85f).coerceIn(1f, 200f),
                        isOcr = true
                    )
                }
                PdfTextExtractionResult(
                    words = mergeNativeAndOcrWords(nativeWords, ocrWords),
                    nativeParseError = native.nativeParseError
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            // Keep whatever native text exists, but do not pretend OCR ran.
            PdfTextExtractionResult(
                words = nativeWords,
                nativeParseError = native.nativeParseError,
                ocrError = error.message ?: "OCR failed on this page."
            )
        } catch (error: LinkageError) {
            // Tesseract JNI unavailable (e.g. Robolectric host JVM):
            // UnsatisfiedLinkError is an Error, not an Exception, and must
            // surface as an OCR failure instead of crashing extraction.
            PdfTextExtractionResult(
                words = nativeWords,
                nativeParseError = native.nativeParseError,
                ocrError = error.message ?: "OCR engine unavailable on this device."
            )
        }
    }

    /** Merge OCR detections on mixed pages while suppressing OCR duplicates of native glyphs. */
    internal fun mergeNativeAndOcrWords(
        nativeWords: List<DetectedPdfWord>,
        ocrWords: List<DetectedPdfWord>
    ): List<DetectedPdfWord> {
        val uniqueOcr = ocrWords.filter { candidate ->
            nativeWords.none { native ->
                val intersection = RectF(native.bounds)
                val hasIntersection = intersection.intersect(candidate.bounds)
                val overlap = if (!hasIntersection) 0f else
                    (intersection.width() * intersection.height()) /
                        (candidate.bounds.width().coerceAtLeast(0.1f) * candidate.bounds.height().coerceAtLeast(0.1f))
                overlap >= 0.35f || native.bounds.contains(candidate.bounds.centerX(), candidate.bounds.centerY())
            }
        }
        return sortWordsReadingOrder(nativeWords + uniqueOcr)
    }

    private fun extractNativePdfWords(
        context: Context,
        uri: Uri,
        pageIndex: Int
    ): PdfTextExtractionResult {
        val source = File(context.cacheDir, "pdf-text-${UUID.randomUUID()}.pdf")
        return try {
            val opened = context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(source).use { output ->
                    copyBounded(input, output, OfficePackageLimits.MAX_SOURCE_BYTES, "PDF document")
                }
                true
            } ?: false
            if (!opened) {
                return PdfTextExtractionResult(
                    emptyList(), nativeParseError = "The PDF file could not be opened."
                )
            }
            if (source.length() == 0L) {
                return PdfTextExtractionResult(
                    emptyList(), nativeParseError = "The PDF file is empty."
                )
            }
            PDFBoxResourceLoader.init(context)
            PDDocument.load(source).use { document ->
                if (pageIndex !in 0 until document.numberOfPages) {
                    return PdfTextExtractionResult(
                        emptyList(),
                        nativeParseError = "Page ${pageIndex + 1} does not exist in this PDF."
                    )
                }
                val stripper = PositionedTextStripper()
                // Do NOT sortByPosition: PDFBox sorts glyphs left-to-right,
                // which reverses Arabic/Hebrew runs and interleaves columns.
                // Glyphs are collected as-is and ordered by groupGlyphsIntoWords.
                stripper.sortByPosition = false
                stripper.startPage = pageIndex + 1
                stripper.endPage = pageIndex + 1
                stripper.getText(document)
                PdfTextExtractionResult(stripper.toWords(pageIndex))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            PdfTextExtractionResult(
                emptyList(),
                nativeParseError = error.message ?: "The PDF text layer could not be parsed."
            )
        } catch (error: LinkageError) {
            PdfTextExtractionResult(
                emptyList(),
                nativeParseError = error.message ?: "The PDF text layer could not be parsed."
            )
        } finally {
            source.delete()
        }
    }

    /** One positioned glyph, decoupled from PDFBox so grouping is unit-testable. */
    internal data class GlyphBox(
        val text: String,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val baseline: Float,
        val fontSizePt: Float,
        val isBold: Boolean = false,
        val isItalic: Boolean = false
    ) {
        val height: Float get() = max(bottom - top, 1f)
    }

    /** True for Arabic/Hebrew script characters (including presentation forms). */
    internal fun isRtlChar(ch: Char): Boolean {
        val code = ch.code
        return code in 0x0590..0x05FF || // Hebrew
            code in 0x0600..0x06FF || // Arabic
            code in 0x0750..0x077F || // Arabic Supplement
            code in 0x08A0..0x08FF || // Arabic Extended-A
            code in 0xFB1D..0xFB4F || // Hebrew presentation forms
            code in 0xFB50..0xFDFF || // Arabic presentation forms-A
            code in 0xFE70..0xFEFF    // Arabic presentation forms-B
    }

    internal fun isRtlText(text: String): Boolean {
        var rtl = 0
        var ltr = 0
        for (ch in text) {
            when {
                isRtlChar(ch) -> rtl++
                ch.isLetter() -> ltr++
            }
        }
        return rtl > 0 && rtl >= ltr
    }

    /**
     * Groups glyphs into words using geometry, not just encoded spaces:
     * many PDFs encode no space glyphs at all, so words (and table columns)
     * were previously merged into one run. Within a visual line, glyphs are
     * ordered left-to-right, split at blank glyphs and at horizontal gaps
     * wider than ~0.2 em (a space advance is ~0.25 em; letter advances are
     * contiguous), and each resulting token is put in logical order: RTL
     * tokens are reversed from visual order, and tokens in an RTL-dominant
     * line are ordered right-to-left.
     */
    internal fun groupGlyphsIntoWords(glyphs: List<GlyphBox>, pageIndex: Int): List<DetectedPdfWord> {
        if (glyphs.isEmpty()) return emptyList()
        val words = mutableListOf<DetectedPdfWord>()
        for (line in groupIntoLines(glyphs)) {
            val visual = line.sortedBy { it.left }
            val tokens = mutableListOf<MutableList<GlyphBox>>()
            var current = mutableListOf<GlyphBox>()
            fun flushToken() {
                if (current.isNotEmpty()) tokens += current
                current = mutableListOf()
            }
            var previous: GlyphBox? = null
            for (glyph in visual) {
                if (glyph.text.isBlank()) {
                    flushToken()
                    previous = null
                    continue
                }
                val prev = previous
                if (prev != null) {
                    val gap = glyph.left - prev.right
                    val fontSize = max(prev.fontSizePt, glyph.fontSizePt).coerceAtLeast(1f)
                    val gapThreshold = max(1f, fontSize * 0.20f)
                    if (gap > gapThreshold) flushToken()
                }
                current += glyph
                previous = glyph
            }
            flushToken()

            val lineWords = tokens.map { token ->
                val visualText = token.joinToString("") { it.text }
                // Visual left-to-right order is the reverse of logical order
                // inside an RTL word; glyphs are single characters in the
                // common case, so reversing the glyph sequence restores it.
                val logicalText = if (isRtlText(visualText)) {
                    token.asReversed().joinToString("") { it.text }
                } else {
                    visualText
                }
                DetectedPdfWord(
                    text = logicalText.trim(),
                    bounds = RectF(
                        token.minOf { it.left },
                        token.minOf { it.top },
                        token.maxOf { it.right },
                        token.maxOf { it.bottom }
                    ),
                    pageIndex = pageIndex,
                    fontSizePt = token.maxOf { it.fontSizePt }.coerceIn(1f, 200f),
                    isBold = token.any { it.isBold },
                    isItalic = token.any { it.isItalic }
                )
            }.filter { it.text.isNotEmpty() && it.bounds.width() > 0f && it.bounds.height() > 0f }

            val rtlDominant = isRtlText(lineWords.joinToString("") { it.text })
            words += if (rtlDominant) {
                lineWords.sortedByDescending { it.bounds.left }
            } else {
                lineWords.sortedBy { it.bounds.left }
            }
        }
        return words
    }

    private fun groupIntoLines(glyphs: List<GlyphBox>): List<List<GlyphBox>> {
        val lines = mutableListOf<MutableList<GlyphBox>>()
        for (glyph in glyphs.sortedWith(compareBy<GlyphBox> { it.baseline }.thenBy { it.left })) {
            val line = lines.lastOrNull { candidate ->
                val lineBaseline = candidate.map { it.baseline }.average().toFloat()
                val tolerance = max(2f, max(glyph.height, candidate.maxOf { it.height }) * 0.45f)
                abs(glyph.baseline - lineBaseline) <= tolerance
            }
            if (line == null) lines += mutableListOf(glyph) else line += glyph
        }
        return lines.sortedBy { line -> line.map { it.baseline }.average() }
    }

    /** Groups words into visual lines (top-to-bottom), words unordered within a line. */
    internal fun groupWordsIntoLines(words: List<DetectedPdfWord>): List<List<DetectedPdfWord>> {
        val lines = mutableListOf<MutableList<DetectedPdfWord>>()
        for (word in words.sortedWith(
            compareBy<DetectedPdfWord> { it.bounds.centerY() }.thenBy { it.bounds.left }
        )) {
            val bounds = word.bounds
            val matching = lines.minByOrNull { line ->
                val lineTop = line.minOf { it.bounds.top }
                val lineBottom = line.maxOf { it.bounds.bottom }
                val overlap = (minOf(lineBottom, bounds.bottom) - maxOf(lineTop, bounds.top))
                    .coerceAtLeast(0f)
                val minHeight = minOf(lineBottom - lineTop, bounds.height()).coerceAtLeast(1f)
                val centerDistance = abs((lineTop + lineBottom) / 2f - bounds.centerY())
                if (overlap / minHeight >= 0.35f ||
                    centerDistance <= max(bounds.height(), lineBottom - lineTop) * 0.35f
                ) centerDistance else Float.MAX_VALUE
            }
            val fits = matching != null && run {
                val lineTop = matching.minOf { it.bounds.top }
                val lineBottom = matching.maxOf { it.bounds.bottom }
                val overlap = (minOf(lineBottom, bounds.bottom) - maxOf(lineTop, bounds.top))
                    .coerceAtLeast(0f)
                val minHeight = minOf(lineBottom - lineTop, bounds.height()).coerceAtLeast(1f)
                val centerDistance = abs((lineTop + lineBottom) / 2f - bounds.centerY())
                overlap / minHeight >= 0.35f ||
                    centerDistance <= max(bounds.height(), lineBottom - lineTop) * 0.35f
            }
            if (!fits || matching == null) lines += mutableListOf(word) else matching += word
        }
        return lines.sortedBy { line -> line.map { it.bounds.centerY() }.average() }
    }

    /** Orders one visual line in reading order (right-to-left for RTL lines). */
    internal fun orderLineWords(line: List<DetectedPdfWord>): List<DetectedPdfWord> =
        if (isRtlText(line.joinToString("") { it.text })) {
            line.sortedByDescending { it.bounds.left }
        } else {
            line.sortedBy { it.bounds.left }
        }

    internal fun sortWordsReadingOrder(words: List<DetectedPdfWord>): List<DetectedPdfWord> =
        groupWordsIntoLines(words).flatMap { orderLineWords(it) }

    /**
     * Redaction rectangles for a (possibly multi-line) selection: one box per
     * line segment of selected words, never one bounding rectangle over the
     * whole selection. A single union box would erase unselected text between
     * the first and last lines; here, selected words on a line are only
     * merged when they are adjacent, so large unselected gaps stay intact.
     */
    fun selectionRedactionBoxes(words: List<DetectedPdfWord>): List<RectF> {
        val boxes = mutableListOf<RectF>()
        for (line in groupWordsIntoLines(words)) {
            var current: RectF? = null
            var currentHeight = 0f
            for (word in line.sortedBy { it.bounds.left }) {
                val bounds = word.bounds
                if (bounds.width() <= 0f || bounds.height() <= 0f) continue
                val box = current
                val mergeGap = max(2f, max(currentHeight, bounds.height()) * 0.5f)
                if (box == null || bounds.left - box.right > mergeGap) {
                    if (box != null) boxes += box
                    current = RectF(bounds)
                    currentHeight = bounds.height()
                } else {
                    box.union(bounds)
                    currentHeight = max(currentHeight, bounds.height())
                }
            }
            current?.let { boxes += it }
        }
        return boxes
    }

    private class PositionedTextStripper : PDFTextStripper() {
        private val positions = mutableListOf<TextPosition>()

        override fun processTextPosition(text: TextPosition) {
            super.processTextPosition(text)
            positions += text
        }

        fun toWords(pageIndex: Int): List<DetectedPdfWord> {
            val glyphs = positions.mapNotNull { position ->
                val unicode = position.unicode.orEmpty()
                if (unicode.isEmpty()) return@mapNotNull null
                val baseline = position.yDirAdj
                val glyphHeight = max(position.heightDir, 1f)
                val left = position.xDirAdj
                val fontName = position.font?.name.orEmpty().lowercase()
                GlyphBox(
                    text = unicode,
                    left = left,
                    top = baseline - glyphHeight,
                    right = left + max(position.widthDirAdj, 0.1f),
                    bottom = baseline,
                    baseline = baseline,
                    fontSizePt = if (position.fontSizeInPt > 0f) position.fontSizeInPt else glyphHeight,
                    isBold = fontName.contains("bold"),
                    isItalic = fontName.contains("italic") || fontName.contains("oblique")
                )
            }
            return groupGlyphsIntoWords(glyphs, pageIndex)
        }
    }

    /**
     * Groups detected words into paragraph/line blocks for tap-to-edit.
     *
     * Lines come from [groupWordsIntoLines]; a line is first split at large
     * horizontal gaps so two columns sharing a baseline do not merge into one
     * block. Consecutive line segments then merge into one paragraph only
     * when all of these hold:
     * - vertical gap is normal line spacing, not a paragraph break
     *   (gap <= 0.75x the taller line height);
     * - they share a column: x-ranges overlap, or left edges align (indent /
     *   list), or right edges align (RTL / justified);
     * - font sizes are similar (ratio <= 1.35), so a heading does not merge
     *   into the body text below it;
     * - both are native text or both OCR, so a native header over a scanned
     *   body stays separate (the two need different edit paths).
     *
     * This is a heuristic over glyph geometry: PDFs store no paragraph
     * structure, so tables, captions and tightly-set multi-column layouts can
     * still group imperfectly. Word/range selection remains available via
     * long-press for those cases.
     */
    fun groupWordsIntoParagraphs(words: List<DetectedPdfWord>): List<DetectedPdfParagraph> {
        val usable = words.filter {
            it.text.isNotBlank() && it.bounds.width() > 0f && it.bounds.height() > 0f
        }
        if (usable.isEmpty()) return emptyList()

        // Visual lines, split into column segments at wide horizontal gaps.
        class Segment(val words: List<DetectedPdfWord>, val bounds: RectF)
        val segments = mutableListOf<Segment>()
        for (line in groupWordsIntoLines(usable)) {
            var current = mutableListOf<DetectedPdfWord>()
            fun flush() {
                if (current.isNotEmpty()) {
                    segments += Segment(
                        current.toList(),
                        RectF(
                            current.minOf { it.bounds.left },
                            current.minOf { it.bounds.top },
                            current.maxOf { it.bounds.right },
                            current.maxOf { it.bounds.bottom }
                        )
                    )
                    current = mutableListOf()
                }
            }
            for (word in line.sortedBy { it.bounds.left }) {
                val previous = current.lastOrNull()
                if (previous != null) {
                    val gap = word.bounds.left - previous.bounds.right
                    val columnGap = max(24f, max(previous.bounds.height(), word.bounds.height()) * 4f)
                    if (gap > columnGap) flush()
                }
                current += word
            }
            flush()
        }
        segments.sortWith(compareBy<Segment> { it.bounds.top }.thenBy { it.bounds.left })

        fun medianFontSize(segment: Segment): Float =
            segment.words.map { it.fontSizePt }.sorted().let { it[it.size / 2] }.coerceAtLeast(1f)

        fun sameBlock(previous: Segment, next: Segment): Boolean {
            val verticalGap = next.bounds.top - previous.bounds.bottom
            val lineHeight = max(previous.bounds.height(), next.bounds.height()).coerceAtLeast(1f)
            // Overlapping/touching lines (superscripts, tight leading) merge;
            // a clear blank-line gap starts a new paragraph.
            if (verticalGap > max(4f, lineHeight * 0.75f)) return false
            if (verticalGap < -lineHeight * 0.5f) return false // different columns, same band
            val prevSize = medianFontSize(previous)
            val nextSize = medianFontSize(next)
            if (max(prevSize, nextSize) / minOf(prevSize, nextSize) > 1.35f) return false
            val prevOcr = previous.words.count { it.isOcr } * 2 > previous.words.size
            val nextOcr = next.words.count { it.isOcr } * 2 > next.words.size
            if (prevOcr != nextOcr) return false
            val overlap = minOf(previous.bounds.right, next.bounds.right) -
                maxOf(previous.bounds.left, next.bounds.left)
            val narrower = minOf(previous.bounds.width(), next.bounds.width()).coerceAtLeast(1f)
            val alignTolerance = max(6f, lineHeight * 2f)
            return overlap >= narrower * 0.25f ||
                abs(previous.bounds.left - next.bounds.left) <= alignTolerance ||
                abs(previous.bounds.right - next.bounds.right) <= alignTolerance
        }

        val blocks = mutableListOf<MutableList<Segment>>()
        for (segment in segments) {
            // Prefer the most recent block whose last segment continues into
            // this one (handles interleaved columns: left column line, right
            // column line, left column next line).
            val target = blocks.asReversed().firstOrNull { block ->
                sameBlock(block.last(), segment)
            }
            if (target == null) blocks += mutableListOf(segment) else target += segment
        }

        return blocks.map { block ->
            val orderedWords = block.flatMap { orderLineWords(it.words) }
            val sizes = orderedWords.map { it.fontSizePt }.sorted()
            DetectedPdfParagraph(
                words = orderedWords,
                bounds = RectF(
                    orderedWords.minOf { it.bounds.left },
                    orderedWords.minOf { it.bounds.top },
                    orderedWords.maxOf { it.bounds.right },
                    orderedWords.maxOf { it.bounds.bottom }
                ),
                text = block.joinToString(" ") { segment ->
                    orderLineWords(segment.words).joinToString(" ") { it.text }
                }.replace(Regex("\\s+"), " ").trim(),
                lineCount = block.size,
                fontSizePt = sizes[sizes.size / 2].coerceIn(1f, 200f),
                isBold = orderedWords.count { it.isBold } * 2 > orderedWords.size,
                isItalic = orderedWords.count { it.isItalic } * 2 > orderedWords.size,
                textColor = orderedWords.first().textColor,
                isOcr = orderedWords.count { it.isOcr } * 2 > orderedWords.size
            )
        }.sortedWith(compareBy<DetectedPdfParagraph> { it.bounds.top }.thenBy { it.bounds.left })
    }

    /** Paragraph block containing the tapped word, or null when no word is hit. */
    fun findParagraphAt(
        touchPtX: Float,
        touchPtY: Float,
        words: List<DetectedPdfWord>
    ): DetectedPdfParagraph? {
        val hit = findWordAt(touchPtX, touchPtY, words) ?: return null
        return groupWordsIntoParagraphs(words)
            .firstOrNull { paragraph -> paragraph.words.any { it.id == hit.id } }
            ?: DetectedPdfParagraph(
                words = listOf(hit),
                bounds = RectF(hit.bounds),
                text = hit.text,
                lineCount = 1,
                fontSizePt = hit.fontSizePt,
                isBold = hit.isBold,
                isItalic = hit.isItalic,
                textColor = hit.textColor,
                isOcr = hit.isOcr
            )
    }

    fun findWordAt(touchPtX: Float, touchPtY: Float, words: List<DetectedPdfWord>): DetectedPdfWord? {
        if (!touchPtX.isFinite() || !touchPtY.isFinite()) return null
        // Prefer a true glyph-bound hit. If glyph boxes overlap, choose the smallest
        // containing word to avoid selecting a neighboring larger OCR/native run.
        words.asSequence()
            .filter { it.bounds.contains(touchPtX, touchPtY) }
            .minByOrNull { it.bounds.width() * it.bounds.height() }
            ?.let { return it }

        // Finger tolerance scales with the detected glyph height. A fixed 14pt
        // expansion is too large for compact ID cards and dense table rows.
        val candidates = words.mapNotNull { word ->
            val bounds = word.bounds
            val tolerance = (bounds.height() * 0.30f).coerceIn(2f, 5f)
            val dx = when {
                touchPtX < bounds.left -> bounds.left - touchPtX
                touchPtX > bounds.right -> touchPtX - bounds.right
                else -> 0f
            }
            val dy = when {
                touchPtY < bounds.top -> bounds.top - touchPtY
                touchPtY > bounds.bottom -> touchPtY - bounds.bottom
                else -> 0f
            }
            val distanceSquared = dx * dx + dy * dy
            if (dx <= tolerance && dy <= tolerance) Triple(word, distanceSquared, tolerance) else null
        }
        return candidates.minByOrNull { it.second }?.first
    }

    fun getWordsInRange(
        startWord: DetectedPdfWord,
        endWord: DetectedPdfWord,
        allWords: List<DetectedPdfWord>
    ): List<DetectedPdfWord> {
        // Detect clearly separated text columns before ordering visual lines.
        // A large gap between word start positions (relative to glyph height) is
        // a stronger column boundary than a simple top-to-bottom page sort.
        fun splitIntoColumns(words: List<DetectedPdfWord>): List<List<DetectedPdfWord>> {
            if (words.size < 2) return listOf(words)
            val byLeft = words.sortedBy { it.bounds.left }
            val typicalHeight = words.map { it.bounds.height() }.sorted()
                .let { it[it.size / 2].coerceAtLeast(1f) }
            val split = (0 until byLeft.lastIndex)
                .map { index -> index to (byLeft[index + 1].bounds.left - byLeft[index].bounds.left) }
                .maxByOrNull { it.second }
            return if (split != null && split.second > typicalHeight * 5f) {
                splitIntoColumns(byLeft.subList(0, split.first + 1)) +
                    splitIntoColumns(byLeft.subList(split.first + 1, byLeft.size))
            } else listOf(words)
        }

        val columns = splitIntoColumns(allWords)
        // RTL documents read the right column first.
        val orderedColumns = if (isRtlText(allWords.joinToString("") { it.text })) {
            columns.asReversed()
        } else {
            columns
        }
        val sorted = orderedColumns.flatMap { columnWords ->
            groupWordsIntoLines(columnWords).flatMap { line -> orderLineWords(line) }
        }
        val firstIndex = sorted.indexOfFirst { it.id == startWord.id }
        val lastIndex = sorted.indexOfFirst { it.id == endWord.id }
        if (firstIndex == -1 || lastIndex == -1) return listOf(startWord)
        return sorted.subList(minOf(firstIndex, lastIndex), maxOf(firstIndex, lastIndex) + 1)
    }
}
