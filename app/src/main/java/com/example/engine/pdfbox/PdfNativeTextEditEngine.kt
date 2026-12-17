package com.example.engine.pdfbox

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSFloat
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdfwriter.ContentStreamWriter
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDStream
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.font.PDType3Font
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Conservative native PDF text replacement.
 *
 * This edits the original Tj/TJ string operand in the page content stream. It supports a
 * unique simple-Latin match in a Tj string or across adjacent strings within one TJ array.
 * The replacement is encoded by the active page font and a TJ positioning adjustment
 * preserves the following glyph positions even when the replacement has a different width.
 * Unsupported layouts are rejected instead of being covered with a white rectangle or
 * silently shifting the rest of the page.
 *
 * Simple Latin replacement edits the original text operand. Bengali replacement uses a
 * searchable Type 3 glyph with an embedded stencil and ToUnicode mapping, replacing one
 * complete Tj run in the original content stream. Form XObjects, scanned pages, custom
 * encodings without ToUnicode, and Bengali text split across TJ runs remain unsupported.
 */
class PdfNativeTextEditEngine(private val context: Context) {

    suspend fun replaceText(
        sourceUri: Uri,
        pageIndex: Int,
        oldText: String,
        newText: String,
        outputFileName: String,
        selectionBounds: RectF? = null
    ): File = withContext(Dispatchers.IO) {
        require(pageIndex >= 0) { "Page index cannot be negative." }
        require(oldText.isNotBlank()) { "Select some existing PDF text first." }
        val hasBengaliText = containsBengali(oldText) || containsBengali(newText)
        val hasArabicText = containsArabic(oldText) || containsArabic(newText)
        // Empty replacement is deletion, not Unicode-script insertion. Route it through the
        // original content-stream path so existing Type 3 glyphs can also be removed safely.
        val complexScriptEdit = (hasBengaliText || hasArabicText) && newText.isNotEmpty()
        if (complexScriptEdit) {
            val matchingBengali = containsBengali(oldText) && containsBengali(newText) &&
                !containsArabic(oldText) && !containsArabic(newText)
            val matchingArabic = containsArabic(oldText) && containsArabic(newText) &&
                !containsBengali(oldText) && !containsBengali(newText)
            require(matchingBengali || matchingArabic) {
                "Native Unicode editing requires the selected phrase and replacement to use the same supported script (Bengali or Arabic)."
            }
        } else if (newText.isNotEmpty()) {
            require(isSupportedSimpleText(oldText) && isSupportedSimpleText(newText)) {
                "This native-edit mode supports simple Latin text and punctuation."
            }
        }

        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "native-text-edit-${UUID.randomUUID()}.pdf")
        val output = createOutputFile(outputFileName)
        try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(source).use { destination -> input.copyTo(destination) }
            } ?: throw IllegalArgumentException("Cannot open the source PDF.")

            PDDocument.load(source).use { document ->
                require(pageIndex in 0 until document.numberOfPages) {
                    "The selected page does not exist."
                }
                val page = document.getPage(pageIndex)
                if (complexScriptEdit) {
                    PdfBengaliNativeTextEngine(context).replace(document, page, oldText, newText)
                } else {
                val parser = PDFStreamParser(page)
                parser.parse()
                val tokens = parser.tokens
                var activeFont: PDFont? = null
                var activeFontSize = 0f
                var characterSpacing = 0f
                var wordSpacing = 0f
                var replacements = 0
                var occurrenceCursor = 0
                val selectedOccurrence = selectionBounds?.let {
                    findSelectedOccurrenceIndex(source, pageIndex, oldText, it)
                }
                if (selectionBounds != null && selectedOccurrence == null) {
                    throw IllegalArgumentException("The selected text position could not be matched to one exact PDF text occurrence. Select the text again more precisely.")
                }

                fun replaceOperand(
                    decoded: String,
                    first: Int,
                    adjustments: List<Pair<Int, COSNumber>> = emptyList()
                ): COSArray? {
                    if (first < 0 || first + oldText.length > decoded.length) return null
                    if (selectedOccurrence == null) {
                        require(decoded.indexOf(oldText, first + oldText.length) < 0) {
                            "The selected text occurs more than once in one PDF text object. Select the text again with its position."
                        }
                    }
                    val font = activeFont
                        ?: throw IllegalArgumentException("The selected text has no supported active PDF font.")
                    require(activeFontSize > 0f) { "The selected text has an invalid font size." }
                    // A subset-embedded PDF font may not contain glyphs that were never used
                    // in the original document. Check before measuring width so PDFBox does
                    // not throw an opaque encoding exception halfway through the edit.
                    val replacementBytes = try {
                        encodeText(font, newText)
                    } catch (error: Exception) {
                        throw IllegalArgumentException(
                            "The embedded PDF font does not contain every character in the replacement text. " +
                                "Use characters already present in the selected font, or choose a replacement font.",
                            error
                        )
                    }
                    fun textAdvance(value: String): Float {
                        val glyphWidth = if (font is PDType3Font) {
                            type3CodesForText(font, value).sumOf { code -> font.getWidth(code).toDouble() }.toFloat()
                        } else {
                            font.getStringWidth(value)
                        }
                        val glyphAdvance = glyphWidth * activeFontSize / 1000f
                        val characterAdvance = characterSpacing * value.codePointCount(0, value.length)
                        val wordAdvance = if (font is PDType0Font || font is PDType3Font) 0f
                            else wordSpacing * value.count { it == ' ' }
                        return glyphAdvance + characterAdvance + wordAdvance
                    }

                    val end = first + oldText.length
                    val replacement = COSArray()

                    // Keep every original TJ adjustment in its original prefix/suffix
                    // position. Adjustments inside the replaced phrase are retained after
                    // the new glyphs so their total advance remains part of the phrase.
                    var prefixCursor = 0
                    adjustments.filter { it.first <= first }.forEach { (position, number) ->
                        val safePosition = position.coerceIn(prefixCursor, first)
                        if (safePosition > prefixCursor) {
                            replacement.add(COSString(encodeText(font, decoded.substring(prefixCursor, safePosition))))
                        }
                        replacement.add(number)
                        prefixCursor = safePosition
                    }
                    if (first > prefixCursor) {
                        replacement.add(COSString(encodeText(font, decoded.substring(prefixCursor, first))))
                    }

                    if (newText.isNotEmpty()) replacement.add(COSString(replacementBytes))
                    adjustments.filter { it.first > first && it.first <= end }
                        .forEach { replacement.add(it.second) }
                    // Preserve the following text's original position unless the suffix
                    // begins with a real word gap. In that case let it flow naturally so a
                    // longer replacement cannot consume the original separating whitespace.
                    val suffixHasLeadingGap = decoded.getOrNull(end)?.isWhitespace() == true
                    if (!suffixHasLeadingGap) {
                        val advanceCorrection = (textAdvance(newText) - textAdvance(oldText)) *
                            1000f / activeFontSize
                        if (kotlin.math.abs(advanceCorrection) > 0.01f) {
                            replacement.add(COSFloat(advanceCorrection))
                        }
                    }

                    var suffixCursor = end
                    adjustments.filter { it.first > end }.forEach { (position, number) ->
                        val safePosition = position.coerceIn(suffixCursor, decoded.length)
                        if (safePosition > suffixCursor) {
                            replacement.add(COSString(encodeText(font, decoded.substring(suffixCursor, safePosition))))
                        }
                        replacement.add(number)
                        suffixCursor = safePosition
                    }
                    if (suffixCursor < decoded.length) {
                        replacement.add(COSString(encodeText(font, decoded.substring(suffixCursor))))
                    }
                    replacements += 1
                    return replacement
                }

                for (index in tokens.indices) {
                    val token = tokens[index]
                    if (token is Operator) {
                        when (token.name) {
                            "Tc" -> {
                                characterSpacing = (tokens.getOrNull(index - 1) as? COSNumber)?.floatValue() ?: 0f
                            }
                            "Tw" -> {
                                wordSpacing = (tokens.getOrNull(index - 1) as? COSNumber)?.floatValue() ?: 0f
                            }
                            "Tf" -> {
                                val fontName = tokens.getOrNull(index - 2) as? COSName
                                val fontSize = tokens.getOrNull(index - 1) as? COSNumber
                                activeFont = fontName?.let { page.resources?.getFont(it) }
                                activeFontSize = fontSize?.floatValue() ?: 0f
                            }
                            "Tj" -> {
                                val operandIndex = index - 1
                                val string = tokens.getOrNull(operandIndex) as? COSString
                                if (string != null) {
                                    val decoded = decodeText(string, activeFont ?: throw IllegalArgumentException("The selected text has no active PDF font."))
                                    var match = decoded.indexOf(oldText)
                                    while (match >= 0) {
                                        val currentOccurrence = occurrenceCursor++
                                        if (selectedOccurrence == null || currentOccurrence == selectedOccurrence) {
                                            replaceOperand(decoded, match)?.let {
                                                tokens[operandIndex] = it
                                                tokens[index] = Operator.getOperator("TJ")
                                            }
                                            break
                                        }
                                        match = decoded.indexOf(oldText, match + oldText.length)
                                    }
                                }
                            }
                            "TJ" -> {
                                val operandIndex = index - 1
                                val array = tokens.getOrNull(operandIndex) as? COSArray
                                if (array != null) {
                                    val rewrittenArray = COSArray()
                                    var itemIndex = 0
                                    while (itemIndex < array.size()) {
                                        val groupStart = itemIndex
                                        if (array.getObject(itemIndex) !is COSString) {
                                            rewrittenArray.add(array.getObject(itemIndex))
                                            itemIndex++
                                            continue
                                        }

                                        val combined = StringBuilder()
                                        val adjustments = ArrayList<Pair<Int, COSNumber>>()
                                        while (itemIndex < array.size()) {
                                            when (val part = array.getObject(itemIndex)) {
                                                is COSString -> combined.append(
                                                    decodeText(
                                                        part,
                                                        activeFont ?: throw IllegalArgumentException(
                                                            "The selected text has no active PDF font."
                                                        )
                                                    )
                                                )
                                                is COSNumber -> adjustments += combined.length to part
                                                else -> break
                                            }
                                            itemIndex++
                                        }

                                        val combinedText = combined.toString()
                                        var first = combinedText.indexOf(oldText)
                                        var updated: COSArray? = null
                                        while (first >= 0) {
                                            val currentOccurrence = occurrenceCursor++
                                            if (selectedOccurrence == null || currentOccurrence == selectedOccurrence) {
                                                updated = replaceOperand(combinedText, first, adjustments)
                                                break
                                            }
                                            first = combinedText.indexOf(oldText, first + oldText.length)
                                        }
                                        if (updated != null) {
                                            for (replacementIndex in 0 until updated.size()) {
                                                rewrittenArray.add(updated.getObject(replacementIndex))
                                            }
                                        } else {
                                            for (originalIndex in groupStart until itemIndex) {
                                                rewrittenArray.add(array.getObject(originalIndex))
                                            }
                                        }
                                    }
                                    tokens[operandIndex] = rewrittenArray
                                }
                            }
                        }
                    }
                }

                require(replacements == 1) {
                    when {
                        replacements > 1 -> "The selected text appears in multiple PDF text objects. Edit was cancelled to avoid changing the wrong text."
                        else -> "The selected text could not be found as an editable native PDF text object. It may be scanned, outlined, encoded with a custom font, or split across PDF text runs."
                    }
                }

                val rewritten = PDStream(document)
                rewritten.createOutputStream(COSName.FLATE_DECODE).use { stream ->
                    ContentStreamWriter(stream).writeTokens(tokens)
                }
                page.setContents(rewritten)
                }
                // Save through a fresh document containing only the edited pages.
                // Saving the loaded document would keep the replaced text operand
                // reachable through catalog/annotation references to the old page
                // objects. Annotations on the pages are preserved in sanitized form;
                // document-level data (forms, outlines, metadata, embedded files)
                // is not carried over. See PdfFreshDocumentCopy.
                PdfFreshDocumentCopy.saveCopyOfPages(
                    document,
                    (0 until document.numberOfPages).toList(),
                    output,
                    preserveAnnotations = true
                )
            }
            output
        } catch (error: Exception) {
            output.delete()
            throw error
        } finally {
            source.delete()
        }
    }

    /**
     * Resolve the selected occurrence by glyph geometry, returning its zero-based occurrence
     * ordinal in PDF text extraction order. If geometry is ambiguous or cannot be mapped, fail
     * closed instead of deleting a different repeated word.
     */
    private fun findSelectedOccurrenceIndex(
        source: File,
        pageIndex: Int,
        selectedText: String,
        selection: RectF
    ): Int? {
        data class PositionedChar(val value: Char, val position: com.tom_roush.pdfbox.text.TextPosition)
        val glyphs = ArrayList<PositionedChar>()
        PDDocument.load(source).use { document ->
            val stripper = object : com.tom_roush.pdfbox.text.PDFTextStripper() {
                override fun processTextPosition(position: com.tom_roush.pdfbox.text.TextPosition) {
                    position.unicode.orEmpty().forEach { glyphs += PositionedChar(it, position) }
                    super.processTextPosition(position)
                }
            }
            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            stripper.getText(document)
        }
        if (selectedText.isEmpty() || glyphs.size < selectedText.length) return null
        val matches = ArrayList<Pair<Int, RectF>>()
        for (start in 0..(glyphs.size - selectedText.length)) {
            if (!selectedText.indices.all { glyphs[start + it].value == selectedText[it] }) continue
            val positions = glyphs.subList(start, start + selectedText.length).map { it.position }
            val bounds = RectF(
                positions.minOf { it.xDirAdj },
                positions.minOf { it.yDirAdj - it.heightDir },
                positions.maxOf { it.xDirAdj + it.widthDirAdj },
                positions.maxOf { it.yDirAdj }
            )
            matches += start to bounds
        }
        if (matches.isEmpty()) return null
        val ranked = matches.mapIndexedNotNull { occurrence, (_, bounds) ->
            val intersects = RectF.intersects(bounds, selection) ||
                bounds.contains(selection.centerX(), selection.centerY()) ||
                selection.contains(bounds.centerX(), bounds.centerY())
            if (!intersects) null else {
                val distance = kotlin.math.abs(bounds.centerX() - selection.centerX()) +
                    kotlin.math.abs(bounds.centerY() - selection.centerY())
                occurrence to distance
            }
        }.sortedBy { it.second }
        if (ranked.isEmpty()) return if (matches.size == 1) 0 else null
        if (ranked.size > 1 && kotlin.math.abs(ranked[0].second - ranked[1].second) < 0.5f) return null
        return ranked.first().first
    }

    /**
     * PDFBox deliberately does not implement PDFont.encode for Type 3 fonts. Their byte codes
     * are defined by the font's ToUnicode CMap, so reverse that map for characters already
     * represented by the source glyphs. This supports safe deletion/prefix/suffix preservation
     * without inventing glyphs or changing the source font.
     */
    private fun type3CodesForText(font: PDType3Font, text: String): List<Int> {
        if (text.isEmpty()) return emptyList()
        val unicodeByCode = (0..255).mapNotNull { code ->
            val unicode = runCatching { font.toUnicode(code) }.getOrNull()
            unicode?.takeIf { it.isNotEmpty() }?.let { code to it }
        }.sortedByDescending { it.second.length }
        val result = ArrayList<Int>()
        var offset = 0
        while (offset < text.length) {
            val match = unicodeByCode.firstOrNull { (_, unicode) -> text.startsWith(unicode, offset) }
                ?: throw IllegalArgumentException(
                    "The Type 3 font has no existing glyph mapping for the selected text. The PDF was not changed."
                )
            result += match.first
            offset += match.second.length
        }
        return result
    }

    private fun encodeText(font: PDFont, text: String): ByteArray {
        if (font !is PDType3Font) return font.encode(text)
        return type3CodesForText(font, text).map { it.toByte() }.toByteArray()
    }

    /** Decode each PDF character code through the active font's encoding/ToUnicode map.
     * COSString.string is not font-aware and can return different characters for Type 0,
     * custom-encoded and embedded subset fonts; using it caused hit-tested words to fail
     * matching the original content-stream operand.
     */
    private fun decodeText(value: COSString, font: PDFont): String {
        val input = ByteArrayInputStream(value.bytes)
        return buildString {
            while (input.available() > 0) {
                val code = font.readCode(input)
                val unicode = font.toUnicode(code)
                    ?: throw IllegalArgumentException(
                        "The active PDF font has no Unicode mapping for one or more selected characters."
                    )
                append(unicode)
            }
        }
    }

    private fun containsBengali(value: String): Boolean =
        value.any { it.code in 0x0980..0x09FF }

    private fun containsArabic(value: String): Boolean =
        value.any { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F || it.code in 0x08A0..0x08FF }

    private fun isSupportedSimpleText(value: String): Boolean {
        if (value.isEmpty()) return false
        var offset = 0
        while (offset < value.length) {
            val codePoint = value.codePointAt(offset)
            val supported = codePoint in 0x20..0x7E ||
                codePoint in 0x00A0..0x024F ||
                codePoint in 0x0300..0x036F || // Combining diacritical marks used by decomposed Latin text.
                codePoint in 0x1E00..0x1EFF || // Latin Extended Additional (e.g. Vietnamese).
                codePoint in 0x2000..0x206F ||
                codePoint in 0x2C60..0x2C7F || // Latin Extended-C.
                codePoint in 0xA720..0xA7FF || // Latin Extended-D.
                codePoint in 0xAB30..0xAB6F
            if (!supported) return false
            offset += Character.charCount(codePoint)
        }
        return true
    }

    private fun createOutputFile(fileName: String): File {
        val directory = File(context.filesDir, "documents").apply { if (!exists()) mkdirs() }
        val base = fileName.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .removeSuffix(".pdf").ifBlank { "Native_Text_Edited" }
        var candidate = File(directory, "$base.pdf")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base($suffix).pdf")
            suffix++
        }
        return candidate
    }
}
