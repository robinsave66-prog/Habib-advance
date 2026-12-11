package com.example

import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.example.engine.editor.EditorElement
import com.example.engine.editor.TextElement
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
}
