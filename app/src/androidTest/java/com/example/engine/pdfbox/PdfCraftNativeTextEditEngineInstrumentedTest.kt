package com.example.engine.pdfbox

import android.content.Context
import android.graphics.RectF
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSInteger
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDFormContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PdfCraftNativeTextEditEngineInstrumentedTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private lateinit var engine: PdfCraftNativeTextEditEngine

    @Before
    fun setUp() {
        PDFBoxResourceLoader.init(context)
        engine = PdfCraftNativeTextEditEngine(context)
    }

    @Test
    fun replacesParagraphTextAndReopensTheSavedPdf() = runBlocking {
        val source = createPdf("Start original phrase End")
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "updated paragraph",
            outputFileName = "pdfcraft-native-paragraph-test.pdf"
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue(extracted.contains("Start updated paragraph End"))
            assertFalse(extracted.contains("Start original phrase End"))
        }
        PDDocument.load(source).use { original ->
            assertTrue(PDFTextStripper().getText(original).contains("Start original phrase End"))
        }
    }

    @Test
    fun editsEnglishParagraphAcrossSeparatePageContentStreams() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-multiple-streams-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(52f, 520f)
                stream.showText("Start original ")
                stream.endText()
            }
            PDPageContentStream(
                document,
                page,
                PDPageContentStream.AppendMode.APPEND,
                true,
                true
            ).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(52f, 504f)
                stream.showText("phrase End")
                stream.endText()
            }
            document.save(source)
        }

        val sourceText = PDDocument.load(source).use { PDFTextStripper().getText(it) }
        assertTrue("Fixture must contain both separate content streams", sourceText.contains("Start original") && sourceText.contains("phrase End"))

        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "updated English phrase",
            outputFileName = "pdfcraft-multiple-content-streams-test.pdf"
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("Replacement must survive reopening with the expected words: [$extracted]", normalizeExtractedText(extracted).contains("Start updated English phrase End"))
            assertFalse(extracted.contains("Start original phrase End"))
        }
    }

    @Test
    fun uniquelyMatchedTextCanBeEditedWhenTapBoundsSlightlyMissParagraph() = runBlocking {
        val source = createPdf("Start original phrase End")
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a much longer inserted phrase",
            outputFileName = "pdfcraft-unique-position-fallback-test.pdf",
            // Deliberately outside the paragraph rectangle to simulate a small coordinate drift.
            // Since the selected text is unique on this page, fallback is deterministic.
            selectionBounds = RectF(1f, 1f, 2f, 2f)
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue(extracted.contains("Start a much longer inserted phrase End"))
            assertFalse(extracted.contains("Start original phrase End"))
        }
    }

    @Test
    fun editsTextInsideAFormXObject() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-form-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            val form = PDFormXObject(document)
            form.bBox = PDRectangle(260f, 90f)
            form.resources = PDResources()
            PDFormContentStream(form).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(8f, 45f)
                stream.showText("Form paragraph original")
                stream.endText()
            }
            PDPageContentStream(document, page).use { it.drawForm(form) }
            document.save(source)
        }

        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "paragraph original",
            newText = "paragraph updated",
            outputFileName = "pdfcraft-form-text-test.pdf"
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue(extracted.contains("Form paragraph updated"))
            assertFalse(extracted.contains("Form paragraph original"))
        }
    }


    @Test
    fun preservesSurroundingTextFontSizeAndBaselineAfterParagraphReplacement() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-style-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setNonStrokingColor(255, 0, 0)
                stream.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                stream.newLineAtOffset(52f, 520f)
                stream.showText("Start original phrase End")
                stream.endText()
            }
            document.save(source)
        }

        val before = readGlyphs(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a much longer replacement phrase",
            outputFileName = "pdfcraft-style-preservation-test.pdf"
        )
        val after = readGlyphs(output)

        // The unchanged prefix must retain its exact font metrics and placement.
        val beforeStart = before.first { it.unicode == "S" }
        val afterStart = after.first { it.unicode == "S" }
        assertEquals(beforeStart.fontName, afterStart.fontName)
        assertEquals(beforeStart.fontSize, afterStart.fontSize, 0.01f)
        assertEquals(beforeStart.x, afterStart.x, 0.1f)
        assertEquals(beforeStart.y, afterStart.y, 0.1f)

        // The inserted text itself must inherit the selected paragraph's original style.
        val replacementStart = after.first { it.unicode == "a" && it.x > beforeStart.x }
        assertEquals(beforeStart.fontName, replacementStart.fontName)
        assertEquals(beforeStart.fontSize, replacementStart.fontSize, 0.01f)

        // The suffix may move horizontally when the paragraph reflows, but must retain
        // its original font metrics and baseline instead of being rendered as a new style.
        val beforeEnd = before.first { it.unicode == "E" }
        val afterEnd = after.first { it.unicode == "E" }
        assertEquals(beforeEnd.fontName, afterEnd.fontName)
        assertEquals(beforeEnd.fontSize, afterEnd.fontSize, 0.01f)
        assertEquals(beforeEnd.y, afterEnd.y, 0.1f)

        PDDocument.load(output).use { edited ->
            val text = PDFTextStripper().getText(edited)
            assertTrue(text.contains("Start a much longer replacement phrase End"))
            assertFalse(text.contains("Start original phrase End"))
        }
    }

    @Test
    fun preservesEmbeddedSourceFontInMixedFontParagraph() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-embedded-font-source-${System.nanoTime()}.pdf")
        val systemFont = File("/system/fonts/Roboto-Regular.ttf")
        assertTrue("The Android test emulator must provide its Roboto font", systemFont.isFile)
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(520f, 600f))
            document.addPage(page)
            val embeddedFont = systemFont.inputStream().use { PDType0Font.load(document, it) }
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(52f, 520f)
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.showText("Start ")
                stream.setFont(embeddedFont, 14f)
                stream.showText("original phrase")
                stream.setFont(PDType1Font.HELVETICA_OBLIQUE, 14f)
                stream.showText(" End")
                stream.endText()
            }
            document.save(source)
        }

        val before = readGlyphs(source)
        val originalTarget = before.first { it.unicode == "o" }
        assertTrue("Fixture must use an embedded Roboto face", originalTarget.fontName.contains("Roboto", ignoreCase = true))
        val tappedBounds = findOccurrenceBounds(source, "original phrase", occurrence = 0)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a much longer embedded-font replacement",
            outputFileName = "pdfcraft-embedded-font-preservation-test.pdf",
            selectionBounds = tappedBounds
        )
        val after = readGlyphs(output)
        val inserted = after.first { it.unicode == "a" && it.x >= originalTarget.x - 0.1f }
        assertEquals(
            "Replacement must use the same Roboto family, not the preceding Helvetica run",
            normalizeFontIdentityForTest(originalTarget.fontName),
            normalizeFontIdentityForTest(inserted.fontName)
        )
        assertEquals("Replacement must keep the embedded source face's point size", originalTarget.fontSize, inserted.fontSize, 0.01f)
        assertTrue("Unchanged prefix must retain Helvetica", after.first { it.unicode == "S" }.fontName.contains("Helvetica", true))
        assertTrue("Unchanged suffix must retain Helvetica Oblique", after.first { it.unicode == "E" }.fontName.contains("Oblique", true))
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue(extracted.contains("Start a much longer embedded-font replacement End"))
            assertFalse(extracted.contains("Start original phrase End"))
        }
    }

    @Test
    fun editsUnicodeLatinTextThroughEmbeddedType0ToUnicodeMap() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-to-unicode-source-${System.nanoTime()}.pdf")
        val systemFont = File("/system/fonts/Roboto-Regular.ttf")
        assertTrue("The Android test emulator must provide its Roboto font", systemFont.isFile)
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(520f, 600f))
            document.addPage(page)
            val embeddedFont = systemFont.inputStream().use { PDType0Font.load(document, it) }
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(52f, 520f)
                stream.setFont(embeddedFont, 15f)
                stream.showText("Start Crème brûlée — résumé End")
                stream.endText()
            }
            document.save(source)
        }

        val sourceText = PDDocument.load(source).use { PDFTextStripper().getText(it) }
        assertTrue("Fixture must expose Unicode through its ToUnicode map: [$sourceText]", sourceText.contains("Crème brûlée — résumé"))
        val bounds = findOccurrenceBounds(source, "Crème brûlée", occurrence = 0)
        val before = readGlyphs(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Crème brûlée",
            newText = "Déjà vu",
            outputFileName = "pdfcraft-to-unicode-edit-test.pdf",
            selectionBounds = bounds
        )
        val after = readGlyphs(output)
        val originalTarget = before.first { it.unicode == "C" }
        val replacementStart = after.first { it.unicode == "D" }
        assertEquals(
            "Unicode replacement must retain the embedded Type0 font",
            normalizeFontIdentityForTest(originalTarget.fontName),
            normalizeFontIdentityForTest(replacementStart.fontName)
        )
        assertEquals("Unicode replacement must retain the source font size", 15f, replacementStart.fontSize, 0.01f)
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("Edited Unicode text must remain searchable after reopening: [$extracted]", extracted.contains("Start Déjà vu — résumé End"))
            assertFalse(extracted.contains("Crème brûlée"))
        }
    }

    @Test
    fun rejectsVietnameseReplacementWhenSubsetFontLacksNewGlyphs() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-vietnamese-subset-source-${System.nanoTime()}.pdf")
        val systemFont = File("/system/fonts/Roboto-Regular.ttf")
        assertTrue("The Android test emulator must provide its Roboto font", systemFont.isFile)
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(520f, 600f))
            document.addPage(page)
            // Default loading embeds a subset containing only the source phrase's glyphs.
            val embeddedFont = systemFont.inputStream().use { PDType0Font.load(document, it) }
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(52f, 520f)
                stream.setFont(embeddedFont, 15f)
                stream.showText("Start Tiếng Việt End")
                stream.endText()
            }
            document.save(source)
        }

        val result = runCatching {
            PdfNativeTextEditEngine(context).replaceText(
                sourceUri = Uri.fromFile(source),
                pageIndex = 0,
                oldText = "Tiếng Việt",
                newText = "Tiếng Việt mới",
                outputFileName = "pdfcraft-vietnamese-subset-rejection-test.pdf"
            )
        }
        assertTrue("A subset font without the new 'm' glyph must be rejected safely", result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(
            "The error must explain the missing embedded-font glyph limitation",
            result.exceptionOrNull()?.message.orEmpty().contains("embedded PDF font does not contain every character")
        )
        PDDocument.load(source).use { original ->
            assertTrue(PDFTextStripper().getText(original).contains("Start Tiếng Việt End"))
        }
    }

    @Test
    fun editsVietnameseLatinExtendedAdditionalTextWithFullEmbeddedType0Font() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-vietnamese-fullfont-source-${System.nanoTime()}.pdf")
        val systemFont = File("/system/fonts/Roboto-Regular.ttf")
        assertTrue("The Android test emulator must provide its Roboto font", systemFont.isFile)
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(520f, 600f))
            document.addPage(page)
            // Embed the complete font so the replacement phrase can use glyphs not in the source phrase.
            val embeddedFont = systemFont.inputStream().use { PDType0Font.load(document, it, false) }
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(52f, 520f)
                stream.setFont(embeddedFont, 15f)
                stream.showText("Start Tiếng Việt End")
                stream.endText()
            }
            document.save(source)
        }

        val sourceText = PDDocument.load(source).use { PDFTextStripper().getText(it) }
        assertTrue("Fixture must contain Latin Extended Additional characters: [$sourceText]", sourceText.contains("Tiếng Việt"))
        val output = PdfNativeTextEditEngine(context).replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Tiếng Việt",
            newText = "Tiếng Việt mới",
            outputFileName = "pdfcraft-vietnamese-latin-extended-test.pdf"
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("Vietnamese replacement must remain searchable after reopening: [$extracted]", extracted.contains("Start Tiếng Việt mới End"))
            assertFalse(extracted.contains("Start Tiếng Việt End"))
        }
    }

    @Test
    fun preservesRegularFontStyleOnInsertedReplacementText() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-regular-style-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(52f, 520f)
                stream.showText("Start original phrase End")
                stream.endText()
            }
            document.save(source)
        }

        val before = readGlyphs(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a longer regular replacement",
            outputFileName = "pdfcraft-regular-font-preservation-test.pdf"
        )
        val after = readGlyphs(output)

        val originalStart = before.first { it.unicode == "S" }
        val replacementStart = after.first { it.unicode == "a" && it.x > originalStart.x }
        assertEquals("Original regular font must be retained", originalStart.fontName, replacementStart.fontName)
        assertEquals("Original regular font size must be retained", originalStart.fontSize, replacementStart.fontSize, 0.01f)
        assertTrue("Replacement must not unexpectedly become bold", !replacementStart.fontName.contains("Bold", ignoreCase = true))
    }

    @Test
    fun preservesSelectedRunStyleInsideMixedFontParagraph() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-mixed-font-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(520f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(52f, 520f)
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.showText("Start ")
                stream.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                stream.showText("original phrase")
                stream.setFont(PDType1Font.HELVETICA_OBLIQUE, 14f)
                stream.showText(" End")
                stream.endText()
            }
            document.save(source)
        }

        val before = readGlyphs(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a longer replacement phrase",
            outputFileName = "pdfcraft-mixed-font-preservation-test.pdf"
        )
        val after = readGlyphs(output)
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue(extracted.contains("Start a longer replacement phrase End"))
            assertFalse(extracted.contains("Start original phrase End"))
        }

        val originalPrefix = before.first { it.unicode == "S" }
        val originalTarget = before.first { it.unicode == "o" }
        val originalSuffix = before.first { it.unicode == "E" }
        val savedPrefix = after.first { it.unicode == "S" }
        val inserted = after.first { it.unicode == "a" && it.x >= originalTarget.x - 0.1f }
        val savedSuffix = after.first { it.unicode == "E" }

        assertEquals("Prefix must retain regular font", originalPrefix.fontName, savedPrefix.fontName)

        val sourceFonts = before.joinToString { glyph -> "${glyph.unicode}:${glyph.fontName}" }
        val savedFonts = after.joinToString { glyph -> "${glyph.unicode}:${glyph.fontName}" }
        val styleFailureMessage = "Replacement must inherit the selected bold run. " +
            "sourceFonts=$sourceFonts; savedFonts=$savedFonts"
        assertEquals(styleFailureMessage, originalTarget.fontName, inserted.fontName)
        assertEquals("Suffix must retain italic font", originalSuffix.fontName, savedSuffix.fontName)
        assertEquals(originalTarget.fontSize, inserted.fontSize, 0.01f)
        assertEquals(originalSuffix.fontSize, savedSuffix.fontSize, 0.01f)
    }

    @Test
    fun preservesItalicFontStyleOnInsertedReplacementText() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-italic-style-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA_OBLIQUE, 14f)
                stream.newLineAtOffset(52f, 520f)
                stream.showText("Start original phrase End")
                stream.endText()
            }
            document.save(source)
        }

        val before = readGlyphs(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a longer italic replacement",
            outputFileName = "pdfcraft-italic-font-preservation-test.pdf"
        )
        val after = readGlyphs(output)

        val originalStart = before.first { it.unicode == "S" }
        val replacementStart = after.first { it.unicode == "a" && it.x > originalStart.x }
        assertEquals("Original italic font must be retained", originalStart.fontName, replacementStart.fontName)
        assertEquals("Original italic font size must be retained", originalStart.fontSize, replacementStart.fontSize, 0.01f)
        assertTrue("Fixture must use an italic/oblique font", originalStart.fontName.contains("Oblique", ignoreCase = true))
        assertEquals("Replacement must retain the original italic font", originalStart.fontName, replacementStart.fontName)
    }

    @Test
    fun preservesOriginalTextColorAfterParagraphReplacement() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-color-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setNonStrokingColor(255, 0, 0)
                stream.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                stream.newLineAtOffset(52f, 520f)
                stream.showText("Start original phrase End")
                stream.endText()
            }
            document.save(source)
        }

        val sourceRedPixels = countRedTextPixels(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "a much longer replacement phrase",
            outputFileName = "pdfcraft-color-preservation-test.pdf"
        )
        val outputRedPixels = countRedTextPixels(output)

        assertTrue("Source fixture must render red text", sourceRedPixels > 0)
        assertTrue(
            "Replacement paragraph lost its original red text color",
            outputRedPixels > sourceRedPixels
        )
    }

    @Test
    fun replacementKeepsTheTappedRunsOriginalPointSize() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-size-by-tap-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(48f, 520f)
                stream.setFont(PDType1Font.HELVETICA, 8f)
                stream.showText("Small ")
                stream.setFont(PDType1Font.HELVETICA_BOLD, 18f)
                stream.showText("12345")
                stream.setFont(PDType1Font.HELVETICA, 8f)
                stream.showText(" small")
                stream.endText()
            }
            document.save(source)
        }

        val tappedBounds = findOccurrenceBounds(source, "12345", occurrence = 0)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "12345",
            newText = "67890",
            outputFileName = "pdfcraft-selected-size-test.pdf",
            selectionBounds = tappedBounds
        )
        val after = readGlyphs(output)
        val replacement = after.first { it.unicode == "6" }
        assertEquals("Replacement must keep the tapped run's 18pt size", 18f, replacement.fontSize, 0.1f)
        assertTrue("Replacement must keep the tapped bold style", replacement.fontName.contains("Bold", ignoreCase = true))
    }

    @Test
    fun deletingSelectedNativeTextRemovesGlyphsWithoutAddingCoverText() = runBlocking {
        val source = createPdf("Keep remove Keep")
        val tappedBounds = findOccurrenceBounds(source, "remove", occurrence = 0)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "remove",
            newText = "",
            outputFileName = "pdfcraft-delete-selected-text-test.pdf",
            selectionBounds = tappedBounds
        )
        PDDocument.load(output).use { edited ->
            val text = PDFTextStripper().getText(edited).replace(Regex("\\s+"), " ").trim()
            assertTrue("Text on both sides must remain", text.startsWith("Keep") && text.endsWith("Keep"))
            assertFalse("Deleted glyphs must not remain searchable", text.contains("remove"))
        }
    }

    @Test
    fun deletingNativeTextLeavesTheRenderedPaperWhiteAtTheDeletedGlyphLocation() = runBlocking {
        val source = createPdf("Keep remove")
        val tappedBounds = findOccurrenceBounds(source, "remove", occurrence = 0)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "remove",
            newText = "",
            outputFileName = "pdfcraft-delete-render-background-test.pdf",
            selectionBounds = tappedBounds
        )

        // Reopen and rasterize the saved PDF exactly as a viewer does. Text extraction
        // alone cannot detect an opaque rectangle left behind at the deleted location.
        val descriptor = ParcelFileDescriptor.open(output, ParcelFileDescriptor.MODE_READ_ONLY)
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width * 3, page.height * 3, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(android.graphics.Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val scaleX = bitmap.width.toFloat() / page.width
                        val scaleY = bitmap.height.toFloat() / page.height
                        val left = (tappedBounds.left * scaleX).toInt().coerceIn(0, bitmap.width - 1)
                        val right = (tappedBounds.right * scaleX).toInt().coerceIn(left + 1, bitmap.width)
                        val top = (tappedBounds.top * scaleY).toInt().coerceIn(0, bitmap.height - 1)
                        val bottom = (tappedBounds.bottom * scaleY).toInt().coerceIn(top + 1, bitmap.height)
                        var darkPixels = 0
                        var sampledPixels = 0
                        for (y in top until bottom) {
                            for (x in left until right) {
                                val pixel = bitmap.getPixel(x, y)
                                val brightness = (
                                    android.graphics.Color.red(pixel) +
                                    android.graphics.Color.green(pixel) +
                                    android.graphics.Color.blue(pixel)
                                ) / 3
                                if (brightness < 80) darkPixels++
                                sampledPixels++
                            }
                        }
                        assertTrue("The deleted text region must be sampled", sampledPixels > 0)
                        assertEquals(
                            "Deleted native text must not leave a black/opaque cover in the rendered PDF",
                            0,
                            darkPixels
                        )
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
        PDDocument.load(output).use { edited ->
            val text = PDFTextStripper().getText(edited)
            assertFalse("Deleted text must also be absent from searchable PDF text", text.contains("remove"))
            assertTrue("Unselected text must remain", text.contains("Keep"))
        }
    }

    @Test
    fun repeatedExportsDoNotOverwriteAnEarlierEditedPdf() = runBlocking {
        val source = createPdf("Start original phrase End")
        val first = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "first replacement",
            outputFileName = "same-export-name.pdf"
        )
        val firstBytes = first.readBytes()

        val second = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "second replacement",
            outputFileName = "same-export-name.pdf"
        )

        assertTrue("Repeated export must receive a distinct file", first.canonicalPath != second.canonicalPath)
        assertTrue("The first export must remain present", first.isFile)
        assertTrue("The first export must remain unchanged", first.readBytes().contentEquals(firstBytes))
        PDDocument.load(first).use { pdf ->
            assertTrue(PDFTextStripper().getText(pdf).contains("first replacement"))
        }
        PDDocument.load(second).use { pdf ->
            assertTrue(PDFTextStripper().getText(pdf).contains("second replacement"))
        }
    }

    // Regression: duplicate text on one page must be resolved by the tapped geometry.
    @Test
    fun repeatedWordOnDifferentParagraphsEditsOnlyTheTappedOccurrence() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-repeated-word-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(48f, 520f)
                stream.showText("Repeat")
                stream.endText()
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(48f, 300f)
                stream.showText("Repeat")
                stream.endText()
            }
            document.save(source)
        }

        val tappedBounds = findOccurrenceBounds(source, "Repeat", occurrence = 1)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Repeat",
            newText = "Changed",
            outputFileName = "pdfcraft-repeated-word-position-test.pdf",
            selectionBounds = tappedBounds
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertEquals("Only one replacement should be present", 1, extracted.split("Changed").size - 1)
            assertEquals("Only the untapped original occurrence should remain", 1, extracted.split("Repeat").size - 1)
        }
    }

    @Test
    fun repeatedWordInsideOneParagraphEditsOnlyTheTappedOccurrence() = runBlocking {
        val source = createPdf("Repeat and Repeat")
        val tappedBounds = findOccurrenceBounds(source, "Repeat", occurrence = 1)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Repeat",
            newText = "Changed",
            outputFileName = "pdfcraft-repeated-word-same-paragraph-test.pdf",
            selectionBounds = tappedBounds
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("The first identical word must remain", extracted.contains("Repeat and Changed"))
            assertFalse("The second occurrence must be replaced", extracted.contains("Repeat and Repeat"))
        }
    }

    @Test
    fun deletingRepeatedNativeTextRemovesOnlyTheTappedOccurrence() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-repeated-delete-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(48f, 520f)
                stream.showText("Repeat")
                stream.endText()
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(48f, 300f)
                stream.showText("Repeat")
                stream.endText()
            }
            document.save(source)
        }

        val tappedBounds = findOccurrenceBounds(source, "Repeat", occurrence = 1)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Repeat",
            newText = "",
            outputFileName = "pdfcraft-repeated-native-delete-test.pdf",
            selectionBounds = tappedBounds
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertEquals("Only the untapped occurrence should remain", 1, extracted.split("Repeat").size - 1)
        }
    }

    @Test
    fun deletingRepeatedWordInsideOneTextObjectRemovesOnlyTheTappedOccurrence() = runBlocking {
        val source = createPdf("Repeat and Repeat")
        val tappedBounds = findOccurrenceBounds(source, "Repeat", occurrence = 1)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Repeat",
            newText = "",
            outputFileName = "pdfcraft-repeated-same-object-delete-test.pdf",
            selectionBounds = tappedBounds
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("The first identical word must remain", extracted.contains("Repeat and"))
            assertFalse("The second occurrence must be removed", extracted.contains("Repeat and Repeat"))
        }
    }

    @Test
    fun deletesAppGeneratedType3TextUsingItsToUnicodeMapping() = runBlocking {
        val source = createType3PdfForDeletion("Repeat")
        val output = PdfNativeTextEditEngine(context).replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "Repeat",
            newText = "",
            outputFileName = "pdfcraft-type3-delete-test.pdf"
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertFalse("The selected Type 3 glyph must be deleted", extracted.contains("Repeat"))
        }
    }

    private fun createType3PdfForDeletion(unicodeText: String): File {
        val source = File(context.cacheDir, "pdfcraft-type3-delete-source-\${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            val fontName = COSName.getPDFName("FType3")
            val charProc = PDStream(document).apply {
                createOutputStream().use { it.write("1 0 0 0 500 700 d1".toByteArray(Charsets.US_ASCII)) }
            }
            val charProcs = COSDictionary().apply {
                setItem(COSName.getPDFName("g1"), charProc.cosObject)
            }
            val encoding = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.getPDFName("Encoding"))
                setItem(COSName.DIFFERENCES, COSArray().apply {
                    add(COSInteger.get(1))
                    add(COSName.getPDFName("g1"))
                })
            }
            val unicodeHex = unicodeText.map { it.code.toString(16).padStart(4, '0') }.joinToString("").uppercase()
            val cmap = """
                /CIDInit /ProcSet findresource begin
                12 dict begin
                begincmap
                /CIDSystemInfo << /Registry (Adobe) /Ordering (UCS) /Supplement 0 >> def
                /CMapName /Adobe-Identity-UCS def
                /CMapType 2 def
                1 begincodespacerange
                <00> <FF>
                endcodespacerange
                1 beginbfchar
                <01> <$unicodeHex>
                endbfchar
                endcmap
                CMapName currentdict /CMap defineresource pop
                end end
            """.trimIndent()
            val toUnicode = PDStream(document).apply {
                createOutputStream().use { it.write(cmap.toByteArray(Charsets.US_ASCII)) }
            }
            val fontDictionary = COSDictionary().apply {
                setItem(COSName.TYPE, COSName.FONT)
                setItem(COSName.SUBTYPE, COSName.getPDFName("Type3"))
                setItem(COSName.getPDFName("Name"), fontName)
                setItem(COSName.FIRST_CHAR, COSInteger.get(1))
                setItem(COSName.LAST_CHAR, COSInteger.get(1))
                setItem(COSName.getPDFName("Widths"), COSArray().apply { add(COSFloat(500f)) })
                setItem(COSName.getPDFName("FontBBox"), COSArray().apply {
                    add(COSFloat(0f)); add(COSFloat(0f)); add(COSFloat(500f)); add(COSFloat(700f))
                })
                setItem(COSName.getPDFName("FontMatrix"), COSArray().apply {
                    add(COSFloat(0.001f)); add(COSFloat(0f)); add(COSFloat(0f))
                    add(COSFloat(0.001f)); add(COSFloat(0f)); add(COSFloat(0f))
                })
                setItem(COSName.getPDFName("Encoding"), encoding)
                setItem(COSName.getPDFName("CharProcs"), charProcs)
                setItem(COSName.getPDFName("ToUnicode"), toUnicode.cosObject)
            }
            page.resources = PDResources().apply {
                put(fontName, PDType3Font(fontDictionary))
            }
            val pageStream = PDStream(document)
            pageStream.createOutputStream().use { stream ->
                ContentStreamWriter(stream).writeTokens(listOf(
                    Operator.getOperator("BT"),
                    fontName, COSFloat(12f), Operator.getOperator("Tf"),
                    COSFloat(40f), COSFloat(540f), Operator.getOperator("Td"),
                    COSString(byteArrayOf(1)), Operator.getOperator("Tj"),
                    Operator.getOperator("ET")
                ))
            }
            page.setContents(pageStream)
            document.save(source)
        }
        return source
    }

    @Test
    fun appStyleWordSelectionCanReplaceEnglishAcrossSeparateTextRuns() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-app-selection-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.newLineAtOffset(52f, 520f)
                // Simulate separately emitted text runs with natural word spacing.
                stream.showText("Start ")
                stream.showText("original")
                stream.showText(" phrase")
                stream.showText(" End")
                stream.endText()
            }
            document.save(source)
        }

        // This is the same native-word extraction and range-selection path used by the app.
        val extractedWords = com.example.engine.editor.PdfTextExtractionEngine.extractWordsFromPage(
            context = context,
            pageBitmap = null,
            pageIndex = 0,
            pageWidthPt = 420,
            pageHeightPt = 600,
            sourceUri = Uri.fromFile(source)
        )
        val targetWords = extractedWords.filter { it.text == "original" || it.text == "phrase" }
            .sortedBy { it.bounds.left }
        assertEquals("original phrase", targetWords.joinToString(" ") { it.text })
        assertEquals(2, targetWords.size)

        val selectionBounds = RectF(
            targetWords.minOf { it.bounds.left },
            targetWords.minOf { it.bounds.top },
            targetWords.maxOf { it.bounds.right },
            targetWords.maxOf { it.bounds.bottom }
        )
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = targetWords.joinToString(" ") { it.text }.trim(),
            newText = "updated English phrase",
            outputFileName = "pdfcraft-app-selection-output.pdf",
            selectionBounds = selectionBounds
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("App-style selected text must be replaced; extracted=[$extracted]",
                extracted.contains("Start updated English phrase End"))
            assertFalse(extracted.contains("Start original phrase End"))
        }
    }

    @Test
    fun replacesEnglishPhraseSplitAcrossSeparateTjOperators() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-separate-tj-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 540f)
                // Each showText call writes a distinct Tj operator, as found in PDFs
                // that split a visually continuous English phrase into separate runs.
                stream.showText("Start ")
                stream.showText("original")
                stream.showText(" phrase")
                stream.showText(" End")
                stream.endText()
            }
            document.save(source)
        }

        PDDocument.load(source).use { original ->
            assertTrue(
                "Fixture must expose the complete phrase to text extraction",
                PDFTextStripper().getText(original).contains("Start original phrase End")
            )
        }
        val bounds = findOccurrenceBounds(source, "original phrase", occurrence = 0)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source),
            pageIndex = 0,
            oldText = "original phrase",
            newText = "updated English phrase",
            outputFileName = "pdfcraft-separate-tj-edit-test.pdf",
            selectionBounds = bounds
        )
        PDDocument.load(output).use { edited ->
            val extracted = PDFTextStripper().getText(edited)
            assertTrue("Replacement across separate Tj operators must be searchable: [$extracted]",
                extracted.contains("Start updated English phrase End"))
            assertFalse("The original selected phrase must be removed",
                extracted.contains("Start original phrase End"))
        }
    }

    private fun normalizeExtractedText(text: String): String = text.replace(Regex("\\s+"), " ").trim()

    private fun normalizeFontIdentityForTest(name: String): String =
        name.substringAfterLast('+').lowercase().filter { it.isLetterOrDigit() }

    private fun findOccurrenceBounds(file: File, word: String, occurrence: Int): RectF {
        val glyphs = mutableListOf<Pair<Char, TextPosition>>()
        PDDocument.load(file).use { document ->
            val stripper = object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    text.unicode.orEmpty().forEach { glyphs += it to text }
                    super.processTextPosition(text)
                }
            }
            stripper.getText(document)
        }
        val starts = (0..glyphs.size - word.length).filter { start ->
            (0 until word.length).all { offset -> glyphs[start + offset].first == word[offset] }
        }
        val start = starts[occurrence]
        val selected = glyphs.subList(start, start + word.length).map { it.second }
        return RectF(
            selected.minOf { it.xDirAdj },
            selected.minOf { it.yDirAdj - it.heightDir },
            selected.maxOf { it.xDirAdj + it.widthDirAdj },
            selected.maxOf { it.yDirAdj }
        )
    }

    @Test
    fun preservesSelectedRunStyleInsideMixedFontParagraphOnCurrentMain() = runBlocking {
        val source = File(context.cacheDir, "pdfcraft-mixed-font-current-main-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(520f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.newLineAtOffset(52f, 520f)
                stream.setFont(PDType1Font.HELVETICA, 14f)
                stream.showText("Start ")
                stream.setFont(PDType1Font.HELVETICA_BOLD, 14f)
                stream.showText("original phrase")
                stream.setFont(PDType1Font.HELVETICA_OBLIQUE, 14f)
                stream.showText(" End")
                stream.endText()
            }
            document.save(source)
        }
        val before = readGlyphs(source)
        val output = engine.replaceText(
            sourceUri = Uri.fromFile(source), pageIndex = 0,
            oldText = "original phrase", newText = "a longer replacement phrase",
            outputFileName = "pdfcraft-mixed-font-current-main-test.pdf"
        )
        val after = readGlyphs(output)
        val prefix = before.first { it.unicode == "S" }
        val target = before.first { it.unicode == "o" }
        val suffix = before.first { it.unicode == "E" }
        val savedPrefix = after.first { it.unicode == "S" }
        val savedSuffix = after.first { it.unicode == "E" }
        val inserted = after.first { it.unicode == "a" && it.x >= target.x - 0.5f && it.x < savedSuffix.x }
        assertEquals("Prefix must retain regular font", prefix.fontName, savedPrefix.fontName)
        assertEquals("Replacement must inherit the selected bold run", target.fontName, inserted.fontName)
        assertEquals("Suffix must retain italic font", suffix.fontName, savedSuffix.fontName)
        assertEquals(target.fontSize, inserted.fontSize, 0.01f)
        assertEquals(suffix.fontSize, savedSuffix.fontSize, 0.01f)
    }

    private fun countRedTextPixels(file: File): Int {
        val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        descriptor.use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                renderer.openPage(0).use { page ->
                    val bitmap = Bitmap.createBitmap(page.width * 2, page.height * 2, Bitmap.Config.ARGB_8888)
                    try {
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        var count = 0
                        for (y in 0 until bitmap.height) {
                            for (x in 0 until bitmap.width) {
                                val pixel = bitmap.getPixel(x, y)
                                val red = android.graphics.Color.red(pixel)
                                val green = android.graphics.Color.green(pixel)
                                val blue = android.graphics.Color.blue(pixel)
                                if (red > 100 && red > green * 1.4f && red > blue * 1.4f) {
                                    count++
                                }
                            }
                        }
                        return count
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
        }
    }

    private data class GlyphMetrics(
        val unicode: String,
        val fontName: String,
        val fontSize: Float,
        val x: Float,
        val y: Float
    )

    private fun readGlyphs(file: File): List<GlyphMetrics> {
        val glyphs = mutableListOf<GlyphMetrics>()
        PDDocument.load(file).use { document ->
            val stripper = object : PDFTextStripper() {
                override fun processTextPosition(text: TextPosition) {
                    glyphs += GlyphMetrics(
                        unicode = text.unicode,
                        fontName = text.font.name,
                        fontSize = text.fontSizeInPt,
                        x = text.xDirAdj,
                        y = text.yDirAdj
                    )
                    super.processTextPosition(text)
                }
            }
            stripper.getText(document)
        }
        return glyphs
    }

    private fun createPdf(text: String): File {
        val source = File(context.cacheDir, "pdfcraft-native-source-${System.nanoTime()}.pdf")
        PDDocument().use { document ->
            val page = PDPage(PDRectangle(420f, 600f))
            document.addPage(page)
            PDPageContentStream(document, page).use { stream ->
                stream.beginText()
                stream.setFont(PDType1Font.HELVETICA, 12f)
                stream.newLineAtOffset(40f, 540f)
                stream.showText(text)
                stream.endText()
            }
            document.save(source)
        }
        return source
    }
}
