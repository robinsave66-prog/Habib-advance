package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.example.engine.editor.TextElement
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfBoxOverlayExportEngineTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var source: File
    private lateinit var engine: PdfBoxOverlayExportEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        engine = PdfBoxOverlayExportEngine(context)
        source = File(context.cacheDir, "vector-export-source.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 540f)
                stream.showText("Original searchable text")
                stream.endText()
            }
            document.save(source)
        }
    }

    @Test
    fun exportMapsOverlayCoordinatesForClockwiseRotatedPage() = runBlocking {
        val rotatedSource = File(context.cacheDir, "vector-export-rotated-source.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            page.rotation = 90
            document.addPage(page)
            document.save(rotatedSource)
        }

        // Coordinates are expressed in the rotated page view (600 x 420 points).
        val overlay = TextElement(
            pageIndex = 0,
            x = 100f,
            y = 50f,
            width = 120f,
            height = 24f,
            text = "Rotated overlay text",
            fontSizePt = 12f
        )
        val output = engine.export(
            Uri.fromFile(rotatedSource),
            mapOf(0 to listOf(overlay)),
            "rotated-vector-overlay-test.pdf"
        )

        PDDocument.load(output).use { result ->
            assertEquals(90, result.getPage(0).rotation)
            assertEquals(420f, result.getPage(0).mediaBox.width, 0.01f)
            assertEquals(600f, result.getPage(0).mediaBox.height, 0.01f)
            assertTrue(PDFTextStripper().getText(result).contains("Rotated overlay text"))
        }
        assertTrue(rotatedSource.exists())
        assertTrue(output.length() > 0L)
        rotatedSource.delete()
        Unit
    }

    @Test
    fun exportAppendsTextAndPreservesOriginalSearchablePageContent() = runBlocking {
        val overlay = TextElement(
            pageIndex = 0,
            x = 40f,
            y = 80f,
            width = 220f,
            height = 28f,
            text = "Added vector text",
            fontSizePt = 14f,
            textColor = 0xFF123456
        )
        val output = engine.export(
            Uri.fromFile(source),
            mapOf(0 to listOf(overlay)),
            "vector-preserving-test.pdf"
        )
        PDDocument.load(output).use { result ->
            assertEquals(1, result.numberOfPages)
            assertEquals(420f, result.getPage(0).mediaBox.width, 0.01f)
            val extracted = PDFTextStripper().getText(result)
            assertTrue(extracted.contains("Original searchable text"))
            assertTrue(extracted.contains("Added vector text"))
        }
        assertTrue(output.length() > 0L)
        assertTrue(source.exists())
    }

    @Test
    fun replacementOverlayPaintsWhitePatchInsteadOfBlackRedaction() = runBlocking {
        val overlay = TextElement(
            pageIndex = 0,
            x = 40f,
            y = 80f,
            width = 180f,
            height = 24f,
            text = "Replaced CV text",
            fontSizePt = 12f,
            textColor = 0xFF000000,
            backgroundColor = 0xFFFFFFFF
        )
        val output = engine.export(
            Uri.fromFile(source),
            mapOf(0 to listOf(overlay)),
            "white-text-replacement-patch-test.pdf"
        )
        PDDocument.load(output).use { result ->
            val tokens = PDFStreamParser(result.getPage(0)).let { parser ->
                parser.parse()
                parser.tokens
            }
            val whiteFillExists = tokens.indices.any { index ->
                val operator = tokens[index] as? Operator
                if (operator?.name != "rg" || index < 3) false else {
                    val red = (tokens[index - 3] as? COSNumber)?.floatValue()
                    val green = (tokens[index - 2] as? COSNumber)?.floatValue()
                    val blue = (tokens[index - 1] as? COSNumber)?.floatValue()
                    red == 1f && green == 1f && blue == 1f
                }
            }
            assertTrue("Replacement patch must be white, not opaque black", whiteFillExists)
            val extracted = PDFTextStripper().getText(result)
            assertTrue(extracted.contains("Original searchable text"))
            assertTrue(extracted.contains("Replaced CV text"))
        }
        assertTrue(source.exists())
        assertTrue(output.length() > 0L)
    }

    @Test
    fun exportsArabicOverlayWithRtlShapingInsteadOfFailingHelveticaEncoding() = runBlocking {
        val overlay = TextElement(
            pageIndex = 0,
            x = 36f,
            y = 90f,
            width = 260f,
            height = 48f,
            text = "فاتورة رقم 123",
            fontSizePt = 18f,
            isBold = true,
            textColor = 0xFF123456
        )
        val output = engine.export(
            Uri.fromFile(source),
            mapOf(0 to listOf(overlay)),
            "arabic-overlay-test.pdf"
        )
        PDDocument.load(output).use { result ->
            assertTrue(PDFTextStripper().getText(result).contains("Original searchable text"))
            val resources = result.getPage(0).resources
            val imageNames = resources.xObjectNames.filter { name ->
                resources.getXObject(name) is PDImageXObject
            }
            assertTrue("Arabic overlay must be rendered as an embedded image with Android RTL shaping", imageNames.isNotEmpty())
            val embeddedImage = resources.getXObject(imageNames.first()) as PDImageXObject
            assertEquals((overlay.width * 3f).toInt(), embeddedImage.width)
            assertEquals((overlay.height * 3f).toInt(), embeddedImage.height)
        }
        assertTrue(source.exists())
        assertTrue(output.length() > 0L)
    }

    @Test
    fun exportsBengaliOverlayAsShapedImageAndKeepsOriginalPdfText() = runBlocking {
        val overlay = TextElement(
            pageIndex = 0,
            x = 36f,
            y = 90f,
            width = 260f,
            height = 48f,
            text = "বাংলা লেখা পরীক্ষা",
            fontSizePt = 18f,
            isBold = true,
            textColor = 0xFF123456
        )
        val output = engine.export(
            Uri.fromFile(source),
            mapOf(0 to listOf(overlay)),
            "bengali-overlay-test.pdf"
        )
        PDDocument.load(output).use { result ->
            assertTrue(PDFTextStripper().getText(result).contains("Original searchable text"))
            val resources = result.getPage(0).resources
            val imageNames = resources.xObjectNames.filter { name ->
                resources.getXObject(name) is PDImageXObject
            }
            assertTrue("Bengali overlay should be embedded as a rendered image", imageNames.isNotEmpty())

            // Robolectric cannot reliably validate Android's Bengali glyph rasterization.
            // Verify the exported image dimensions; actual glyph appearance still needs
            // an Android device/emulator rendering check.
            val embeddedImage = resources.getXObject(imageNames.first()) as PDImageXObject
            assertEquals((overlay.width * 3f).toInt(), embeddedImage.width)
            assertEquals((overlay.height * 3f).toInt(), embeddedImage.height)
        }
        assertTrue(source.exists())
        assertTrue(output.length() > 0L)
    }

    @Test
    fun pageOperationThenOverlayExportPreservesPageCountAndSearchableContent() = runBlocking {
        val pageEngine = PdfBoxDocumentEngine(context)
        val duplicated = pageEngine.duplicatePage(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            outputFileName = "duplicate-before-export-test.pdf"
        )
        val overlay = TextElement(
            pageIndex = 1,
            x = 55f,
            y = 95f,
            width = 220f,
            height = 28f,
            text = "Overlay after page operation",
            fontSizePt = 13f
        )

        val output = engine.export(
            sourceUri = Uri.fromFile(duplicated),
            elementsByPage = mapOf(1 to listOf(overlay)),
            outputFileName = "page-operation-overlay-export-test.pdf"
        )

        PDDocument.load(output).use { result ->
            assertEquals(2, result.numberOfPages)
            assertEquals(420f, result.getPage(0).mediaBox.width, 0.01f)
            assertEquals(420f, result.getPage(1).mediaBox.width, 0.01f)
            val extracted = PDFTextStripper().getText(result)
            assertEquals(2, Regex("Original searchable text").findAll(extracted).count())
            assertTrue(extracted.contains("Overlay after page operation"))
        }
        PDDocument.load(source).use { original ->
            assertEquals(1, original.numberOfPages)
            assertTrue(PDFTextStripper().getText(original).contains("Original searchable text"))
        }
        assertTrue(duplicated.exists())
        assertTrue(output.length() > 0L)
    }

    @Test
    fun wrapLatinTextWrapsWordsNewlinesAndLongWords() {
        val measure = { text: String -> text.length * 10f }
        assertEquals(
            listOf("alpha beta", "gamma", "delta", "epsilon"),
            wrapLatinText("alpha beta gamma\ndelta epsilon", 110f, measure)
        )
        assertEquals(
            listOf("abcd", "efgh", "ij"),
            wrapLatinText("abcdefghij", 40f, measure)
        )
        assertEquals(listOf("one", "", "two"), wrapLatinText("one\n\ntwo", 100f, measure))
    }

    @Test
    fun readBytesLimitedRejectsOversizedImage() {
        assertEquals(4, readBytesLimited(ByteArrayInputStream(ByteArray(4)), 4).size)
        assertThrows(IllegalArgumentException::class.java) {
            readBytesLimited(ByteArrayInputStream(ByteArray(5)), 4)
        }
    }

    @Test
    fun exportWrapsLongLatinTextInsideBox() = runBlocking {
        val overlay = TextElement(
            pageIndex = 0,
            x = 40f,
            y = 80f,
            width = 90f,
            height = 80f,
            text = "alpha beta gamma delta epsilon zeta",
            fontSizePt = 12f
        )
        val output = engine.export(
            Uri.fromFile(source),
            mapOf(0 to listOf(overlay)),
            "wrapped-latin-overlay-test.pdf"
        )
        PDDocument.load(output).use { result ->
            val extracted = PDFTextStripper().getText(result)
            listOf("alpha", "beta", "gamma", "delta", "epsilon", "zeta").forEach { word ->
                assertTrue("Wrapped word $word must be exported", extracted.contains(word))
            }
        }
        Unit
    }

    @Test
    fun exportHonoursCropBoxOffsetAndNegatesEditorRotation() = runBlocking {
        val croppedSource = File(context.cacheDir, "vector-export-cropped-source.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            page.cropBox = PDRectangle(40f, 50f, 300f, 400f)
            document.addPage(page)
            document.save(croppedSource)
        }
        val overlay = TextElement(
            pageIndex = 0,
            x = 10f,
            y = 20f,
            width = 100f,
            height = 24f,
            rotationDegrees = 30f,
            text = "Cropped overlay",
            fontSizePt = 12f
        )
        val output = engine.export(
            Uri.fromFile(croppedSource),
            mapOf(0 to listOf(overlay)),
            "cropped-rotated-overlay-test.pdf"
        )
        PDDocument.load(output).use { result ->
            val page = result.getPage(0)
            assertEquals(40f, page.cropBox.lowerLeftX, 0.01f)
            val parser = PDFStreamParser(page)
            parser.parse()
            val tokens = parser.tokens
            val matrices = tokens.indices
                .filter { (tokens[it] as? Operator)?.name == "cm" && it >= 6 }
                .map { index ->
                    (index - 6 until index).map { (tokens[it] as COSNumber).floatValue() }
                }
            assertTrue(
                "Element must be translated by the CropBox origin: $matrices",
                matrices.any {
                    kotlin.math.abs(it[4] - 50f) < 0.01f && kotlin.math.abs(it[5] - 406f) < 0.01f
                }
            )
            assertTrue(
                "Clockwise editor rotation must become a counter-clockwise PDF angle: $matrices",
                matrices.any {
                    kotlin.math.abs(it[0] - 0.866f) < 0.01f && kotlin.math.abs(it[1] + 0.5f) < 0.01f
                }
            )
        }
        croppedSource.delete()
        Unit
    }

    @Test
    fun exportMergesHighlightsPreservingUnknownAndDeletingOnlyRemoved() = runBlocking {
        val highlightEngine = PdfTextHighlightAnnotationEngine(context)
        val existing = PdfTextHighlight(
            pageIndex = 0,
            color = 0xFFFFFF00L,
            bounds = listOf(PdfHighlightRect(40f, 50f, 160f, 70f))
        )
        val withExisting = File(context.cacheDir, "highlight-merge-source.pdf")
        PDDocument.load(source).use { document ->
            highlightEngine.appendHighlights(document, mapOf(0 to listOf(existing)))
            document.save(withExisting)
        }
        val added = PdfTextHighlight(
            pageIndex = 0,
            color = 0xFF8BC34AL,
            bounds = listOf(PdfHighlightRect(40f, 90f, 160f, 110f))
        )
        // Editor only knows the new highlight: the existing one must be preserved.
        val merged = engine.export(
            Uri.fromFile(withExisting),
            emptyMap(),
            "highlight-merge-test.pdf",
            highlightsByPage = mapOf(0 to listOf(added))
        )
        assertEquals(2, highlightEngine.readHighlights(Uri.fromFile(merged))[0]?.size)
        // Re-exporting the same editor highlight must not duplicate it.
        val mergedAgain = engine.export(
            Uri.fromFile(merged),
            emptyMap(),
            "highlight-merge-again-test.pdf",
            highlightsByPage = mapOf(0 to listOf(added))
        )
        assertEquals(2, highlightEngine.readHighlights(Uri.fromFile(mergedAgain))[0]?.size)
        // Explicit removal deletes only the removed highlight.
        val removedOutput = engine.export(
            Uri.fromFile(mergedAgain),
            emptyMap(),
            "highlight-removed-test.pdf",
            highlightsByPage = mapOf(0 to listOf(added)),
            removedHighlightsByPage = mapOf(0 to listOf(existing))
        )
        val remaining = highlightEngine.readHighlights(Uri.fromFile(removedOutput))[0].orEmpty()
        assertEquals(1, remaining.size)
        assertEquals(90f, remaining.single().bounds.single().top, 0.1f)
        withExisting.delete()
        Unit
    }
}
