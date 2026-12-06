package com.example.engine.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import com.example.engine.ocr.OcrLanguage
import com.example.engine.ocr.OfflineTesseractOcrEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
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

object PdfTextExtractionEngine {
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
    ): List<DetectedPdfWord> = withContext(Dispatchers.IO) {
        require(pageIndex >= 0) { "Page index cannot be negative." }
        require(pageWidthPt > 0 && pageHeightPt > 0) { "Page dimensions must be positive." }

        val nativeWords = if (sourceUri != null) extractNativePdfWords(context, sourceUri, pageIndex) else emptyList()
        if (pageBitmap == null || pageBitmap.isRecycled) return@withContext nativeWords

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
                mergeNativeAndOcrWords(nativeWords, ocrWords)
            }
        } catch (_: Exception) {
            nativeWords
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
        return (nativeWords + uniqueOcr).sortedWith(compareBy<DetectedPdfWord> { it.bounds.top }.thenBy { it.bounds.left })
    }

    private fun extractNativePdfWords(context: Context, uri: Uri, pageIndex: Int): List<DetectedPdfWord> {
        val source = File(context.cacheDir, "pdf-text-${UUID.randomUUID()}.pdf")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(source).use { output -> input.copyTo(output) }
            } ?: return emptyList()
            if (source.length() == 0L) return emptyList()
            PDFBoxResourceLoader.init(context)
            PDDocument.load(source).use { document ->
                if (pageIndex !in 0 until document.numberOfPages) return emptyList()
                val stripper = PositionedTextStripper()
                stripper.sortByPosition = true
                stripper.startPage = pageIndex + 1
                stripper.endPage = pageIndex + 1
                stripper.getText(document)
                stripper.toWords(pageIndex)
            }
        } catch (_: Exception) {
            emptyList()
        } finally {
            source.delete()
        }
    }

    private class PositionedTextStripper : PDFTextStripper() {
        private val positions = mutableListOf<TextPosition>()

        override fun processTextPosition(text: TextPosition) {
            super.processTextPosition(text)
            positions += text
        }

        fun toWords(pageIndex: Int): List<DetectedPdfWord> {
            if (positions.isEmpty()) return emptyList()
            val words = mutableListOf<DetectedPdfWord>()
            val text = StringBuilder()
            var left = Float.MAX_VALUE
            var top = Float.MAX_VALUE
            var right = Float.MIN_VALUE
            var bottom = Float.MIN_VALUE
            var fontSize = 0f
            var bold = false
            var italic = false
            var lastBaseline = Float.NaN

            fun flush() {
                val value = text.toString().trim()
                if (value.isNotEmpty() && left.isFinite() && top.isFinite() && right > left && bottom > top) {
                    words += DetectedPdfWord(
                        text = value,
                        bounds = RectF(left, top, right, bottom),
                        pageIndex = pageIndex,
                        fontSizePt = if (fontSize > 0f) fontSize.coerceIn(1f, 200f) else 14f,
                        isBold = bold,
                        isItalic = italic
                    )
                }
                text.clear()
                left = Float.MAX_VALUE
                top = Float.MAX_VALUE
                right = Float.MIN_VALUE
                bottom = Float.MIN_VALUE
                fontSize = 0f
                bold = false
                italic = false
            }

            for (position in positions) {
                val glyph = position.unicode.orEmpty()
                if (glyph.isBlank()) {
                    flush()
                    lastBaseline = Float.NaN
                    continue
                }
                val baseline = position.yDirAdj
                val glyphHeight = max(position.heightDir, 1f)
                if (lastBaseline.isFinite() && abs(baseline - lastBaseline) > max(2f, glyphHeight * 0.45f)) flush()
                val glyphLeft = position.xDirAdj
                val glyphRight = glyphLeft + max(position.widthDirAdj, 0.1f)
                left = minOf(left, glyphLeft)
                top = minOf(top, baseline - glyphHeight)
                right = max(right, glyphRight)
                bottom = max(bottom, baseline)
                text.append(glyph)
                fontSize = max(fontSize, position.fontSizeInPt)
                val fontName = position.font?.name.orEmpty().lowercase()
                bold = bold || fontName.contains("bold")
                italic = italic || fontName.contains("italic") || fontName.contains("oblique")
                lastBaseline = baseline
            }
            flush()
            return words
        }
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
        // Group glyph boxes into visual lines before sorting words horizontally.
        // Sorting only by top then left can reorder words when font sizes or glyph
        // ascenders differ slightly within the same printed line.
        val lines = mutableListOf<MutableList<DetectedPdfWord>>()
        allWords.forEach { word ->
            val bounds = word.bounds
            val matchingLine = lines.minByOrNull { line ->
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
            if (matchingLine == null || matchingLine.none { existing ->
                    val lineTop = matchingLine.minOf { it.bounds.top }
                    val lineBottom = matchingLine.maxOf { it.bounds.bottom }
                    val overlap = (minOf(lineBottom, bounds.bottom) - maxOf(lineTop, bounds.top))
                        .coerceAtLeast(0f)
                    val minHeight = minOf(lineBottom - lineTop, bounds.height()).coerceAtLeast(1f)
                    val centerDistance = abs((lineTop + lineBottom) / 2f - bounds.centerY())
                    overlap / minHeight >= 0.35f ||
                        centerDistance <= max(bounds.height(), lineBottom - lineTop) * 0.35f
                }) {
                lines += mutableListOf(word)
            } else {
                matchingLine += word
            }
        }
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
            return if (split != null && split.second > typicalHeight * 6f) {
                splitIntoColumns(byLeft.subList(0, split.first + 1)) +
                    splitIntoColumns(byLeft.subList(split.first + 1, byLeft.size))
            } else listOf(words)
        }

        val sorted = splitIntoColumns(allWords)
            .flatMap { columnWords ->
                val columnLines = mutableListOf<MutableList<DetectedPdfWord>>()
                columnWords.forEach { word ->
                    val bounds = word.bounds
                    val matchingLine = columnLines.minByOrNull { line ->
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
                    if (matchingLine == null || matchingLine.none { existing ->
                            val lineTop = matchingLine.minOf { it.bounds.top }
                            val lineBottom = matchingLine.maxOf { it.bounds.bottom }
                            val overlap = (minOf(lineBottom, bounds.bottom) - maxOf(lineTop, bounds.top))
                                .coerceAtLeast(0f)
                            val minHeight = minOf(lineBottom - lineTop, bounds.height()).coerceAtLeast(1f)
                            val centerDistance = abs((lineTop + lineBottom) / 2f - bounds.centerY())
                            overlap / minHeight >= 0.35f ||
                                centerDistance <= max(bounds.height(), lineBottom - lineTop) * 0.35f
                        }) {
                        columnLines += mutableListOf(word)
                    } else {
                        matchingLine += word
                    }
                }
                columnLines.sortedBy { line -> line.map { it.bounds.centerY() }.average() }
                    .flatMap { line -> line.sortedBy { it.bounds.left } }
            }
        val firstIndex = sorted.indexOfFirst { it.id == startWord.id }
        val lastIndex = sorted.indexOfFirst { it.id == endWord.id }
        if (firstIndex == -1 || lastIndex == -1) return listOf(startWord)
        return sorted.subList(minOf(firstIndex, lastIndex), maxOf(firstIndex, lastIndex) + 1)
    }
}
