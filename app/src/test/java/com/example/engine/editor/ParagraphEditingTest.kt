package com.example.engine.editor

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.engine.pdfbox.PdfBoxOverlayExportEngine
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Batch 3C: paragraph/line-block tap-to-edit grouping, wrapped-height
 * estimation, normalized signature strokes, and overlay WYSIWYG export
 * (oval inscribed in its box, background covering reflowed lines,
 * complex-script text growing instead of clipping).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ParagraphEditingTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun word(
        text: String,
        left: Float,
        top: Float,
        width: Float = 40f,
        height: Float = 12f,
        fontSizePt: Float = 12f,
        isBold: Boolean = false,
        isItalic: Boolean = false,
        isOcr: Boolean = false
    ) = DetectedPdfWord(
        text = text,
        bounds = RectF(left, top, left + width, top + height),
        pageIndex = 0,
        fontSizePt = fontSizePt,
        isBold = isBold,
        isItalic = isItalic,
        isOcr = isOcr
    )

    /** Two body lines, a paragraph gap, then another body line. */
    private fun twoParagraphWords() = listOf(
        word("First", 40f, 100f), word("paragraph", 90f, 100f, width = 70f),
        word("line", 170f, 100f), word("one", 220f, 100f),
        word("second", 40f, 116f), word("line", 90f, 116f), word("here", 140f, 116f),
        // 24pt blank gap: a new paragraph.
        word("Next", 40f, 152f), word("paragraph", 90f, 152f, width = 70f)
    )

    @Test
    fun groupsConsecutiveLinesIntoParagraphsSplitByBlankGap() {
        val paragraphs = PdfTextExtractionEngine.groupWordsIntoParagraphs(twoParagraphWords())
        assertEquals(2, paragraphs.size)
        assertEquals("First paragraph line one second line here", paragraphs[0].text)
        assertEquals(2, paragraphs[0].lineCount)
        assertEquals("Next paragraph", paragraphs[1].text)
        assertEquals(1, paragraphs[1].lineCount)
    }

    @Test
    fun headingDoesNotMergeIntoBodyText() {
        val words = listOf(
            word("Heading", 40f, 60f, width = 110f, height = 24f, fontSizePt = 24f, isBold = true),
            word("Body", 40f, 90f), word("text", 90f, 90f),
            word("more", 40f, 106f), word("body", 90f, 106f)
        )
        val paragraphs = PdfTextExtractionEngine.groupWordsIntoParagraphs(words)
        assertEquals(2, paragraphs.size)
        assertEquals("Heading", paragraphs[0].text)
        assertTrue(paragraphs[0].isBold)
        assertEquals(24f, paragraphs[0].fontSizePt, 0.01f)
        assertEquals("Body text more body", paragraphs[1].text)
    }

    @Test
    fun columnsSharingBaselinesStaySeparateBlocks() {
        val words = listOf(
            word("Left", 40f, 100f), word("column", 90f, 100f, width = 55f),
            word("Right", 320f, 100f), word("column", 380f, 100f, width = 55f),
            word("left", 40f, 116f), word("again", 90f, 116f),
            word("right", 320f, 116f), word("again", 380f, 116f)
        )
        val paragraphs = PdfTextExtractionEngine.groupWordsIntoParagraphs(words)
        assertEquals(2, paragraphs.size)
        assertEquals("Left column left again", paragraphs[0].text)
        assertEquals("Right column right again", paragraphs[1].text)
    }

    @Test
    fun nativeHeaderDoesNotMergeWithOcrBody() {
        val words = listOf(
            word("Header", 40f, 100f),
            word("scanned", 40f, 116f, isOcr = true),
            word("body", 110f, 116f, isOcr = true)
        )
        val paragraphs = PdfTextExtractionEngine.groupWordsIntoParagraphs(words)
        assertEquals(2, paragraphs.size)
        assertTrue(!paragraphs[0].isOcr)
        assertTrue(paragraphs[1].isOcr)
    }

    @Test
    fun rtlParagraphTextIsInReadingOrder() {
        // Visual left-to-right positions; Arabic reads right-to-left.
        val words = listOf(
            word("الثاني", 40f, 100f, width = 50f),
            word("الأول", 110f, 100f, width = 50f)
        )
        val paragraphs = PdfTextExtractionEngine.groupWordsIntoParagraphs(words)
        assertEquals(1, paragraphs.size)
        assertEquals("الأول الثاني", paragraphs[0].text)
    }

    @Test
    fun findParagraphAtReturnsWholeBlockAndNullOffText() {
        val words = twoParagraphWords()
        val hit = PdfTextExtractionEngine.findParagraphAt(50f, 122f, words)
        assertNotNull(hit)
        assertEquals("First paragraph line one second line here", hit!!.text)
        assertEquals(7, hit.words.size)
        assertNull(PdfTextExtractionEngine.findParagraphAt(500f, 500f, words))
    }

    @Test
    fun dominantFormattingComesFromMajorityOfBlock() {
        val words = listOf(
            word("bold", 40f, 100f, isBold = true, isItalic = true),
            word("also", 90f, 100f, isBold = true, isItalic = true),
            word("plain", 140f, 100f)
        )
        val paragraph = PdfTextExtractionEngine.groupWordsIntoParagraphs(words).single()
        assertTrue(paragraph.isBold)
        assertTrue(paragraph.isItalic)
    }

    @Test
    fun wrappedHeightGrowsWithAddedTextAndNewlines() {
        val oneLine = estimateWrappedTextHeightPt("short text", 300f, 12f)
        val manyLines = estimateWrappedTextHeightPt(
            "word ".repeat(60).trim(), 300f, 12f
        )
        assertTrue(manyLines > oneLine * 2)
        val explicit = estimateWrappedTextHeightPt("one\ntwo\nthree", 300f, 12f)
        assertEquals(3 * 12f * 1.3f, explicit, 0.01f)
        // Bengali clusters are wider per code point than Latin.
        val bengali = estimateWrappedTextHeightPt("বাংলা ".repeat(20).trim(), 200f, 14f)
        val latin = estimateWrappedTextHeightPt("bangla ".repeat(20).trim(), 200f, 14f)
        assertTrue(bengali >= latin)
        assertTrue(estimateWrappedTextHeightPt("", 200f, 14f) > 0f)
    }

    @Test
    fun signatureStrokesNormalizeAndScaleWithElementResize() {
        val (points, starts, rawSize) = normalizeSignatureStrokes(
            listOf(
                listOf(100f to 50f, 300f to 150f),
                listOf(120f to 200f, 280f to 220f)
            )
        )
        assertEquals(200f, rawSize.first, 0.01f)
        assertEquals(listOf(0, 2), starts)
        assertTrue(points.all { it.first in 0f..1f && it.second in 0f..1f })

        val element = SignatureElement(
            pageIndex = 0, x = 0f, y = 0f, width = 100f, height = 50f,
            pathPoints = points, pathPointsNormalized = true, strokeStartIndices = starts
        )
        val strokes = element.localStrokesPt()
        assertEquals(2, strokes.size)
        assertEquals(0f, strokes[0][0].first, 0.01f)
        assertEquals(100f, strokes[0][1].first, 0.01f)

        // Resizing the element scales the strokes with it (WYSIWYG).
        val resized = element.copy(width = 200f, height = 100f)
        assertEquals(200f, resized.localStrokesPt()[0][1].first, 0.01f)
        assertEquals(100f * (100f / 170f), resized.localStrokesPt()[0][1].second, 0.1f)
    }

    @Test
    fun legacySignaturePointsStayInPointOffsets() {
        val element = SignatureElement(
            pageIndex = 0, x = 0f, y = 0f, width = 100f, height = 50f,
            pathPoints = listOf(10f to 5f, 90f to 45f)
        )
        val stroke = element.localStrokesPt().single()
        assertEquals(10f, stroke[0].first, 0.01f)
        assertEquals(90f, stroke[1].first, 0.01f)
    }

    @Test
    fun minimalEditSendsOnlyChangedSpan() {
        val edit = minimalParagraphEdit(
            "The quick brown fox jumps over",
            "The quick red fox jumps over"
        )!!
        assertEquals("brown", edit.oldSpan)
        assertEquals("red", edit.newSpan)
        assertEquals(2, edit.oldSpanWordStart)
        assertEquals(1, edit.oldSpanWordCount)
    }

    @Test
    fun minimalEditAnchorsInsertionsAndDeletions() {
        // Added text at the end anchors on the last unchanged word so the
        // engine can locate it and reflow the paragraph.
        val added = minimalParagraphEdit("Hello world", "Hello world again today")!!
        assertEquals("world", added.oldSpan)
        assertEquals("world again today", added.newSpan)
        // Deleted words anchor likewise; new span is never empty mid-paragraph.
        val deleted = minimalParagraphEdit("one two three four", "one four")!!
        assertEquals("one two three", deleted.oldSpan)
        assertEquals("one", deleted.newSpan)
        // Bengali paragraph, one word changed.
        val bengali = minimalParagraphEdit("আমি বাংলা বই পড়ি", "আমি বাংলা গল্প পড়ি")!!
        assertEquals("বই", bengali.oldSpan)
        assertEquals("গল্প", bengali.newSpan)
    }

    @Test
    fun minimalEditHandlesNoChangeAndWholeParagraphDelete() {
        assertNull(minimalParagraphEdit("same text", "same  text"))
        val deleted = minimalParagraphEdit("delete this block", "")!!
        assertEquals("delete this block", deleted.oldSpan)
        assertEquals("", deleted.newSpan)
    }

    // --- Overlay export WYSIWYG ---

    private lateinit var source: File
    private lateinit var engine: PdfBoxOverlayExportEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        engine = PdfBoxOverlayExportEngine(context)
        source = File(context.cacheDir, "paragraph-editing-source.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 540f)
                stream.showText("Original text")
                stream.endText()
            }
            document.save(source)
        }
    }

    private fun contentNumbers(file: File): List<Float> =
        PDDocument.load(file).use { document ->
            val parser = PDFStreamParser(document.getPage(0))
            parser.parse()
            parser.tokens.filterIsInstance<COSNumber>().map { it.floatValue() }
        }

    private fun contentOperators(file: File): List<String> =
        PDDocument.load(file).use { document ->
            val parser = PDFStreamParser(document.getPage(0))
            parser.parse()
            parser.tokens.filterIsInstance<Operator>().map { it.name }
        }

    @Test
    fun circleExportsAsOvalInscribedInBox() = runBlocking {
        val oval = ShapeElement(
            pageIndex = 0, x = 40f, y = 80f, width = 120f, height = 40f,
            shapeType = ShapeType.CIRCLE, strokeColor = 0xFF000000,
            fillColor = 0xFF0000FF, strokeWidthPt = 2f
        )
        val output = engine.export(Uri.fromFile(source), mapOf(0 to listOf(oval)), "oval-test.pdf")
        // Ellipse reaches the full 120pt box width (a min-dimension circle
        // would only reach 40pt) and is drawn with bezier curves.
        assertTrue(contentNumbers(output).any { it == 120f })
        assertTrue(contentOperators(output).count { it == "c" } >= 4)
        Unit
    }

    @Test
    fun normalizedSignatureExportsScaledToElementBox() = runBlocking {
        val signature = SignatureElement(
            pageIndex = 0, x = 40f, y = 80f, width = 100f, height = 50f,
            pathPoints = listOf(0f to 0f, 1f to 1f, 0f to 1f, 1f to 0f),
            pathPointsNormalized = true,
            strokeStartIndices = listOf(0, 2)
        )
        val output = engine.export(
            Uri.fromFile(source), mapOf(0 to listOf(signature)), "signature-normalized-test.pdf"
        )
        val numbers = contentNumbers(output)
        assertTrue("stroke must reach element width", numbers.any { it == 100f })
        assertTrue("stroke must reach element height", numbers.any { it == 50f })
        // Two strokes: two moveTo operators in the appended content.
        assertTrue(contentOperators(output).count { it == "m" } >= 2)
        Unit
    }

    @Test
    fun latinBackgroundCoversReflowedWrappedLines() = runBlocking {
        val text = TextElement(
            pageIndex = 0, x = 40f, y = 80f, width = 140f, height = 20f,
            text = "added words wrap onto several new lines inside the block width",
            fontSizePt = 12f, backgroundColor = 0xFFFFFF00
        )
        val output = engine.export(
            Uri.fromFile(source), mapOf(0 to listOf(text)), "wrap-background-test.pdf"
        )
        // A rectangle taller than the 20pt box covers the wrapped lines:
        // find the "re" operator and check its height operand.
        val rectHeights = PDDocument.load(output).use { document ->
            val parser = PDFStreamParser(document.getPage(0))
            parser.parse()
            val tokens = parser.tokens
            tokens.indices.mapNotNull { index ->
                val operator = tokens[index] as? Operator
                if (operator?.name == "re" && index >= 4) {
                    (tokens[index - 1] as? COSNumber)?.floatValue()
                } else null
            }
        }
        assertTrue("background rect must cover wrapped height", rectHeights.any { it > 40f })
        Unit
    }

    @Test
    fun bengaliTextGrowsBelowBoxInsteadOfClipping() = runBlocking {
        val text = TextElement(
            pageIndex = 0, x = 40f, y = 80f, width = 130f, height = 20f,
            text = "বাংলা অনুচ্ছেদে নতুন লেখা যোগ করলে তা বাক্সের ভেতরে মোড়ানো হবে এবং নিচে বাড়বে",
            fontSizePt = 14f, backgroundColor = 0xFFFFFF00
        )
        val output = engine.export(
            Uri.fromFile(source), mapOf(0 to listOf(text)), "bengali-reflow-test.pdf"
        )
        PDDocument.load(output).use { document ->
            val resources = document.getPage(0).resources
            val image = resources.xObjectNames
                .mapNotNull { resources.getXObject(it) as? PDImageXObject }
                .firstOrNull()
            assertNotNull("Bengali overlay must be a shaped image", image)
            assertTrue(
                "wrapped Bengali image must be taller than the 20pt box",
                image!!.height > (text.height * 3f).toInt()
            )
        }
        Unit
    }
}
