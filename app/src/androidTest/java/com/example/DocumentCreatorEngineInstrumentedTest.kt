package com.example

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.engine.editor.EditorElement
import com.example.engine.editor.ShapeElement
import com.example.engine.editor.ShapeType
import com.example.engine.editor.SignatureElement
import com.example.engine.editor.TextElement
import android.graphics.Bitmap
import android.graphics.Color
import com.example.feature.documentcreator.DocumentCreatorEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DocumentCreatorEngineInstrumentedTest {

    @Test
    fun compileMultiPageDocumentProducesTwoRenderablePages() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pageElements = mapOf(
            0 to listOf<EditorElement>(
                TextElement(
                    pageIndex = 0,
                    x = 40f,
                    y = 80f,
                    width = 220f,
                    height = 40f,
                    text = "Page 1 Multi-Page Content",
                    fontSizePt = 16f
                )
            ),
            1 to listOf<EditorElement>(
                TextElement(
                    pageIndex = 1,
                    x = 40f,
                    y = 80f,
                    width = 220f,
                    height = 40f,
                    text = "Page 2 Multi-Page Content",
                    fontSizePt = 16f
                )
            )
        )

        val file = DocumentCreatorEngine.compileMultiPageDocument(
            context = context,
            pageCount = 2,
            pageWidthPt = 595,
            pageHeightPt = 842,
            elementsByPage = pageElements,
            outputFileName = "Instrumented_Multi_Page_Document.pdf"
        )

        try {
            assertTrue(file.exists())
            assertTrue(file.length() > 0)
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    assertEquals(2, renderer.pageCount)
                    renderer.openPage(0).use { page ->
                        assertEquals(595, page.width)
                        assertEquals(842, page.height)
                    }
                    renderer.openPage(1).use { page ->
                        assertEquals(595, page.width)
                        assertEquals(842, page.height)
                    }
                }
            }
        } finally {
            file.delete()
        }
    }

    /**
     * Creator WYSIWYG: the chosen page background, oval shape, wrapped italic
     * text and normalized signature strokes must appear in the exported PDF
     * as previewed. Verified by rendering the exported page.
     */
    @Test
    fun compileExportsBackgroundOvalWrappedItalicAndNormalizedSignature() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pageElements = mapOf(
            0 to listOf<EditorElement>(
                ShapeElement(
                    pageIndex = 0, x = 40f, y = 40f, width = 200f, height = 80f,
                    shapeType = ShapeType.CIRCLE,
                    strokeColor = 0xFF0000FF, fillColor = 0xFF0000FF, strokeWidthPt = 2f
                ),
                TextElement(
                    pageIndex = 0, x = 40f, y = 160f, width = 180f, height = 24f,
                    text = "wrapped italic creator text flows onto more lines",
                    fontSizePt = 14f, isItalic = true, textColor = 0xFF000000,
                    backgroundColor = 0xFFFFFF00
                ),
                SignatureElement(
                    pageIndex = 0, x = 40f, y = 320f, width = 160f, height = 80f,
                    pathPoints = listOf(0f to 0f, 1f to 1f),
                    pathPointsNormalized = true,
                    inkColor = 0xFF000000, inkWidthPt = 3f
                )
            )
        )
        val file = DocumentCreatorEngine.compileMultiPageDocument(
            context = context,
            pageCount = 1,
            pageWidthPt = 595,
            pageHeightPt = 842,
            elementsByPage = pageElements,
            outputFileName = "Instrumented_Wysiwyg_Document.pdf",
            pageBackgroundColor = 0xFF00FF00
        )
        try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    renderer.openPage(0).use { page ->
                        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        // Page background is the chosen green, not white.
                        assertEquals(Color.GREEN, bitmap.getPixel(590, 830))
                        // Oval center is filled blue; its box corner stays background.
                        assertEquals(Color.BLUE, bitmap.getPixel(140, 80))
                        assertEquals(Color.GREEN, bitmap.getPixel(42, 42))
                        // Wrapped text background extends below the 24pt box
                        // (box bottom is y=184; wrapped lines grow past it).
                        var yellowBelowBox = false
                        for (x in 41..219) for (y in 190..230) {
                            if (bitmap.getPixel(x, y) == Color.YELLOW) yellowBelowBox = true
                        }
                        assertTrue("wrapped text background must grow below its box", yellowBelowBox)
                        // Normalized signature reaches the bottom-right of its box:
                        // a dark pixel exists near (195, 395).
                        var darkFound = false
                        for (x in 180..200) for (y in 380..400) {
                            if (bitmap.getPixel(x, y) == Color.BLACK) darkFound = true
                        }
                        assertTrue("normalized signature must scale to its box", darkFound)
                        bitmap.recycle()
                    }
                }
            }
        } finally {
            file.delete()
        }
        Unit
    }
}
