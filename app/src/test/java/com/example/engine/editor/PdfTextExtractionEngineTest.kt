package com.example.engine.editor

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfTextExtractionEngineTest {
    // Regression coverage for preserving the source PDF's actual font size.
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var source: File

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        source = File(context.cacheDir, "native-text-extraction-test.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA_BOLD, 16f)
                stream.newLineAtOffset(40f, 540f)
                stream.showText("Native searchable words")
                stream.endText()
            }
            document.save(source)
        }
    }

    @Test
    fun extractsNativePdfTextAndRealGlyphBoundsWithoutBitmap() {
        runBlocking {
            val words = PdfTextExtractionEngine.extractWordsFromPage(
                context = context,
                pageBitmap = null,
                pageIndex = 0,
                pageWidthPt = 420,
                pageHeightPt = 600,
                sourceUri = Uri.fromFile(source)
            )

            assertFalse("Native PDF text should be extracted without OCR bitmap.", words.isEmpty())
            assertTrue(words.any { it.text.contains("Native") })
            assertTrue(words.all { it.pageIndex == 0 })
            assertTrue(words.all {
                it.bounds.left >= 0f && it.bounds.top >= 0f &&
                    it.bounds.right <= 420f && it.bounds.bottom <= 600f
            })
            assertTrue(words.any { it.isBold })
        }
    }


    @Test
    fun extractsActualSmallFontSizeInsteadOfApplyingFourteenPointMinimum() {
        val smallFontPdf = File(context.cacheDir, "small-font-extraction-test.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 8f)
                stream.newLineAtOffset(40f, 540f)
                stream.showText("Small text")
                stream.endText()
            }
            document.save(smallFontPdf)
        }

        runBlocking {
            val words = PdfTextExtractionEngine.extractWordsFromPage(
                context = context,
                pageBitmap = null,
                pageIndex = 0,
                pageWidthPt = 420,
                pageHeightPt = 600,
                sourceUri = Uri.fromFile(smallFontPdf)
            )
            assertTrue("Small native PDF text should be extracted", words.isNotEmpty())
            assertTrue(
                "The extracted font size must reflect the original 8pt glyphs, not a 14pt default",
                words.all { it.fontSizePt in 7f..9f }
            )
        }
        smallFontPdf.delete()
    }

    @Test
    fun mixedPageKeepsNativeWordsAndAddsNonDuplicateOcrWords() {
        val native = DetectedPdfWord(
            text = "Native", bounds = android.graphics.RectF(10f, 10f, 45f, 28f),
            pageIndex = 0, isOcr = false
        )
        val duplicateOcr = DetectedPdfWord(
            text = "Native", bounds = android.graphics.RectF(11f, 11f, 44f, 27f),
            pageIndex = 0, isOcr = true
        )
        val scanned = DetectedPdfWord(
            text = "Scanned", bounds = android.graphics.RectF(100f, 10f, 160f, 28f),
            pageIndex = 0, isOcr = true
        )
        val merged = PdfTextExtractionEngine.mergeNativeAndOcrWords(
            listOf(native), listOf(duplicateOcr, scanned)
        )
        assertEquals(2, merged.size)
        assertTrue(merged.any { it.text == "Native" && !it.isOcr })
        assertTrue(merged.any { it.text == "Scanned" && it.isOcr })
    }

    @Test
    fun singleTapHitTestingFindsTextInsideAndNearItsBounds() {
        val word = DetectedPdfWord(
            text = "Habib",
            bounds = android.graphics.RectF(40f, 40f, 82f, 58f),
            pageIndex = 0
        )

        assertEquals(word, PdfTextExtractionEngine.findWordAt(55f, 49f, listOf(word)))
        assertEquals(word, PdfTextExtractionEngine.findWordAt(86f, 49f, listOf(word)))
        assertEquals(null, PdfTextExtractionEngine.findWordAt(88f, 49f, listOf(word)))
        assertEquals(null, PdfTextExtractionEngine.findWordAt(110f, 90f, listOf(word)))
    }

    @Test
    fun nearbyTapSelectsClosestGlyphAndDoesNotJumpToAdjacentWord() {
        val first = DetectedPdfWord(
            text = "Name",
            bounds = android.graphics.RectF(20f, 20f, 48f, 34f),
            pageIndex = 0,
            fontSizePt = 8f
        )
        val second = DetectedPdfWord(
            text = "Habib",
            bounds = android.graphics.RectF(53f, 20f, 86f, 34f),
            pageIndex = 0,
            fontSizePt = 8f
        )

        assertEquals(first, PdfTextExtractionEngine.findWordAt(50f, 27f, listOf(first, second)))
        assertEquals(second, PdfTextExtractionEngine.findWordAt(55f, 27f, listOf(first, second)))
        assertEquals(null, PdfTextExtractionEngine.findWordAt(50f, 42f, listOf(first, second)))
    }

    @Test
    fun rangeSelectionReturnsEveryWordBetweenEndpointsInReadingOrder() {
        val first = DetectedPdfWord(
            text = "Edit", bounds = android.graphics.RectF(10f, 10f, 35f, 25f), pageIndex = 0
        )
        val middle = DetectedPdfWord(
            text = "this", bounds = android.graphics.RectF(40f, 10f, 65f, 25f), pageIndex = 0
        )
        val last = DetectedPdfWord(
            text = "sentence", bounds = android.graphics.RectF(70f, 10f, 125f, 25f), pageIndex = 0
        )
        val words = listOf(last, first, middle)

        assertEquals(
            listOf("Edit", "this", "sentence"),
            PdfTextExtractionEngine.getWordsInRange(first, last, words).map { it.text }
        )
        assertEquals(
            listOf("Edit", "this", "sentence"),
            PdfTextExtractionEngine.getWordsInRange(last, first, words).map { it.text }
        )
    }

    @Test
    fun rangeSelectionKeepsWordsInVisualLineOrderWhenGlyphHeightsDiffer() {
        val first = DetectedPdfWord(
            text = "Large", bounds = android.graphics.RectF(10f, 8f, 48f, 28f), pageIndex = 0
        )
        val second = DetectedPdfWord(
            text = "small", bounds = android.graphics.RectF(54f, 13f, 83f, 27f), pageIndex = 0
        )
        val third = DetectedPdfWord(
            text = "next", bounds = android.graphics.RectF(10f, 34f, 42f, 49f), pageIndex = 0
        )
        val fourth = DetectedPdfWord(
            text = "line", bounds = android.graphics.RectF(48f, 35f, 77f, 49f), pageIndex = 0
        )
        val shuffled = listOf(fourth, second, third, first)
        assertEquals(
            listOf("Large", "small", "next", "line"),
            PdfTextExtractionEngine.getWordsInRange(first, fourth, shuffled).map { it.text }
        )
    }

    @Test
    fun rangeSelectionKeepsNormalParagraphInTopToBottomOrder() {
        val first = DetectedPdfWord(
            text = "This", bounds = android.graphics.RectF(10f, 10f, 35f, 24f), pageIndex = 0
        )
        val second = DetectedPdfWord(
            text = "is", bounds = android.graphics.RectF(45f, 10f, 58f, 24f), pageIndex = 0
        )
        val third = DetectedPdfWord(
            text = "normal", bounds = android.graphics.RectF(80f, 10f, 125f, 24f), pageIndex = 0
        )
        val fourth = DetectedPdfWord(
            text = "paragraph", bounds = android.graphics.RectF(10f, 32f, 75f, 46f), pageIndex = 0
        )
        val fifth = DetectedPdfWord(
            text = "continues", bounds = android.graphics.RectF(85f, 32f, 150f, 46f), pageIndex = 0
        )
        val words = listOf(fifth, third, first, fourth, second)

        assertEquals(
            listOf("This", "is", "normal", "paragraph", "continues"),
            PdfTextExtractionEngine.getWordsInRange(first, fifth, words).map { it.text }
        )
    }

    @Test
    fun narrowColumnRangeSelectionIsStableWhenSelectedInReverse() {
        val leftTop = DetectedPdfWord(
            text = "LeftTop", bounds = android.graphics.RectF(10f, 10f, 43f, 24f), pageIndex = 0
        )
        val leftBottom = DetectedPdfWord(
            text = "LeftBottom", bounds = android.graphics.RectF(10f, 32f, 68f, 46f), pageIndex = 0
        )
        val rightTop = DetectedPdfWord(
            text = "RightTop", bounds = android.graphics.RectF(90f, 10f, 135f, 24f), pageIndex = 0
        )
        val rightBottom = DetectedPdfWord(
            text = "RightBottom", bounds = android.graphics.RectF(90f, 32f, 152f, 46f), pageIndex = 0
        )

        assertEquals(
            listOf("LeftTop", "LeftBottom", "RightTop", "RightBottom"),
            PdfTextExtractionEngine.getWordsInRange(
                rightBottom, leftTop, listOf(rightBottom, rightTop, leftBottom, leftTop)
            ).map { it.text }
        )
    }

    @Test
    fun returnsNoFabricatedWordsForBlankPdfPage() {
        runBlocking {
            val blank = File(context.cacheDir, "blank-text-extraction-test.pdf")
            PDDocument().use { document ->
                document.addPage(PDPage(PDRectangle(420f, 600f)))
                document.save(blank)
            }

            val words = PdfTextExtractionEngine.extractWordsFromPage(
                context = context,
                pageBitmap = null,
                pageIndex = 0,
                pageWidthPt = 420,
                pageHeightPt = 600,
                sourceUri = Uri.fromFile(blank)
            )

            assertTrue("A blank PDF page must return an empty result, not demo text.", words.isEmpty())
            blank.delete()
        }
    }

    @Test
    fun invalidPageIndexReturnsNoText() {
        runBlocking {
            val words = PdfTextExtractionEngine.extractWordsFromPage(
                context = context,
                pageBitmap = null,
                pageIndex = 4,
                pageWidthPt = 420,
                pageHeightPt = 600,
                sourceUri = Uri.fromFile(source)
            )
            assertEquals(0, words.size)
        }
    }

    @Test
    fun rangeSelectionKeepsTwoColumnReadingOrder() {
        val leftTop = DetectedPdfWord(
            text = "LeftTop", bounds = android.graphics.RectF(10f, 10f, 55f, 24f), pageIndex = 0
        )
        val leftBottom = DetectedPdfWord(
            text = "LeftBottom", bounds = android.graphics.RectF(10f, 32f, 70f, 46f), pageIndex = 0
        )
        val rightTop = DetectedPdfWord(
            text = "RightTop", bounds = android.graphics.RectF(220f, 10f, 275f, 24f), pageIndex = 0
        )
        val rightBottom = DetectedPdfWord(
            text = "RightBottom", bounds = android.graphics.RectF(220f, 32f, 290f, 46f), pageIndex = 0
        )

        assertEquals(
            listOf("LeftTop", "LeftBottom", "RightTop", "RightBottom"),
            PdfTextExtractionEngine.getWordsInRange(
                leftTop, rightBottom, listOf(rightBottom, rightTop, leftBottom, leftTop)
            ).map { it.text }
        )
    }


    @Test
    fun rangeSelectionKeepsReadingOrderForCloselySpacedColumns() {
        val leftTop = DetectedPdfWord(
            text = "LeftTop", bounds = android.graphics.RectF(10f, 10f, 43f, 24f), pageIndex = 0
        )
        val leftBottom = DetectedPdfWord(
            text = "LeftBottom", bounds = android.graphics.RectF(10f, 32f, 68f, 46f), pageIndex = 0
        )
        val rightTop = DetectedPdfWord(
            text = "RightTop", bounds = android.graphics.RectF(115f, 10f, 160f, 24f), pageIndex = 0
        )
        val rightBottom = DetectedPdfWord(
            text = "RightBottom", bounds = android.graphics.RectF(115f, 32f, 177f, 46f), pageIndex = 0
        )

        assertEquals(
            listOf("LeftTop", "LeftBottom", "RightTop", "RightBottom"),
            PdfTextExtractionEngine.getWordsInRange(
                leftTop, rightBottom, listOf(rightBottom, rightTop, leftBottom, leftTop)
            ).map { it.text }
        )
    }


    @Test
    fun rangeSelectionKeepsReadingOrderWithNarrowColumnGutter() {
        val leftTop = DetectedPdfWord(
            text = "LeftTop", bounds = android.graphics.RectF(10f, 10f, 43f, 24f), pageIndex = 0
        )
        val leftBottom = DetectedPdfWord(
            text = "LeftBottom", bounds = android.graphics.RectF(10f, 32f, 68f, 46f), pageIndex = 0
        )
        val rightTop = DetectedPdfWord(
            text = "RightTop", bounds = android.graphics.RectF(90f, 10f, 135f, 24f), pageIndex = 0
        )
        val rightBottom = DetectedPdfWord(
            text = "RightBottom", bounds = android.graphics.RectF(90f, 32f, 152f, 46f), pageIndex = 0
        )

        assertEquals(
            listOf("LeftTop", "LeftBottom", "RightTop", "RightBottom"),
            PdfTextExtractionEngine.getWordsInRange(
                leftTop, rightBottom, listOf(rightBottom, rightTop, leftBottom, leftTop)
            ).map { it.text }
        )
    }


    private fun glyph(text: String, left: Float, baseline: Float = 24f, width: Float = 7f) =
        PdfTextExtractionEngine.GlyphBox(
            text = text, left = left, top = baseline - 12f, right = left + width,
            bottom = baseline, baseline = baseline, fontSizePt = 12f
        )

    @Test
    fun glyphGroupingSplitsWordsAtHorizontalGapsWithoutEncodedSpaces() {
        // "Hello" and "World" with no space glyph, only a space-sized gap;
        // plus a far column on the same baseline. All three used to merge.
        val glyphs = mutableListOf<PdfTextExtractionEngine.GlyphBox>()
        "Hello".forEachIndexed { i, ch -> glyphs += glyph(ch.toString(), i * 7f) }
        "World".forEachIndexed { i, ch -> glyphs += glyph(ch.toString(), 42f + i * 7f) }
        "Right".forEachIndexed { i, ch -> glyphs += glyph(ch.toString(), 220f + i * 7f) }

        val words = PdfTextExtractionEngine.groupGlyphsIntoWords(glyphs, 0)

        assertEquals(listOf("Hello", "World", "Right"), words.map { it.text })
    }

    @Test
    fun glyphGroupingKeepsContiguousLettersAsOneWord() {
        val glyphs = "Habib".mapIndexed { i, ch -> glyph(ch.toString(), i * 7f) }
        val words = PdfTextExtractionEngine.groupGlyphsIntoWords(glyphs, 0)
        assertEquals(listOf("Habib"), words.map { it.text })
    }

    @Test
    fun glyphGroupingOrdersArabicRunsRightToLeftInLogicalOrder() {
        // Logical text: "\u0633\u0644\u0627\u0645 \u0639\u0627\u0644\u0645" (two Arabic words).
        // On the page the first word is rightmost and each word's glyphs run
        // right-to-left, so visual left-to-right glyph order is reversed.
        val firstWordVisual = listOf("\u0645", "\u0627", "\u0644", "\u0633")
        val secondWordVisual = listOf("\u0645", "\u0644", "\u0627", "\u0639")
        val glyphs = mutableListOf<PdfTextExtractionEngine.GlyphBox>()
        secondWordVisual.forEachIndexed { i, ch -> glyphs += glyph(ch, 40f + i * 10f, width = 9f) }
        firstWordVisual.forEachIndexed { i, ch -> glyphs += glyph(ch, 100f + i * 10f, width = 9f) }

        val words = PdfTextExtractionEngine.groupGlyphsIntoWords(glyphs, 0)

        assertEquals(
            listOf("\u0633\u0644\u0627\u0645", "\u0639\u0627\u0644\u0645"),
            words.map { it.text }
        )
        // Range selection over the same words keeps RTL reading order.
        assertEquals(
            words.map { it.text },
            PdfTextExtractionEngine.getWordsInRange(words[1], words[0], words).map { it.text }
        )
    }

    @Test
    fun nativeTextSufficiencyThresholdControlsOcrSkip() {
        fun words(count: Int, text: String) = (0 until count).map {
            DetectedPdfWord(
                text = text,
                bounds = android.graphics.RectF(it * 10f, 0f, it * 10f + 8f, 12f),
                pageIndex = 0
            )
        }
        assertFalse(PdfTextExtractionEngine.nativeTextIsSufficient(words(24, "abcdef")))
        assertFalse(PdfTextExtractionEngine.nativeTextIsSufficient(words(25, "a")))
        assertTrue(PdfTextExtractionEngine.nativeTextIsSufficient(words(25, "abcdef")))
        assertFalse(PdfTextExtractionEngine.nativeTextIsSufficient(emptyList()))
    }

    @Test
    fun detailedExtractionSurfacesParseErrorInsteadOfEmptyPage() {
        val corrupt = File(context.cacheDir, "corrupt-text-extraction-test.pdf")
        corrupt.writeBytes("this is not a pdf".toByteArray())
        runBlocking {
            val result = PdfTextExtractionEngine.extractWordsFromPageDetailed(
                context = context, pageBitmap = null, pageIndex = 0,
                pageWidthPt = 420, pageHeightPt = 600, sourceUri = Uri.fromFile(corrupt)
            )
            assertTrue(result.words.isEmpty())
            assertNotNull("Corrupt PDFs must surface a parse error", result.nativeParseError)
        }
        corrupt.delete()
    }

    @Test
    fun detailedExtractionReportsNoErrorForGenuinelyBlankPage() {
        val blank = File(context.cacheDir, "blank-detailed-extraction-test.pdf")
        PDDocument().use { document ->
            document.addPage(PDPage(PDRectangle(420f, 600f)))
            document.save(blank)
        }
        runBlocking {
            val result = PdfTextExtractionEngine.extractWordsFromPageDetailed(
                context = context, pageBitmap = null, pageIndex = 0,
                pageWidthPt = 420, pageHeightPt = 600, sourceUri = Uri.fromFile(blank)
            )
            assertTrue(result.words.isEmpty())
            assertNull(result.nativeParseError)
            assertNull(result.ocrError)
        }
        blank.delete()
    }

    @Test
    fun ocrIsSkippedWhenNativeTextLayerIsComplete() {
        val rich = File(context.cacheDir, "rich-native-text-test.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(612f, 792f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 720f)
                // Three lines that fit the page width: a single 30-word line
                // would run far past the CropBox, and glyphs outside the
                // visible page must not be what makes the native layer
                // count as "sufficient" for skipping OCR.
                stream.showText((1..10).joinToString(" ") { "word$it" })
                stream.newLineAtOffset(0f, -20f)
                stream.showText((11..20).joinToString(" ") { "word$it" })
                stream.newLineAtOffset(0f, -20f)
                stream.showText((21..30).joinToString(" ") { "word$it" })
                stream.endText()
            }
            document.save(rich)
        }
        val bitmap = android.graphics.Bitmap.createBitmap(
            100, 100, android.graphics.Bitmap.Config.ARGB_8888
        )
        runBlocking {
            val result = PdfTextExtractionEngine.extractWordsFromPageDetailed(
                context = context, pageBitmap = bitmap, pageIndex = 0,
                pageWidthPt = 612, pageHeightPt = 792, sourceUri = Uri.fromFile(rich)
            )
            assertTrue(result.words.size >= 25)
            assertTrue("No OCR words should be merged in", result.words.none { it.isOcr })
            assertNull(result.ocrError)
        }
        bitmap.recycle()
        rich.delete()
    }

    @Test
    fun multiLineSelectionRedactsPerLineNotOneUnionBox() {
        fun word(text: String, left: Float, top: Float, right: Float) = DetectedPdfWord(
            text = text,
            bounds = android.graphics.RectF(left, top, right, top + 14f),
            pageIndex = 0, isOcr = true
        )
        val selected = listOf(
            word("first", 10f, 10f, 40f),
            word("line", 45f, 10f, 75f),
            word("second", 10f, 40f, 55f)
        )
        val boxes = PdfTextExtractionEngine.selectionRedactionBoxes(selected)
        assertEquals(2, boxes.size)
        assertEquals(24f, boxes[0].bottom, 0.01f)
        assertEquals(40f, boxes[1].top, 0.01f)
        // Nothing between the lines (y=30) may be covered.
        assertTrue(boxes.none { it.top <= 30f && it.bottom >= 30f })

        // Disjoint selections on one line stay separate boxes too.
        val disjoint = PdfTextExtractionEngine.selectionRedactionBoxes(
            listOf(word("left", 10f, 10f, 40f), word("right", 220f, 10f, 260f))
        )
        assertEquals(2, disjoint.size)
        assertTrue(disjoint.none { it.left < 100f && it.right > 100f })
    }


}
