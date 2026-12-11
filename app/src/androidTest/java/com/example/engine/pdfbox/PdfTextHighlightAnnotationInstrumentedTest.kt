package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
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
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.InflaterInputStream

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

            // Recoloring merges: the explicitly removed old highlight is deleted and
            // the new one added, instead of duplicating or wiping unknown highlights.
            PDDocument.load(output).use { document ->
                engine.appendHighlights(
                    document,
                    mapOf(0 to listOf(mark.copy(color = 0xFF8BC34AL))),
                    removedHighlightsByPage = mapOf(0 to listOf(mark))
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

    @Test
    fun removedHighlightSecretIsNotRecoverableAfterFreshCopySave() = runBlocking {
        val secret = "ZQXHIGHLIGHTSECRET98765"
        val source = File(context.cacheDir, "highlight-secret-source-${System.nanoTime()}.pdf")
        val output = File(context.cacheDir, "highlight-secret-output-${System.nanoTime()}.pdf")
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
                page.cosObject.setItem(COSName.ANNOTS, COSArray().apply {
                    add(COSDictionary().apply {
                        setItem(
                            COSName.SUBTYPE,
                            COSName.getPDFName(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT)
                        )
                        setItem(COSName.RECT, COSArray().apply {
                            add(COSFloat(20f)); add(COSFloat(190f))
                            add(COSFloat(120f)); add(COSFloat(215f))
                        })
                        setItem(COSName.getPDFName("QuadPoints"), COSArray().apply {
                            listOf(20f, 215f, 120f, 215f, 20f, 190f, 120f, 190f)
                                .forEach { add(COSFloat(it)) }
                        })
                        setItem(COSName.getPDFName("Contents"), COSString(secret))
                        setItem(COSName.getPDFName("StructParent"), COSInteger.get(0))
                    })
                })
                page.cosObject.setItem(
                    COSName.getPDFName("StructParents"), COSInteger.get(0)
                )
                document.documentCatalog.cosObject.setItem(
                    COSName.getPDFName("StructTreeRoot"),
                    COSDictionary().apply {
                        setItem(COSName.getPDFName("ActualText"), COSString(secret))
                    }
                )
                document.documentInformation.title = secret
                document.save(source)
            }

            PDDocument.load(source).use { document ->
                // Explicitly removing the old highlight deletes it; an empty editor
                // set alone must preserve highlights unknown to the editor.
                val removed = PdfTextHighlight(
                    pageIndex = 0,
                    color = 0xFFFFFF00L,
                    bounds = listOf(PdfHighlightRect(20f, 25f, 120f, 50f))
                )
                engine.appendHighlights(
                    document,
                    emptyMap(),
                    removedHighlightsByPage = mapOf(0 to listOf(removed))
                )
                engine.saveWithFreshDocumentCopy(document, output)
            }

            assertSecretAbsentFromSavedPdf(output, secret)
            PDDocument.load(output).use { reopened ->
                assertTrue(PDFTextStripper().getText(reopened).contains("Keep this searchable"))
                assertTrue(
                    reopened.getPage(0).annotations.none {
                        it.subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                    }
                )
            }
        } finally {
            source.delete()
            output.delete()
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
