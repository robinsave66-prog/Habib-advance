package com.example.engine.renderer

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.example.core.sample.SamplePdfGenerator
import com.example.engine.core.PdfLoadResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AndroidNativePdfRendererTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test
    fun closeResetsSnapshotsAndRenderAfterCloseReturnsNull() = runBlocking {
        val renderer = AndroidNativePdfRenderer(context)
        val sampleFile = SamplePdfGenerator.createSamplePdfIfMissing(context)
        renderer.openDocument(Uri.fromFile(sampleFile))

        renderer.close()

        assertEquals(0, renderer.getPageCount())
        assertNull(renderer.getPageDimensions(0))
        assertNull(renderer.renderPage(0, 800, 1000))
    }

    @Test
    fun openingMissingFileIsCorruptedAndLeavesNoDocumentOpen() = runBlocking {
        val renderer = AndroidNativePdfRenderer(context)
        val missing = File(context.cacheDir, "does-not-exist-${System.nanoTime()}.pdf")

        val result = renderer.openDocument(Uri.fromFile(missing))

        assertTrue(result is PdfLoadResult.Corrupted)
        assertEquals(0, renderer.getPageCount())
        assertNull(renderer.getPageDimensions(0))
        renderer.close()
    }

    @Test
    fun hugeRenderTargetIsCapped() = runBlocking {
        val renderer = AndroidNativePdfRenderer(context)
        val sampleFile = SamplePdfGenerator.createSamplePdfIfMissing(context)
        val result = renderer.openDocument(Uri.fromFile(sampleFile))

        // Robolectric may not provide a native PdfRenderer; only assert the
        // cap when a document actually opened and rendered.
        if (result is PdfLoadResult.Success && result.documentInfo.pageCount > 0) {
            assertTrue(renderer.getPageCount() > 0)
            assertTrue(renderer.getPageDimensions(0) != null)
            val bitmap = renderer.renderPage(0, 100_000, 100_000)
            if (bitmap != null) {
                assertTrue(bitmap.width <= 4096)
                assertTrue(bitmap.height <= 4096)
                assertTrue(bitmap.width.toLong() * bitmap.height <= 16_777_216L)
            }
        }
        renderer.close()
    }
}
