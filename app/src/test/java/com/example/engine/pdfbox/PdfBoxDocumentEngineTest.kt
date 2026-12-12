package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.cos.COSStream
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.util.zip.InflaterInputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfBoxDocumentEngineTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var source: File
    private lateinit var engine: PdfBoxDocumentEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        engine = PdfBoxDocumentEngine(context)
        source = File(context.cacheDir, "page-operations-source.pdf")
        PDDocument().use { document ->
            document.addPage(PDPage(PDRectangle(300f, 400f)))
            document.addPage(PDPage(PDRectangle(400f, 500f)))
            document.addPage(PDPage(PDRectangle(500f, 600f)))
            document.save(source)
        }
    }

    @Test
    fun deletePagesKeepsRemainingOriginalPageSizes() = runBlocking {
        val output = engine.deletePages(Uri.fromFile(source), setOf(1), "deleted-page-test.pdf")
        PDDocument.load(output).use { document ->
            assertEquals(2, document.numberOfPages)
            assertEquals(300f, document.getPage(0).mediaBox.width, 0.01f)
            assertEquals(500f, document.getPage(1).mediaBox.width, 0.01f)
        }
    }

    @Test
    fun reorderPagesPreservesPageObjectsAndOrder() = runBlocking {
        val output = engine.reorderPages(Uri.fromFile(source), listOf(2, 0, 1), "reordered-page-test.pdf")
        PDDocument.load(output).use { document ->
            assertEquals(3, document.numberOfPages)
            assertEquals(500f, document.getPage(0).mediaBox.width, 0.01f)
            assertEquals(300f, document.getPage(1).mediaBox.width, 0.01f)
            assertEquals(400f, document.getPage(2).mediaBox.width, 0.01f)
        }
    }

    @Test
    fun duplicatePageInsertsCopyImmediatelyAfterOriginal() = runBlocking {
        val output = engine.duplicatePage(Uri.fromFile(source), 1, "duplicated-page-test.pdf")
        PDDocument.load(output).use { document ->
            assertEquals(4, document.numberOfPages)
            assertEquals(300f, document.getPage(0).mediaBox.width, 0.01f)
            assertEquals(400f, document.getPage(1).mediaBox.width, 0.01f)
            assertEquals(400f, document.getPage(2).mediaBox.width, 0.01f)
            assertEquals(500f, document.getPage(3).mediaBox.width, 0.01f)
        }
    }

    @Test
    fun insertBlankPageUsesNeighborDimensions() = runBlocking {
        val output = engine.insertBlankPage(Uri.fromFile(source), 1, "inserted-page-test.pdf")
        PDDocument.load(output).use { document ->
            assertEquals(4, document.numberOfPages)
            assertEquals(300f, document.getPage(1).mediaBox.width, 0.01f)
            assertTrue(document.getPage(1).annotations.isEmpty())
        }
    }

    @Test
    fun extractPagesPreservesRequestedOrder() = runBlocking {
        val output = engine.extractPages(Uri.fromFile(source), listOf(2, 0), "extracted-page-test.pdf")
        PDDocument.load(output).use { document ->
            assertEquals(2, document.numberOfPages)
            assertEquals(500f, document.getPage(0).mediaBox.width, 0.01f)
            assertEquals(300f, document.getPage(1).mediaBox.width, 0.01f)
        }
    }

    @Test
    fun rotatePagesChangesPageRotationWithoutChangingPageCount() = runBlocking {
        val output = engine.rotatePages(Uri.fromFile(source), setOf(0, 2), 90, "rotated-page-test.pdf")
        PDDocument.load(output).use { document ->
            assertEquals(3, document.numberOfPages)
            assertEquals(90, document.getPage(0).rotation)
            assertEquals(0, document.getPage(1).rotation)
            assertEquals(90, document.getPage(2).rotation)
        }
    }

    @Test
    fun passwordProtectionAndUnlockPreservePdfPages() = runBlocking {
        val protected = engine.protectPdf(
            sourceUri = Uri.fromFile(source),
            userPassword = "user-pass-123",
            ownerPassword = "owner-pass-456",
            outputFileName = "protected-pdf-test.pdf"
        )
        PDDocument.load(protected, "user-pass-123").use { document ->
            assertEquals(3, document.numberOfPages)
        }

        val unlocked = engine.removePassword(
            sourceUri = Uri.fromFile(protected),
            password = "user-pass-123",
            outputFileName = "unlocked-pdf-test.pdf"
        )
        PDDocument.load(unlocked).use { document ->
            assertEquals(3, document.numberOfPages)
            assertEquals(300f, document.getPage(0).mediaBox.width, 0.01f)
        }
    }

    @Test
    fun passwordProtectionRejectsWeakOrIdenticalPasswords() = runBlocking {
        var weakRejected = false
        try {
            engine.protectPdf(Uri.fromFile(source), "123", "owner-password", "weak-password-test.pdf")
        } catch (_: IllegalArgumentException) {
            weakRejected = true
        }
        assertTrue(weakRejected)

        var identicalRejected = false
        try {
            engine.protectPdf(Uri.fromFile(source), "same-password", "same-password", "same-password-test.pdf")
        } catch (_: IllegalArgumentException) {
            identicalRejected = true
        }
        assertTrue(identicalRejected)
    }

    @Test
    fun mergePdfsCombinesPagesFromBothSources() = runBlocking {
        val second = File(context.cacheDir, "second-merge-source.pdf")
        PDDocument().use { document ->
            document.addPage(PDPage(PDRectangle(250f, 350f)))
            document.save(second)
        }
        val output = engine.mergePdfs(
            listOf(Uri.fromFile(source), Uri.fromFile(second)),
            "merged-pdf-test.pdf"
        )
        PDDocument.load(output).use { document ->
            assertEquals(4, document.numberOfPages)
            assertEquals(500f, document.getPage(2).mediaBox.width, 0.01f)
            assertEquals(250f, document.getPage(3).mediaBox.width, 0.01f)
        }
        assertTrue(second.delete())
    }

    @Test
    fun reorderPagesRejectsIncompleteDuplicateAndOutOfRangeOrders() = runBlocking {
        val invalidOrders = listOf(
            listOf(0, 1),       // incomplete permutation
            listOf(0, 0, 2),    // duplicate page
            listOf(0, 1, 3)     // out of range
        )
        invalidOrders.forEachIndexed { index, order ->
            var rejected = false
            try {
                engine.reorderPages(
                    Uri.fromFile(source), order, "invalid-page-order-$index.pdf"
                )
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("Expected invalid page order to be rejected: $order", rejected)
        }
        PDDocument.load(source).use { original ->
            assertEquals(3, original.numberOfPages)
            assertEquals(300f, original.getPage(0).mediaBox.width, 0.01f)
            assertEquals(400f, original.getPage(1).mediaBox.width, 0.01f)
            assertEquals(500f, original.getPage(2).mediaBox.width, 0.01f)
        }
    }


    @Test
    fun passwordProtectionEnforcesUserPermissionsAndAllowsOwnerAccess() = runBlocking {
        val protected = engine.protectPdf(
            sourceUri = Uri.fromFile(source),
            userPassword = "restricted-user-123",
            ownerPassword = "document-owner-456",
            outputFileName = "permission-protected-test.pdf"
        )

        PDDocument.load(protected, "restricted-user-123").use { userDocument ->
            val permission = userDocument.currentAccessPermission
            assertTrue("Printing should remain allowed", permission.canPrint())
            assertTrue("Content modification should be disabled", !permission.canModify())
            assertTrue("Text extraction should be disabled", !permission.canExtractContent())
            assertTrue("Annotation changes should be disabled", !permission.canModifyAnnotations())
            assertTrue("Form filling should be disabled", !permission.canFillInForm())
            assertTrue("Page assembly should be disabled", !permission.canAssembleDocument())
        }

        PDDocument.load(protected, "document-owner-456").use { ownerDocument ->
            assertTrue("Owner password should grant owner permissions",
                ownerDocument.currentAccessPermission.isOwnerPermission)
            assertTrue(ownerDocument.currentAccessPermission.canModify())
        }
    }

    @Test
    fun ownerPasswordCanUnlockPdfAndOutputOpensWithoutPassword() = runBlocking {
        val protected = engine.protectPdf(
            sourceUri = Uri.fromFile(source),
            userPassword = "owner-unlock-user-123",
            ownerPassword = "owner-unlock-owner-456",
            outputFileName = "owner-unlock-protected.pdf"
        )

        val unlocked = engine.removePassword(
            sourceUri = Uri.fromFile(protected),
            password = "owner-unlock-owner-456",
            outputFileName = "owner-password-unlocked.pdf"
        )

        PDDocument.load(unlocked).use { document ->
            assertEquals(3, document.numberOfPages)
            assertEquals(300f, document.getPage(0).mediaBox.width, 0.01f)
            assertTrue("Unlocked output should not require a password",
                !document.isEncrypted)
        }
        PDDocument.load(protected, "owner-unlock-user-123").use { document ->
            assertEquals(3, document.numberOfPages)
        }
    }

    @Test
    fun passwordUnlockRejectsAnIncorrectPasswordAndKeepsSourceIntact() = runBlocking {
        val protected = engine.protectPdf(
            sourceUri = Uri.fromFile(source),
            userPassword = "correct-user-123",
            ownerPassword = "correct-owner-456",
            outputFileName = "wrong-password-source.pdf"
        )

        var rejected = false
        try {
            engine.removePassword(
                sourceUri = Uri.fromFile(protected),
                password = "incorrect-password",
                outputFileName = "must-not-be-created.pdf"
            )
        } catch (_: Exception) {
            rejected = true
        }

        assertTrue("Incorrect password must be rejected", rejected)
        assertTrue("Protected source must remain available", protected.exists())
        PDDocument.load(protected, "correct-user-123").use { document ->
            assertEquals(3, document.numberOfPages)
        }
    }


    @Test
    fun outputNameCollisionDoesNotOverwriteExistingDocument() = runBlocking {
        val firstOutput = engine.deletePages(
            Uri.fromFile(source), setOf(1), "collision-protected-output.pdf"
        )

        var rejected = false
        try {
            engine.deletePages(
                Uri.fromFile(source), setOf(0), "collision-protected-output.pdf"
            )
        } catch (_: IllegalArgumentException) {
            rejected = true
        }

        assertTrue("An existing output file must not be overwritten", rejected)
        PDDocument.load(firstOutput).use { document ->
            assertEquals(2, document.numberOfPages)
            assertEquals(300f, document.getPage(0).mediaBox.width, 0.01f)
        }
        PDDocument.load(source).use { document ->
            assertEquals(3, document.numberOfPages)
        }
    }

    @Test
    fun passwordUnlockRejectsBlankPasswordWithoutCreatingOutput() = runBlocking {
        var rejected = false
        try {
            engine.removePassword(
                sourceUri = Uri.fromFile(source),
                password = "   ",
                outputFileName = "blank-password-must-not-exist.pdf"
            )
        } catch (_: IllegalArgumentException) {
            rejected = true
        }

        assertTrue("Blank passwords must be rejected", rejected)
        assertTrue(
            "No output should be created for a blank password",
            !File(context.filesDir, "documents/blank-password-must-not-exist.pdf").exists()
        )
        assertTrue(source.exists())
    }

    @Test
    fun importedKeptPageRetainsExtractableTextBeforeAndAfterSave() {
        val input = File(context.cacheDir, "resource-copy-diagnostic-input.pdf")
        val output = File(context.cacheDir, "resource-copy-diagnostic-output.pdf")
        val expectedText = "RESOURCE COPY DIAGNOSTIC"
        PDDocument().use { sourceDocument ->
            val page = PDPage(PDRectangle(300f, 400f))
            sourceDocument.addPage(page)
            PDPageContentStream(sourceDocument, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(30f, 350f)
                stream.showText(expectedText)
                stream.endText()
            }
            sourceDocument.save(input)
        }

        PDDocument.load(input).use { sourceDocument ->
            val sourceText = PDFTextStripper().getText(sourceDocument)
            assertTrue("Source fixture must contain text; extracted: $sourceText", sourceText.contains(expectedText))
            PDDocument().use { destination ->
                val imported = PdfFreshDocumentCopy.importKeptPage(
                    destination, sourceDocument.getPage(0), preserveAnnotations = false
                )
                assertTrue("Imported page must have resources", imported.resources != null)
                val beforeSaveText = PDFTextStripper().getText(destination)
                assertTrue("Text missing before destination save; extracted: $beforeSaveText", beforeSaveText.contains(expectedText))
                destination.save(output)
            }
        }

        PDDocument.load(output).use { savedDocument ->
            val afterSaveText = PDFTextStripper().getText(savedDocument)
            assertTrue("Text missing after destination save; extracted: $afterSaveText", afterSaveText.contains(expectedText))
        }
        input.delete()
        output.delete()
    }

    @Test
    fun rotatedPageTextSurvivesFreshCopyWithoutAnnotations() {
        val extracted = importFixtureAndExtractText(rotation = 90, includeAnnotations = false)
        assertTrue("Rotation-only import lost kept text; extracted: $extracted",
            extracted.withoutWhitespace().contains("KEEPTHISPAGE"))
    }

    @Test
    fun annotationsDoNotRemoveKeptPageTextDuringFreshCopy() {
        val extracted = importFixtureAndExtractText(rotation = 0, includeAnnotations = true)
        assertTrue("Annotation-only import lost kept text; extracted: $extracted",
            extracted.contains("KEEP THIS PAGE"))
    }

    @Test
    fun rotatedPageWithAnnotationsKeepsTextDuringFreshCopy() {
        val extracted = importFixtureAndExtractText(rotation = 90, includeAnnotations = true)
        assertTrue("Rotation plus annotations lost kept text; extracted: $extracted",
            extracted.withoutWhitespace().contains("KEEPTHISPAGE"))
    }

    private fun String.withoutWhitespace(): String = filterNot { it.isWhitespace() }

    private fun importFixtureAndExtractText(rotation: Int, includeAnnotations: Boolean): String {
        val input = File(context.cacheDir, "isolation-$rotation-$includeAnnotations-input.pdf")
        val output = File(context.cacheDir, "isolation-$rotation-$includeAnnotations-output.pdf")
        PDDocument().use { sourceDocument ->
            val page = PDPage(PDRectangle(300f, 400f))
            page.rotation = rotation
            sourceDocument.addPage(page)
            PDPageContentStream(sourceDocument, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(30f, 350f)
                stream.showText("KEEP THIS PAGE")
                stream.endText()
            }
            if (includeAnnotations) {
                page.cosObject.setItem(COSName.ANNOTS, COSArray().apply {
                    add(COSDictionary().apply {
                        setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
                        setItem(COSName.RECT, COSArray().apply {
                            add(COSFloat(10f)); add(COSFloat(10f))
                            add(COSFloat(40f)); add(COSFloat(40f))
                        })
                        setItem(COSName.getPDFName("Contents"), COSString("KEEP-NOTE"))
                        setItem(COSName.getPDFName("P"), page.cosObject)
                    })
                })
            }
            // Match the source document's unrelated catalog payloads from the failing case.
            sourceDocument.documentInformation.title = "CATALOG-DIAGNOSTIC"
            val catalog = sourceDocument.documentCatalog.cosObject
            catalog.setItem(COSName.NAMES, COSDictionary().apply {
                setItem(COSName.EMBEDDED_FILES, COSDictionary().apply {
                    setItem(COSName.getPDFName("Names"), COSArray().apply {
                        add(COSString("CATALOG-DIAGNOSTIC"))
                        add(COSDictionary())
                    })
                })
            })
            catalog.setItem(COSName.ACRO_FORM, COSDictionary().apply {
                setItem(COSName.getPDFName("DA"), COSString("CATALOG-DIAGNOSTIC"))
            })
            catalog.setItem(COSName.getPDFName("StructTreeRoot"), COSDictionary().apply {
                setItem(COSName.getPDFName("ActualText"), COSString("CATALOG-DIAGNOSTIC"))
            })
            sourceDocument.save(input)
        }

        PDDocument.load(input).use { sourceDocument ->
            PDDocument().use { destination ->
                PdfFreshDocumentCopy.importKeptPage(
                    destination, sourceDocument.getPage(0), preserveAnnotations = includeAnnotations
                )
                destination.save(output)
            }
        }
        val extracted = PDDocument.load(output).use { PDFTextStripper().getText(it) }
        input.delete()
        output.delete()
        return extracted
    }

    @Test
    fun deletePagesDoesNotLeaveDeletedContentRecoverableInOutputBytes() = runBlocking {
        val secret = "ZQXDELETEDSECRET98765"
        val secretSource = File(context.cacheDir, "delete-secret-source.pdf")
        PDDocument().use { document ->
            val keptPage = PDPage(PDRectangle(300f, 400f))
            document.addPage(keptPage)
            keptPage.rotation = 90
            PDPageContentStream(document, keptPage).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(30f, 350f)
                stream.showText("KEEP THIS PAGE")
                stream.endText()
            }
            val deletedPage = PDPage(PDRectangle(300f, 400f))
            document.addPage(deletedPage)
            PDPageContentStream(document, deletedPage).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(30f, 350f)
                stream.showText(secret)
                stream.endText()
            }
            // A kept note annotation must survive; a kept link whose destination is
            // the deleted page must not pull the deleted page into the output.
            keptPage.cosObject.setItem(COSName.ANNOTS, COSArray().apply {
                add(COSDictionary().apply {
                    setItem(COSName.SUBTYPE, COSName.getPDFName("Text"))
                    setItem(COSName.RECT, COSArray().apply {
                        add(COSFloat(10f)); add(COSFloat(10f))
                        add(COSFloat(40f)); add(COSFloat(40f))
                    })
                    setItem(COSName.getPDFName("Contents"), COSString("KEEP-NOTE"))
                    setItem(COSName.getPDFName("P"), keptPage.cosObject)
                })
                add(COSDictionary().apply {
                    setItem(COSName.SUBTYPE, COSName.getPDFName("Link"))
                    setItem(COSName.RECT, COSArray().apply {
                        add(COSFloat(50f)); add(COSFloat(10f))
                        add(COSFloat(90f)); add(COSFloat(40f))
                    })
                    setItem(COSName.getPDFName("Dest"), COSArray().apply {
                        add(deletedPage.cosObject)
                        add(COSName.getPDFName("Fit"))
                    })
                })
            })
            // Document-level copies of the secret must not be carried over either.
            document.documentInformation.title = secret
            val catalog = document.documentCatalog.cosObject
            catalog.setItem(COSName.NAMES, COSDictionary().apply {
                setItem(COSName.EMBEDDED_FILES, COSDictionary().apply {
                    setItem(COSName.getPDFName("Names"), COSArray().apply {
                        add(COSString(secret))
                        add(COSDictionary())
                    })
                })
            })
            catalog.setItem(COSName.ACRO_FORM, COSDictionary().apply {
                setItem(COSName.getPDFName("DA"), COSString(secret))
            })
            catalog.setItem(COSName.getPDFName("StructTreeRoot"), COSDictionary().apply {
                setItem(COSName.getPDFName("ActualText"), COSString(secret))
            })
            document.save(secretSource)
        }

        // deletePages refuses to overwrite an existing output; clear any
        // leftover from a previous run in a reused Robolectric sandbox.
        File(context.filesDir, "documents/delete-secret-output.pdf").delete()
        val output = engine.deletePages(
            Uri.fromFile(secretSource), setOf(1), "delete-secret-output.pdf"
        )
        assertSecretAbsentFromSavedPdf(output, secret)
        PDDocument.load(output).use { result ->
            assertEquals(1, result.numberOfPages)
            assertEquals("Kept page rotation must be preserved", 90, result.getPage(0).rotation)
            assertTrue(PDFTextStripper().getText(result).withoutWhitespace().contains("KEEPTHISPAGE"))
            assertTrue(
                "Kept page note annotation must be preserved",
                result.getPage(0).annotations.any { it.contents == "KEEP-NOTE" }
            )
            val catalog = result.documentCatalog.cosObject
            assertFalse(catalog.containsKey(COSName.NAMES))
            assertFalse(catalog.containsKey(COSName.ACRO_FORM))
            assertFalse(catalog.containsKey(COSName.getPDFName("StructTreeRoot")))
        }
    }

}

