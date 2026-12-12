package com.example.engine.pdfbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfSecureRedactionEngineTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: PdfSecureRedactionEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        engine = PdfSecureRedactionEngine(context)
    }

    @Test
    fun redactionPaintsOpaqueBlackPixelsAndExpandsBeyondSelectedBounds() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            engine.applyRedactionRectangles(bitmap, listOf(RectF(20f, 20f, 40f, 40f)), 100f, 100f)
            assertEquals(Color.BLACK, bitmap.getPixel(18, 18))
            assertEquals(Color.BLACK, bitmap.getPixel(41, 41))
            assertEquals(Color.WHITE, bitmap.getPixel(17, 17))
            assertEquals(Color.WHITE, bitmap.getPixel(42, 42))
            assertEquals(Color.WHITE, bitmap.getPixel(10, 10))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun scannedTextReplacementCanPaintOpaqueWhiteWithoutChangingOutsidePixels() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.BLACK)
            engine.applyRedactionRectangles(
                bitmap = bitmap,
                rectanglesInPoints = listOf(RectF(20f, 20f, 40f, 40f)),
                pageWidthPoints = 100f,
                pageHeightPoints = 100f,
                fillColor = Color.WHITE
            )
            assertEquals(Color.WHITE, bitmap.getPixel(20, 20))
            assertEquals(Color.WHITE, bitmap.getPixel(40, 40))
            assertEquals(Color.BLACK, bitmap.getPixel(10, 10))
            assertEquals(Color.BLACK, bitmap.getPixel(50, 50))
        } finally {
            bitmap.recycle()
        }
    }


    @Test
    fun backgroundReconstructionFollowsSmoothGradientAndLeavesOutsidePixelsUntouched() {
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until bitmap.height) {
                val row = IntArray(bitmap.width) { x ->
                    val value = (80 + x + y).coerceAtMost(255)
                    Color.rgb(value, value, value)
                }
                bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
            val expected = bitmap.getPixel(60, 60)
            engine.reconstructBackgroundAroundText(
                bitmap, listOf(RectF(40f, 40f, 80f, 80f)), 120f, 120f, expansionPoints = 0f
            )
            val actual = bitmap.getPixel(60, 60)
            assertTrue("Reconstructed smooth background should be close to original gradient",
                kotlin.math.abs(Color.red(actual) - Color.red(expected)) <= 5)
            assertEquals(Color.rgb(100, 100, 100), bitmap.getPixel(10, 10))
        } finally {
            bitmap.recycle()
        }
    }


    @Test
    fun backgroundReconstructionPreservesHorizontalRuleAcrossDeletedArea() {
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            for (x in 0 until bitmap.width) bitmap.setPixel(x, 60, Color.BLACK)
            engine.reconstructBackgroundAroundText(
                bitmap, listOf(RectF(40f, 50f, 80f, 70f)), 120f, 120f, expansionPoints = 0f
            )
            assertEquals("Horizontal rule should continue through the reconstructed area", Color.BLACK, bitmap.getPixel(60, 60))
            assertEquals(Color.WHITE, bitmap.getPixel(60, 55))
            assertEquals(Color.BLACK, bitmap.getPixel(20, 60))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun backgroundReconstructionPreservesVerticalRuleAcrossDeletedArea() {
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            for (y in 0 until bitmap.height) bitmap.setPixel(60, y, Color.BLACK)
            engine.reconstructBackgroundAroundText(
                bitmap, listOf(RectF(50f, 40f, 70f, 80f)), 120f, 120f, expansionPoints = 0f
            )
            assertEquals("Vertical rule should continue through the reconstructed area", Color.BLACK, bitmap.getPixel(60, 60))
            assertEquals(Color.WHITE, bitmap.getPixel(55, 60))
            assertEquals(Color.BLACK, bitmap.getPixel(60, 20))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun complexPatternedBackgroundIsRejectedWithoutChangingPixels() {
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        try {
            for (y in 0 until bitmap.height) {
                val row = IntArray(bitmap.width) { x ->
                    if ((x + y) % 2 == 0) Color.BLACK else Color.WHITE
                }
                bitmap.setPixels(row, 0, row.size, 0, y, row.size, 1)
            }
            val before = bitmap.getPixel(60, 60)
            val error = runCatching {
                engine.reconstructBackgroundAroundText(
                    bitmap, listOf(RectF(40f, 40f, 80f, 80f)), 120f, 120f, expansionPoints = 0f
                )
            }.exceptionOrNull()
            assertTrue("Detailed texture must be rejected instead of blurred", error is IllegalArgumentException)
            assertEquals("A rejected reconstruction must not alter the selected pixels", before, bitmap.getPixel(60, 60))
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun replacingOneRasterizedPagePreservesUntouchedNativePageText() {
        val output = File(context.cacheDir, "secure-redaction-preserve-pages-test.pdf")
        val bitmap = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            PDDocument().use { document ->
                val editedPage = PDPage(PDRectangle(120f, 160f))
                document.addPage(editedPage)
                PDPageContentStream(document, editedPage).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 12f)
                    stream.newLineAtOffset(10f, 80f)
                    stream.showText("REMOVE THIS TEXT")
                    stream.endText()
                }
                val untouchedPage = PDPage(PDRectangle(120f, 160f))
                document.addPage(untouchedPage)
                PDPageContentStream(document, untouchedPage).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 12f)
                    stream.newLineAtOffset(10f, 80f)
                    stream.showText("KEEP THIS TEXT")
                    stream.endText()
                }
                engine.replacePageWithRasterizedImage(document, editedPage, bitmap, 120f, 160f)
                document.save(output)
            }
            PDDocument.load(output).use { result ->
                assertEquals(2, result.numberOfPages)
                val text = PDFTextStripper().getText(result)
                assertTrue("Edited page text must be removed", !text.contains("REMOVE THIS TEXT"))
                assertTrue("Untouched page text must remain searchable", text.contains("KEEP THIS TEXT"))
                val resources = result.getPage(0).resources
                assertTrue("Edited page must contain a raster image",
                    resources.xObjectNames.any { resources.getXObject(it) is com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject })
            }
        } finally {
            bitmap.recycle()
            output.delete()
        }
    }

    @Test
    fun rasterizedReplacementMapsDisplayImageIntoRotatedCroppedPage() {
        val output = File(context.cacheDir, "secure-redaction-rotated-crop-test.pdf")
        // Display size of a 200x250 CropBox at rotation 90 is 250x200.
        val bitmap = Bitmap.createBitmap(250, 200, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.WHITE)
            PDDocument().use { document ->
                val page = PDPage(PDRectangle(300f, 400f))
                page.cropBox = PDRectangle(50f, 60f, 200f, 250f)
                page.rotation = 90
                document.addPage(page)
                engine.replacePageWithRasterizedImage(document, page, bitmap, 250f, 200f)
                document.save(output)
            }
            PDDocument.load(output).use { result ->
                val page = result.getPage(0)
                assertEquals(90, page.rotation)
                assertEquals(50f, page.cropBox.lowerLeftX, 0.01f)
                assertEquals(60f, page.cropBox.lowerLeftY, 0.01f)
                val parser = PDFStreamParser(page)
                parser.parse()
                val tokens = parser.tokens
                val cmIndex = tokens.indexOfFirst { (it as? Operator)?.name == "cm" }
                assertTrue("Replacement image must be placed with a transform", cmIndex >= 6)
                val values = (cmIndex - 6 until cmIndex).map {
                    (tokens[it] as COSNumber).floatValue()
                }
                // (s,t) -> (cropX + cropWidth - t, cropY + s): undoing the clockwise
                // page rotation and honouring the CropBox origin.
                assertEquals(listOf(0f, 1f, -1f, 0f, 250f, 60f), values)
            }
        } finally {
            bitmap.recycle()
            output.delete()
        }
    }

    @Test
    fun hiddenTextOnUntouchedPagesIsDetectedForWarning() {
        PDDocument().use { document ->
            val visible = PDPage(PDRectangle(300f, 400f))
            document.addPage(visible)
            PDPageContentStream(document, visible).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 200f)
                stream.showText("VISIBLE TEXT")
                stream.endText()
            }
            val hidden = PDPage(PDRectangle(300f, 400f))
            document.addPage(hidden)
            PDPageContentStream(document, hidden).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 200f)
                // Rendering mode 3: invisible but extractable.
                stream.appendRawCommands("3 Tr ")
                stream.showText("HIDDEN TEXT")
                stream.endText()
            }
            assertEquals(listOf(2), engine.pagesWithHiddenText(document, listOf(0, 1)))
        }
    }
}
