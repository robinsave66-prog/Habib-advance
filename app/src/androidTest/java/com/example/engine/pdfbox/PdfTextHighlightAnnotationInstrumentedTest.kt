package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfTextHighlightAnnotationInstrumentedTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: PdfTextHighlightAnnotationEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        engine = PdfTextHighlightAnnotationEngine(context)
    }

    @Test
    fun coloredMultiLineHighlightSurvivesSaveAndReopenWithoutFlatteningText() = runBlocking {
        val source = File(context.cacheDir, "highlight-source-${System.nanoTime()}.pdf")
        val output = File(context.cacheDir, "highlight-output-${System.nanoTime()}.pdf")
        try {
            PDDocument().use { document ->
                val page = PDPage(PDRectangle(300f, 240f))
                document.addPage(page)
                PDPageContentStream(document, page).use { stream ->
                    stream.beginText()
                    stream.setFont(PDType1Font.HELVETICA, 14f)
                    stream.newLineAtOffset(20f, 200f)
                    stream.showText("Keep this searchable")
                    stream.endText()
                }
                document.save(source)
            }

            val expectedColor = 0xFFFFEB3BL
            val mark = PdfTextHighlight(
                pageIndex = 0,
                color = expectedColor,
                opacity = 0.42f,
                bounds = listOf(
                    PdfHighlightRect(20f, 28f, 112f, 48f),
                    PdfHighlightRect(20f, 52f, 86f, 72f)
                )
            )
            PDDocument.load(source).use { document ->
                engine.appendHighlights(document, mapOf(0 to listOf(mark)))
                document.save(output)
            }

            PDDocument.load(output).use { reopened ->
                val extracted = PDFTextStripper().getText(reopened)
                assertTrue("The original text must remain searchable", extracted.contains("Keep this searchable"))
                val annotations = reopened.getPage(0).annotations
                    .filterIsInstance<PDAnnotationTextMarkup>()
                    .filter { it.subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT }
                assertEquals(1, annotations.size)
                assertEquals(16, annotations.single().quadPoints.size)
                assertEquals(0.42f, annotations.single().constantOpacity, 0.01f)
                assertEquals(1f, annotations.single().color.components[0], 0.01f)
                assertEquals(0.92f, annotations.single().color.components[1], 0.02f)
            }

            val loaded = engine.readHighlights(Uri.fromFile(output))
            val restored = loaded[0]?.singleOrNull()
            assertTrue("Saved highlight should be readable after reopening", restored != null)
            assertEquals(2, restored!!.bounds.size)
            assertEquals(expectedColor, restored.color)
            assertEquals(20f, restored.bounds.first().left, 0.1f)

            // Re-applying editor-owned highlights replaces the previous set instead of duplicating it.
            PDDocument.load(output).use { document ->
                engine.appendHighlights(
                    document,
                    mapOf(0 to listOf(mark.copy(color = 0xFF8BC34AL)))
                )
                document.save(output)
            }
            PDDocument.load(output).use { reopened ->
                val annotations = reopened.getPage(0).annotations
                    .filterIsInstance<PDAnnotationTextMarkup>()
                    .filter { it.subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT }
                assertEquals(1, annotations.size)
                assertFalse(PDFTextStripper().getText(reopened).isBlank())
            }
        } finally {
            source.delete()
            output.delete()
        }
    }
}