/**
 * Asserts [secret] is not recoverable from the saved file bytes: neither in raw
 * form, nor hex-encoded (PDF strings are often written as hex), nor inside any
 * Flate-compressed stream. This catches removed content that survives as an
 * orphaned or still-referenced object even when text extraction looks clean.
 */
internal fun assertSecretAbsentFromSavedPdf(file: File, secret: String) {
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
        // Skip the "stream" inside "endstream".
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

    // Decode every indirect stream using its declared PDF filters, including
    // streams in the cross-reference object table that are not page-tree reachable.
    PDDocument.load(file).use { document ->
        document.document.objects.forEachIndexed { index, cosObject ->
            val stream = cosObject.getObject() as? COSStream ?: return@forEachIndexed
            val decodedText = stream.createInputStream().use {
                String(it.readBytes(), Charsets.ISO_8859_1)
            }
            assertFalse("Secret must not appear in decoded PDF stream #$index", decodedText.contains(secret))
            val utf16Secret = String(secret.toByteArray(Charsets.UTF_16BE), Charsets.ISO_8859_1)
            assertFalse("Secret must not appear UTF-16BE in decoded PDF stream #$index", decodedText.contains(utf16Secret))
            listOf(Charsets.US_ASCII, Charsets.UTF_16BE).forEach { charset ->
                val hex = secret.toByteArray(charset).joinToString("") { byte ->
                    "%02X".format(byte.toInt() and 0xFF)
                }
                assertFalse("Secret must not appear hex-encoded in decoded PDF stream #$index",
                    decodedText.contains(hex, ignoreCase = true))
            }
        }
    }
}
