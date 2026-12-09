package com.example.engine.pdfbox

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfSecureRedactionInstrumentedTest {
    @Test
    fun redactionRemovesAnnotationsFormsMetadataAndEmbeddedFiles() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "redaction-private-data-source.pdf")
        var output: File? = null
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(300f, 400f))
            document.addPage(page)
            val originalImageBitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply {
                eraseColor(Color.RED)
            }
            val originalImage = ByteArrayOutputStream().use { bytes ->
                check(originalImageBitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
                PDImageXObject.createFromByteArray(document, bytes.toByteArray(), "original-private-image")
            }
            originalImageBitmap.recycle()
            PDPageContentStream(document, page).use { stream ->
                stream.drawImage(originalImage, 10f, 10f, 2f, 2f)
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.newLineAtOffset(80f, 205f)
                stream.showText("PRIVATE CONTENT")
                stream.endText()
            }
            val annotation = COSDictionary().apply {
                setItem(COSName.SUBTYPE, COSName.getPDFName("Widget"))
                setItem(COSName.RECT, com.tom_roush.pdfbox.cos.COSArray().apply {
                    add(com.tom_roush.pdfbox.cos.COSFloat(10f))
                    add(com.tom_roush.pdfbox.cos.COSFloat(10f))
                    add(com.tom_roush.pdfbox.cos.COSFloat(40f))
                    add(com.tom_roush.pdfbox.cos.COSFloat(30f))
                })
            }
            page.cosObject.setItem(COSName.ANNOTS, COSArray().apply { add(annotation) })
            document.documentCatalog.cosObject.setItem(COSName.ACRO_FORM, COSDictionary())
            document.documentCatalog.cosObject.setItem(COSName.AA, COSDictionary())
            document.documentCatalog.cosObject.setItem(COSName.OPEN_ACTION, COSDictionary())
            document.documentCatalog.cosObject.setItem(COSName.getPDFName("AF"), COSArray())
            page.cosObject.setItem(COSName.AA, COSDictionary())
            page.cosObject.setItem(COSName.getPDFName("AF"), COSArray())
            page.cosObject.setItem(COSName.METADATA, COSDictionary())
            page.cosObject.setItem(COSName.getPDFName("PieceInfo"), COSDictionary())
            page.cosObject.setItem(COSName.getPDFName("Thumb"), COSDictionary())
            page.cosObject.setItem(COSName.getPDFName("StructParents"), com.tom_roush.pdfbox.cos.COSInteger.get(0))
            val catalog = document.documentCatalog.cosObject
            catalog.setItem(COSName.getPDFName("StructTreeRoot"), COSDictionary().apply {
                setItem(COSName.getPDFName("ActualText"), com.tom_roush.pdfbox.cos.COSString("PRIVATE ALTERNATE TEXT"))
            })
            catalog.setItem(COSName.getPDFName("MarkInfo"), COSDictionary())
            catalog.setItem(COSName.getPDFName("Outlines"), COSDictionary())
            catalog.setItem(COSName.getPDFName("Threads"), COSArray())
            catalog.setItem(COSName.getPDFName("Perms"), COSDictionary())
            catalog.setItem(COSName.getPDFName("DSS"), COSDictionary())
            catalog.setItem(COSName.getPDFName("Collection"), COSDictionary())
            document.documentCatalog.cosObject.setItem(COSName.NAMES, COSDictionary().apply {
                setItem(COSName.EMBEDDED_FILES, COSDictionary())
            })
            document.documentCatalog.cosObject.setItem(COSName.METADATA, COSDictionary())
            document.documentInformation.title = "Private document title"
            document.documentInformation.author = "Private author"
            document.save(source)
        }
        try {
            output = PdfSecureRedactionEngine(context).redact(
                Uri.fromFile(source),
                mapOf(0 to listOf(RectF(75f, 175f, 220f, 215f))),
                "instrumented-private-data-redacted"
            )
            PDDocument.load(requireNotNull(output)).use { redacted ->
                val catalog = redacted.documentCatalog.cosObject
                assertTrue("All page annotations, including widgets, must be removed",
                    redacted.pages.all { !it.cosObject.containsKey(COSName.ANNOTS) })
                assertTrue("AcroForm must be removed", !catalog.containsKey(COSName.ACRO_FORM))
                assertTrue("Name trees and embedded files must be removed", !catalog.containsKey(COSName.NAMES))
                assertTrue("XMP metadata must be removed", !catalog.containsKey(COSName.METADATA))
                assertTrue("Catalog actions must be removed", !catalog.containsKey(COSName.AA) && !catalog.containsKey(COSName.OPEN_ACTION))
                assertTrue("Associated embedded files must be removed", !catalog.containsKey(COSName.getPDFName("AF")))
                assertTrue("Structure trees and alternate text must be removed", !catalog.containsKey(COSName.getPDFName("StructTreeRoot")))
                assertTrue("Mark information must be removed", !catalog.containsKey(COSName.getPDFName("MarkInfo")))
                assertTrue("Bookmarks and article threads must be removed",
                    !catalog.containsKey(COSName.getPDFName("Outlines")) && !catalog.containsKey(COSName.getPDFName("Threads")))
                assertTrue("Permission and document security stores must be removed",
                    !catalog.containsKey(COSName.getPDFName("Perms")) && !catalog.containsKey(COSName.getPDFName("DSS")))
                assertTrue("Collection data must be removed", !catalog.containsKey(COSName.getPDFName("Collection")))
                assertTrue("Old page thumbnails must be removed", redacted.pages.all { !it.cosObject.containsKey(COSName.getPDFName("Thumb")) })
                assertTrue("Old embedded fonts must not remain in the redacted page resources",
                    redacted.getPage(0).resources.fontNames.iterator().hasNext().not())
                val remainingXObjects = redacted.getPage(0).resources.xObjectNames
                    .map { name -> redacted.getPage(0).resources.getXObject(name) }
                assertTrue("Only the new full-page raster image may remain; original 2x2 image objects must be removed",
                    remainingXObjects.size == 1 &&
                        remainingXObjects.all { it is PDImageXObject && it.width > 1000 && it.height > 1000 })
                assertTrue("Page actions, metadata, and associated files must be removed",
                    redacted.pages.all {
                        !it.cosObject.containsKey(COSName.AA) &&
                            !it.cosObject.containsKey(COSName.getPDFName("AF")) &&
                            !it.cosObject.containsKey(COSName.METADATA) &&
                            !it.cosObject.containsKey(COSName.getPDFName("PieceInfo")) &&
                            !it.cosObject.containsKey(COSName.getPDFName("StructParents"))
                    })
                assertTrue("Document information must be cleared",
                    redacted.documentInformation.cosObject.keySet().isEmpty())
            }
            PDDocument.load(source).use { original ->
                assertTrue("Sanitizing output must not mutate the source PDF",
                    original.documentInformation.title == "Private document title")
                assertTrue(original.documentCatalog.cosObject.containsKey(COSName.ACRO_FORM))
            }
        } finally {
            source.delete()
            output?.delete()
        }
    }

    @Test
    fun redactionCreatesImageOnlyPdfAndLeavesSourceUntouched() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "redaction-instrumented-source.pdf")
        var output: File? = null
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(300f, 400f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 18f)
                stream.newLineAtOffset(100f, 205f)
                stream.showText("CONFIDENTIAL 12345")
                stream.endText()
            }
            val untouchedPage = PDPage(PDRectangle(300f, 400f))
            document.addPage(untouchedPage)
            PDPageContentStream(document, untouchedPage).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 16f)
                stream.newLineAtOffset(40f, 200f)
                stream.showText("KEEP THIS PAGE SEARCHABLE")
                stream.endText()
            }
            document.save(source)
        }

        try {
            PDDocument.load(source).use { original ->
                assertTrue(PDFTextStripper().getText(original).contains("CONFIDENTIAL 12345"))
            }
            output = PdfSecureRedactionEngine(context).redact(
                Uri.fromFile(source),
                mapOf(0 to listOf(RectF(95f, 175f, 240f, 215f))),
                "instrumented-redacted"
            )
            val redactedFile = requireNotNull(output)
            PDDocument.load(redactedFile).use { redacted ->
                assertTrue("Unselected pages must remain in the document", redacted.numberOfPages == 2)
                assertTrue("Text on the redacted page must no longer be searchable",
                    PDFTextStripper().getText(redacted).contains("CONFIDENTIAL 12345").not())
                assertTrue("Untouched page text must remain searchable",
                    PDFTextStripper().getText(redacted).contains("KEEP THIS PAGE SEARCHABLE"))
                val resources = redacted.getPage(0).resources
                assertTrue(resources.xObjectNames.any { name -> resources.getXObject(name) is PDImageXObject })
            }
            PDDocument.load(source).use { original ->
                assertTrue(PDFTextStripper().getText(original).contains("CONFIDENTIAL 12345"))
            }

            ParcelFileDescriptor.open(redactedFile, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfRenderer(descriptor).use { renderer ->
                    val page = renderer.openPage(0)
                    try {
                        val bitmap = Bitmap.createBitmap(page.width, page.height, Bitmap.Config.ARGB_8888)
                        try {
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            val x = (165f / 300f * bitmap.width).toInt().coerceIn(0, bitmap.width - 1)
                            val y = (195f / 400f * bitmap.height).toInt().coerceIn(0, bitmap.height - 1)
                            val pixel = bitmap.getPixel(x, y)
                            // PdfRenderer display color handling may return alpha 254 for a fully
                            // opaque black PDF image. Require near-opaque alpha and black RGB.
                            assertTrue(
                                "Expected an effectively black redaction pixel, got ${Integer.toHexString(pixel)}",
                                Color.alpha(pixel) >= 250 &&
                                    Color.red(pixel) <= 32 &&
                                    Color.green(pixel) <= 32 &&
                                    Color.blue(pixel) <= 32
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    } finally {
                        page.close()
                    }
                }
            }
        } finally {
            source.delete()
            output?.delete()
        }
    }
}
