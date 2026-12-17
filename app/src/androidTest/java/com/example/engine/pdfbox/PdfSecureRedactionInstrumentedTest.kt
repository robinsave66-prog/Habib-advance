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
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.InflaterInputStream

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

    @Test
    fun redactedSecretIsNotRecoverableFromOutputBytesOrStreams() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val secret = "ZQXREDACTEDSECRET98765"
        val source = File(context.cacheDir, "redaction-secret-source.pdf")
        var output: File? = null
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(300f, 400f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(40f, 205f)
                stream.showText(secret)
                stream.endText()
            }
            // Annotation, embedded-file name tree, structure alternate text and
            // document info all carry copies of the secret.
            page.cosObject.setItem(COSName.ANNOTS, COSArray().apply {
                add(COSDictionary().apply {
                    setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
                    setItem(COSName.RECT, COSArray().apply {
                        add(COSFloat(10f)); add(COSFloat(10f))
                        add(COSFloat(40f)); add(COSFloat(40f))
                    })
                    setItem(COSName.getPDFName("Contents"), COSString(secret))
                })
            })
            val catalog = document.documentCatalog.cosObject
            catalog.setItem(COSName.NAMES, COSDictionary().apply {
                setItem(COSName.EMBEDDED_FILES, COSDictionary().apply {
                    setItem(COSName.getPDFName("Names"), COSArray().apply {
                        add(COSString(secret))
                        add(COSDictionary())
                    })
                })
            })
            catalog.setItem(COSName.getPDFName("StructTreeRoot"), COSDictionary().apply {
                setItem(COSName.getPDFName("ActualText"), COSString(secret))
            })
            document.documentInformation.title = secret
            val untouchedPage = PDPage(PDRectangle(300f, 400f))
            document.addPage(untouchedPage)
            PDPageContentStream(document, untouchedPage).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(40f, 205f)
                stream.showText("KEEP THIS PAGE SEARCHABLE")
                stream.endText()
            }
            document.save(source)
        }
        try {
            output = PdfSecureRedactionEngine(context).redact(
                Uri.fromFile(source),
                mapOf(0 to listOf(RectF(35f, 180f, 265f, 215f))),
                "instrumented-secret-redacted"
            )
            val redactedFile = requireNotNull(output)
            assertSecretAbsentFromSavedPdf(redactedFile, secret)
            PDDocument.load(redactedFile).use { redacted ->
                assertTrue(redacted.numberOfPages == 2)
                val text = PDFTextStripper().getText(redacted)
                assertFalse(text.contains(secret))
                assertTrue(text.contains("KEEP THIS PAGE SEARCHABLE"))
                assertTrue(redacted.pages.all { !it.cosObject.containsKey(COSName.ANNOTS) })
            }
        } finally {
            source.delete()
            output?.delete()
        }
    }

@Test
    fun redactionOnRotatedCroppedPageLandsWhereSelected() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "redaction-rotated-crop-source.pdf")
        var output: File? = null
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(300f, 400f))
            page.cropBox = PDRectangle(50f, 60f, 200f, 250f)
            page.rotation = 90
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                // Display left half (u < 125) is content y in [60, 185] at rotation 90.
                stream.setNonStrokingColor(255, 0, 0)
                stream.addRect(50f, 60f, 200f, 125f)
                stream.fill()
            }
            document.save(source)
        }
        try {
            output = PdfSecureRedactionEngine(context).redact(
                Uri.fromFile(source),
                mapOf(0 to listOf(RectF(10f, 10f, 60f, 60f))),
                "instrumented-rotated-crop-redacted"
            )
            ParcelFileDescriptor.open(requireNotNull(output), ParcelFileDescriptor.MODE_READ_ONLY)
                .use { descriptor ->
                    PdfRenderer(descriptor).use { renderer ->
                        val page = renderer.openPage(0)
                        try {
                            assertTrue(page.width == 250 && page.height == 200)
                            val bitmap = Bitmap.createBitmap(
                                page.width, page.height, Bitmap.Config.ARGB_8888
                            )
                            try {
                                page.render(
                                    bitmap, null, null,
                                    PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY
                                )
                                fun assertPixel(x: Int, y: Int, check: (Int) -> Boolean, label: String) {
                                    val pixel = bitmap.getPixel(x, y)
                                    assertTrue(
                                        "$label at ($x,$y): ${Integer.toHexString(pixel)}",
                                        check(pixel)
                                    )
                                }
                                assertPixel(35, 35, {
                                    Color.red(it) <= 32 && Color.green(it) <= 32 && Color.blue(it) <= 32
                                }, "Selected area must be black")
                                assertPixel(100, 100, {
                                    Color.red(it) >= 200 && Color.green(it) <= 60
                                }, "Unselected display-left area must stay red")
                                assertPixel(200, 100, {
                                    Color.red(it) >= 200 && Color.green(it) >= 200 &&
                                        Color.blue(it) >= 200
                                }, "Display-right area must stay white")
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


    /** Scans raw bytes, hex-encoded forms and every inflated stream for [secret]. */
    private fun assertSecretAbsentFromSavedPdf(file: File, secret: String) {
        val bytes = file.readBytes()
        val rawText = String(bytes, Charsets.ISO_8859_1)
        assertFalse("Secret must not appear in raw output bytes", rawText.contains(secret))
        listOf(Charsets.US_ASCII, Charsets.UTF_16BE).forEach { charset ->
            val hex = secret.toByteArray(charset)
                .joinToString("") { byte -> "%02X".format(byte.toInt() and 0xFF) }
            assertFalse(
                "Secret must not appear hex-encoded in output bytes",
                rawText.contains(hex, ignoreCase = true)
            )
        }
        var searchFrom = 0
        while (true) {
            val streamKeyword = rawText.indexOf("stream", searchFrom)
            if (streamKeyword < 0) break
            if (streamKeyword >= 3 && rawText.substring(streamKeyword - 3, streamKeyword) == "end") {
                searchFrom = streamKeyword + "stream".length
                continue
            }
            var dataStart = streamKeyword + "stream".length
            if (rawText.startsWith("\r\n", dataStart)) dataStart += 2
            else if (rawText.startsWith("\n", dataStart) || rawText.startsWith("\r", dataStart)) dataStart += 1
            val dataEnd = rawText.indexOf("endstream", dataStart)
            if (dataEnd < 0) break
            var segmentEnd = dataEnd
            while (segmentEnd > dataStart &&
                (bytes[segmentEnd - 1] == '\n'.code.toByte() || bytes[segmentEnd - 1] == '\r'.code.toByte())
            ) {
                segmentEnd--
            }
            val segment = bytes.copyOfRange(dataStart, segmentEnd)
            val inflated = runCatching {
                InflaterInputStream(ByteArrayInputStream(segment)).use { it.readBytes() }
            }.getOrNull()
            if (inflated != null) {
                val inflatedText = String(inflated, Charsets.ISO_8859_1)
                assertFalse(
                    "Secret must not appear in any inflated output stream",
                    inflatedText.contains(secret)
                )
                val utf16Secret = String(secret.toByteArray(Charsets.UTF_16BE), Charsets.ISO_8859_1)
                assertFalse(
                    "Secret must not appear UTF-16BE in any inflated output stream",
                    inflatedText.contains(utf16Secret)
                )
            }
            searchFrom = dataEnd + "endstream".length
        }
    }
}