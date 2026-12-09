package com.example.engine.pdfbox

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import io.github.artcraftandroid.pdfcraft.core.MobileSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/** Safely reads optional font names from malformed or incomplete PDF font dictionaries. */
internal fun safePdfFontName(readName: () -> String?): String =
    runCatching(readName).getOrNull().orEmpty()

/**
 * Paragraph-level native PDF editing backed by PdfCraft's Rust engine.
 *
 * PdfCraft parses page content (including text-bearing Form XObjects), lays out replacement
 * paragraphs, applies Unicode/font fallback, and writes a real PDF copy. This adapter deliberately
 * keeps the app's existing viewer and selection UI; it translates the selected phrase into the
 * paragraph operation exposed by PdfCraft's Android UniFFI API.
 *
 * PdfCraft's Android native build targets API 29. API 26-28 use the conservative PDFBox fallback.
 */
class PdfCraftNativeTextEditEngine(private val context: Context) {

    /** Test-visible trace for the selected-run style regression. */
    suspend fun replaceText(
        sourceUri: Uri,
        pageIndex: Int,
        oldText: String,
        newText: String,
        outputFileName: String,
        selectionBounds: RectF? = null
    ): File = withContext(Dispatchers.IO) {
        check(Build.VERSION.SDK_INT >= 29) {
            "The advanced PDF editing engine requires Android 10 or later."
        }
        require(pageIndex >= 0) { "Page index cannot be negative." }
        require(oldText.isNotBlank()) { "Select some existing PDF text first." }
        // Paragraph reflow is not a safe deletion primitive: an empty paragraph replacement
        // may repaint the paragraph area. Delete native text by rewriting its original Tj/TJ
        // operand instead; unsupported or ambiguous encodings are refused without a cover.
        // Scanned/OCR text follows the separate image-redaction path in the ViewModel.
        if (newText.isEmpty()) {
            return@withContext PdfNativeTextEditEngine(context).replaceText(
                sourceUri = sourceUri,
                pageIndex = pageIndex,
                oldText = oldText,
                newText = "",
                outputFileName = outputFileName,
                selectionBounds = selectionBounds
            )
        }

        val cacheInput = File(context.cacheDir, "pdfcraft-source-${System.nanoTime()}.pdf")
        val outputDirectory = File(context.filesDir, "documents").apply { mkdirs() }
        val safeName = File(outputFileName).name
            .replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .removeSuffix(".pdf")
            .ifBlank { "PdfCraft_Edit" }
        // Never delete an earlier user export when the same suggested filename is reused.
        var output = File(outputDirectory, "$safeName.pdf")
        var suffix = 1
        while (output.exists()) {
            output = File(outputDirectory, "$safeName($suffix).pdf")
            suffix++
        }

        val session = MobileSession()
        var sourceDocumentId: Long? = null
        var verificationDocumentId: Long? = null
        var completed = false
        try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(cacheInput).use { destination -> input.copyTo(destination) }
            } ?: throw IllegalArgumentException("Cannot open the source PDF.")

            val opened = session.open(cacheInput.absolutePath, null)
            val documentId = opened.id.toLong()
            sourceDocumentId = documentId
            require(pageIndex < opened.pages.size) { "The selected page does not exist." }

            val pageNumber = pageIndex + 1
            val listing = execute(
                session,
                "text_paragraphs",
                JSONObject().put("doc", documentId).put("page", pageNumber)
            )
            val paragraphs = listing.optJSONArray("paragraphs")
                ?: throw IllegalArgumentException("The PDF engine could not identify editable paragraphs on this page.")

            val needle = whitespaceTolerantPattern(oldText)
            val textCandidates = ArrayList<ParagraphMatch>()
            for (index in 0 until paragraphs.length()) {
                val paragraph = paragraphs.optJSONObject(index) ?: continue
                val paragraphText = paragraph.optString("editor_text")
                    .ifBlank { paragraph.optString("text") }
                if (paragraphText.isBlank()) continue
                val matches = needle.findAll(paragraphText).toList()
                if (matches.isNotEmpty()) {
                    textCandidates += ParagraphMatch(
                        number = paragraph.optInt("paragraph", index + 1),
                        originalText = paragraphText,
                        match = matches.singleOrNull(),
                        paragraph = paragraph
                    )
                }
            }

            // Resolve repeated words by the tapped page position. PdfCraft returns paragraph
            // rects in displayed-page points with a top-left origin, matching selection bounds.
            val locatedCandidates = if (selectionBounds != null) {
                textCandidates.filter { paragraphContainsSelection(it.paragraph, selectionBounds) }
            } else {
                textCandidates
            }
            // A tap rectangle can miss the paragraph by a few points because viewer scaling,
            // page rotation, or glyph bounds differ between the selection and native engine.
            // Recover only when the entire page has exactly one paragraph candidate AND that
            // paragraph contains exactly one textual occurrence. Never guess among duplicates.
            val candidatesToResolve = if (
                selectionBounds != null &&
                locatedCandidates.isEmpty() &&
                textCandidates.size == 1 &&
                textCandidates.single().match != null
            ) {
                textCandidates
            } else {
                locatedCandidates
            }
            val candidates = if (selectionBounds != null) {
                candidatesToResolve.map { candidate ->
                    if (candidate.match != null) candidate else candidate.copy(
                        match = matchOccurrenceAtPosition(
                            sourcePdf = cacheInput,
                            pageIndex = pageIndex,
                            selectedText = oldText,
                            paragraph = candidate.paragraph,
                            paragraphText = candidate.originalText,
                            matches = needle.findAll(candidate.originalText).toList(),
                            selection = selectionBounds
                        )
                    )
                }
            } else {
                candidatesToResolve
            }

            require(candidates.size == 1 && candidates.single().match != null) {
                when {
                    candidates.isEmpty() && selectionBounds != null ->
                        "The tapped text position could not be matched to an editable PDF paragraph. Tap the text again."
                    candidates.isEmpty() ->
                        "The selected words could not be matched to one editable PDF paragraph. Try selecting the text again."
                    else ->
                        "More than one text region overlaps the selection. Select the text again more precisely."
                }
            }
            val target = candidates.single()
            val selectedRange = target.match!!.range
            val replacementParagraph = target.originalText.replaceRange(selectedRange, newText)
            val sourceFonts = execute(
                session,
                "text_fonts",
                JSONObject().put("doc", documentId).put("page", pageNumber)
            ).optJSONArray("fonts") ?: JSONArray()
            val ranges = selectedRunStyleRanges(
                sourcePdf = cacheInput,
                pageIndex = pageIndex,
                selectedText = oldText,
                editorText = target.originalText,
                selectedStart = selectedRange.first,
                selectedEndExclusive = selectedRange.last + 1,
                replacementText = newText,
                selectionBounds = selectionBounds,
                sourceFonts = sourceFonts,
                session = session,
                documentId = documentId,
                pageNumber = pageNumber
            )
            // Preview and Apply receive the same explicit style range. This matters when the
            // selected run starts after a space owned by a differently styled preceding run.
            execute(
                session,
                "text_edit_layout",
                JSONObject()
                    .put("doc", documentId)
                    .put("page", pageNumber)
                    .put("paragraph", target.number)
                    .put("text", replacementParagraph)
                    .put("ranges", ranges)
            )

            execute(
                session,
                "text_edit",
                JSONObject()
                    .put("doc", documentId)
                    .put("page", pageNumber)
                    .put("paragraph", target.number)
                    .put("text", replacementParagraph)
                    .put("ranges", ranges)
            )

            execute(
                session,
                "doc_save",
                JSONObject()
                    .put("doc", documentId)
                    .put("path", output.absolutePath)
                    .put("full", true)
            )
            check(output.isFile && output.length() > 0L) {
                "The advanced PDF engine did not create a saved PDF."
            }

            val reopened = session.open(output.absolutePath, null)
            verificationDocumentId = reopened.id.toLong()
            val verified = execute(
                session,
                "text_paragraphs",
                JSONObject().put("doc", verificationDocumentId).put("page", pageNumber)
            ).optJSONArray("paragraphs") ?: JSONArray()
            val normalizedExpected = normalize(replacementParagraph)
            val savedText = buildString {
                for (index in 0 until verified.length()) {
                    val paragraph = verified.optJSONObject(index) ?: continue
                    append(' ')
                    append(paragraph.optString("editor_text").ifBlank { paragraph.optString("text") })
                }
            }
            val normalizedSaved = normalize(savedText)
            val isVerified = if (normalizedExpected.isEmpty()) {
                !normalizedSaved.contains(normalize(target.originalText))
            } else {
                normalizedSaved.contains(normalizedExpected)
            }
            check(isVerified) {
                "The edited PDF was saved but the replacement paragraph could not be verified after reopening."
            }

            completed = true
            output
        } finally {
            verificationDocumentId?.let { closeQuietly(session, it) }
            sourceDocumentId?.let { closeQuietly(session, it) }
            cacheInput.delete()
            if (!completed) output.delete()
        }
    }

    /**
     * PdfCraft preserves unchanged source runs automatically. A changed run normally inherits
     * the character immediately before the edit; when a selection begins after a space in another
     * style, that default is wrong. Add an explicit range for the replacement when the entire
     * selection belongs to one source-font run. Embedded source faces are selected by their
     * original PDF resource, not substituted with a generic standard family.
     */
    private fun selectedRunStyleRanges(
        sourcePdf: File,
        pageIndex: Int,
        selectedText: String,
        editorText: String,
        selectedStart: Int,
        selectedEndExclusive: Int,
        replacementText: String,
        selectionBounds: RectF?,
        sourceFonts: JSONArray,
        session: MobileSession,
        documentId: Long,
        pageNumber: Int
    ): JSONArray {
        data class Glyph(
            val text: String, val fontName: String, val fontSize: Float,
            val left: Float, val top: Float, val right: Float, val bottom: Float
        )
        val glyphs = ArrayList<Glyph>()
        val stripper = object : com.tom_roush.pdfbox.text.PDFTextStripper() {
            override fun processTextPosition(position: com.tom_roush.pdfbox.text.TextPosition) {
                val value = position.unicode.orEmpty()
                if (value.isNotEmpty()) glyphs += Glyph(
                    value, safePdfFontName { position.font.name }, position.fontSizeInPt,
                    position.xDirAdj, position.yDirAdj - position.heightDir,
                    position.xDirAdj + position.widthDirAdj, position.yDirAdj
                )
                super.processTextPosition(position)
            }
        }
        stripper.startPage = pageIndex + 1
        stripper.endPage = pageIndex + 1
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(sourcePdf).use { stripper.getText(it) }
        val wanted = selectedText.filterNot { it.isWhitespace() }.toList()
        if (wanted.isEmpty() || glyphs.isEmpty()) return JSONArray()
        val characters = glyphs.flatMap { glyph -> glyph.text.filterNot { it.isWhitespace() }.map { it to glyph } }
        if (wanted.size > characters.size) return JSONArray()
        val candidates = (0..(characters.size - wanted.size)).mapNotNull { index ->
            if (!wanted.indices.all { characters[index + it].first == wanted[it] }) return@mapNotNull null
            val selected = characters.subList(index, index + wanted.size).map { it.second }.distinct()
            val bounds = RectF(selected.minOf { it.left }, selected.minOf { it.top },
                selected.maxOf { it.right }, selected.maxOf { it.bottom })
            Triple(selected, bounds, index)
        }
        val chosen = if (selectionBounds != null) {
            candidates.filter { (_, bounds, _) ->
                RectF.intersects(bounds, selectionBounds) ||
                    bounds.contains(selectionBounds.centerX(), selectionBounds.centerY())
            }.minByOrNull { (_, bounds, _) ->
                kotlin.math.abs(bounds.centerX() - selectionBounds.centerX()) +
                    kotlin.math.abs(bounds.centerY() - selectionBounds.centerY())
            }
        } else candidates.singleOrNull()
        val selectedGlyphs = chosen?.first ?: return JSONArray()
        val sourceFont = selectedGlyphs.first().fontName
        if (selectedGlyphs.any { it.fontName != sourceFont }) return JSONArray()
        val sizes = selectedGlyphs.map { it.fontSize }.filter { it.isFinite() && it > 0f }.sorted()
        if (sizes.isEmpty()) return JSONArray()
        val sourceSize = sizes[sizes.size / 2]
        val font = sourceFont.lowercase()
        val family = when {
            font.contains("helvetica") || font.contains("arial") -> "helvetica"
            font.contains("times") -> "times"
            font.contains("courier") -> "courier"
            else -> null
        }
        val bold = font.contains("bold") || font.contains("black") || font.contains("demi")
        val italic = font.contains("italic") || font.contains("oblique")
        val startByte = editorText.substring(0, selectedStart).toByteArray(Charsets.UTF_8).size
        val endByte = startByte + replacementText.toByteArray(Charsets.UTF_8).size
        if (selectedEndExclusive <= selectedStart || startByte >= endByte) return JSONArray()
        val style = JSONObject().put("range", JSONArray().put(startByte).put(endByte)).put("size", sourceSize)
        // PdfCraft's validated text_fonts catalogue intentionally lists only embedded
        // sfnt programs it can safely shape. Some valid PDF source fonts (including Type0
        // resources produced by PDFBox) may be omitted from that catalogue. The source page
        // resource is still a valid font_resource for text_edit, so resolve the exact PDF
        // resource by its BaseFont name before falling back to a generic standard family.
        val fullFaceResource = importMatchingFullFace(
            session = session,
            documentId = documentId,
            pageNumber = pageNumber,
            sourceFontName = sourceFont
        )
        // A subset resource cannot encode glyphs absent from its embedded program.
        // Prefer the exact matching full face for the changed run; unchanged source runs
        // remain untouched by PdfCraft. The exported PDF may use the non-subset face name
        // (Roboto-Regular rather than AAADMC+Roboto-Regular), but it is the same family.
        // Fall back to the source resource only when no matching full face was imported.
        val sourceResource = fullFaceResource
            ?: matchingEmbeddedFontResource(sourceFonts, sourceFont)
            ?: matchingPdfFontResource(sourcePdf, pageIndex, sourceFont)
        android.util.Log.d(
            "PdfFontMatch",
            "sourceFont=$sourceFont fonts=$sourceFonts matchedResource=$sourceResource"
        )
        if (sourceResource != null) {
            style.put("font_resource", sourceResource)
        } else if (family != null) {
            // Base-14 fonts are not embedded in the PDF; keep the existing standard-family
            // mapping as a compatibility fallback for those resources.
            style.put("font", family).put("bold", bold).put("italic", italic)
        }
        return JSONArray().put(style)
    }

    /**
     * A PDF subset may not contain glyphs needed by newly inserted text. Discover an
     * openly licensed full installed face with the same family and register it in the
     * document; PdfCraft then completes the source subset without changing its identity.
     */
    private fun importMatchingFullFace(
        session: MobileSession,
        documentId: Long,
        pageNumber: Int,
        sourceFontName: String
    ): String? {
        val wanted = normalizeFontIdentity(sourceFontName)
        if (wanted.isEmpty()) return null
        return try {
            val discovered = execute(session, "text_font_files", JSONObject())
                .optJSONArray("fonts")
            if (discovered == null) {
                android.util.Log.w("PdfFontMatch", "text_font_files returned no fonts array for source=$sourceFontName")
                return null
            }
            val candidates = (0 until discovered.length()).mapNotNull { discovered.optJSONObject(it) }
            android.util.Log.d(
                "PdfFontMatch",
                "font discovery count=${candidates.size}; wanted=$wanted; entries=" +
                    candidates.joinToString { font ->
                        "${font.optString("font")}/${font.optString("family")}@${font.optString("path")}"
                    }
            )
            val candidate = candidates.firstOrNull { font ->
                val identity = normalizeFontIdentity(font.optString("font").ifBlank { font.optString("family") })
                identity == wanted
            }
            // Android's system Roboto files are directly readable by the app but are not
            // necessarily included in PdfCraft's embeddable-font discovery catalogue.
            // Use only exact, known face-name mappings; never substitute a different face.
            val discoveredPath = candidate?.optString("path")?.takeIf { it.isNotBlank() }
            val path = discoveredPath ?: knownAndroidSystemFontPath(sourceFontName)
            if (path == null) {
                android.util.Log.w("PdfFontMatch", "no full-face candidate or exact Android system face matched source=$sourceFontName wanted=$wanted")
                return null
            }
            if (candidate == null) {
                android.util.Log.d("PdfFontMatch", "using exact Android system font path=$path for source=$sourceFontName")
            }
            val imported = execute(
                session,
                "text_font_import",
                JSONObject().put("doc", documentId).put("page", pageNumber).put("path", path)
            )
            val resource = imported.optString("resource").takeIf { it.isNotBlank() }
            android.util.Log.d("PdfFontMatch", "font import path=$path response=$imported resource=$resource")
            resource
        } catch (error: Exception) {
            android.util.Log.e("PdfFontMatch", "full-face discovery/import failed for source=$sourceFontName", error)
            null
        }
    }

    /**
     * Resolve the original page font resource directly from the PDF when PdfCraft's
     * validated sfnt catalogue omits a source face. The returned resource key is the same
     * page-level key accepted by text_edit.font_resource; no font is synthesized or substituted.
     */
    private fun matchingPdfFontResource(sourcePdf: File, pageIndex: Int, sourceFontName: String): String? {
        val wanted = normalizeFontIdentity(sourceFontName)
        if (wanted.isEmpty()) return null
        return runCatching {
            com.tom_roush.pdfbox.pdmodel.PDDocument.load(sourcePdf).use { document ->
                val resources = document.getPage(pageIndex).resources ?: return@use null
                resources.fontNames.firstNotNullOfOrNull { resourceName ->
                    val font = runCatching { resources.getFont(resourceName) }.getOrNull() ?: return@firstNotNullOfOrNull null
                    // Only embedded PDF programs are safe to reuse as font_resource.
                    // Base-14 Helvetica/Times/Courier resources are not embedded programs;
                    // PdfCraft may resolve their resource key to a regular face and discard
                    // the selected run's bold/italic flags. Use the explicit face mapping below.
                    if (!font.isEmbedded) return@firstNotNullOfOrNull null
                    val face = safePdfFontName { font.name }
                    resourceName.name.takeIf { normalizeFontIdentity(face) == wanted }
                }
            }
        }.getOrNull()
    }

    private fun matchingEmbeddedFontResource(fonts: JSONArray, sourceFontName: String): String? {
        val wanted = normalizeFontIdentity(sourceFontName)
        if (wanted.isEmpty()) return null
        for (index in 0 until fonts.length()) {
            val font = fonts.optJSONObject(index) ?: continue
            if (font.optBoolean("preview_only", false)) continue
            // PdfCraft's text_fonts catalogue names the PDF face as "face"
            // (for example "Roboto-Regular"), not the automation/UI "font" label.
            // Accept the documented face field first, retaining aliases for older bindings.
            val faceNames = listOf(
                font.optString("face"),
                font.optString("font"),
                font.optString("font_name"),
                font.optString("name")
            ).filter { it.isNotBlank() }
            val resource = font.optString("resource").ifBlank { font.optString("font_resource") }
            android.util.Log.d(
                "PdfFontMatch",
                "candidateFaces=$faceNames resource=$resource wanted=$wanted previewOnly=${font.optBoolean("preview_only", false)}"
            )
            if (faceNames.any { normalizeFontIdentity(it) == wanted } && resource.isNotBlank()) return resource
        }
        return null
    }

    /**
     * Resolve only exact Android Roboto faces. This is a fallback for devices where
     * text_font_files does not enumerate /system/fonts, not a generic font substitution.
     */
    private fun knownAndroidSystemFontPath(sourceFontName: String): String? {
        val identity = normalizeFontIdentity(sourceFontName)
        val fileName = when (identity) {
            "robotoregular" -> "Roboto-Regular.ttf"
            "robotobold" -> "Roboto-Bold.ttf"
            "robotoitalic" -> "Roboto-Italic.ttf"
            "robotobolditalic" -> "Roboto-BoldItalic.ttf"
            else -> return null
        }
        return File("/system/fonts", fileName).takeIf { it.isFile }?.absolutePath
    }

    private fun normalizeFontIdentity(name: String): String =
        name.substringAfterLast('+').lowercase().filter { it.isLetterOrDigit() }

    /**
     * When the same single word occurs more than once inside one paragraph, map the tapped
     * rectangle to the matching glyph occurrence, then use that occurrence's text range.
     */
    private fun matchOccurrenceAtPosition(
        sourcePdf: File,
        pageIndex: Int,
        selectedText: String,
        paragraph: JSONObject,
        paragraphText: String,
        matches: List<MatchResult>,
        selection: RectF
    ): MatchResult? {
        if (matches.size < 2 || selectedText.any { it.isWhitespace() }) return null
        val rect = paragraph.optJSONArray("rect") ?: return null
        if (rect.length() < 4) return null
        val paragraphRect = RectF(
            rect.optDouble(0).toFloat(),
            rect.optDouble(1).toFloat(),
            rect.optDouble(2).toFloat(),
            rect.optDouble(3).toFloat()
        )
        data class Glyph(val char: Char, val x: Float, val top: Float, val right: Float, val bottom: Float)
        val glyphs = ArrayList<Glyph>()
        val stripper = object : com.tom_roush.pdfbox.text.PDFTextStripper() {
            override fun processTextPosition(position: com.tom_roush.pdfbox.text.TextPosition) {
                val value = position.unicode.orEmpty()
                value.forEach { character ->
                    glyphs += Glyph(
                        character,
                        position.xDirAdj,
                        position.yDirAdj - position.heightDir,
                        position.xDirAdj + position.widthDirAdj,
                        position.yDirAdj
                    )
                }
                super.processTextPosition(position)
            }
        }
        stripper.startPage = pageIndex + 1
        stripper.endPage = pageIndex + 1
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(sourcePdf).use { stripper.getText(it) }

        val wanted = selectedText.toList()
        if (wanted.isEmpty() || wanted.size > glyphs.size) return null
        val occurrences = (0..(glyphs.size - wanted.size)).mapNotNull { start ->
            if (!wanted.indices.all { glyphs[start + it].char == wanted[it] }) return@mapNotNull null
            val run = glyphs.subList(start, start + wanted.size)
            val bounds = RectF(
                run.minOf { it.x },
                run.minOf { it.top },
                run.maxOf { it.right },
                run.maxOf { it.bottom }
            )
            if (!RectF.intersects(paragraphRect, bounds)) return@mapNotNull null
            bounds
        }.sortedWith(compareBy<RectF> { it.top }.thenBy { it.left })

        val selectedIndex = occurrences.indexOfFirst { RectF.intersects(it, selection) ||
            it.contains(selection.centerX(), selection.centerY()) }
        if (selectedIndex !in matches.indices) return null
        return matches[selectedIndex]
    }

    private fun paragraphContainsSelection(paragraph: JSONObject, selection: RectF): Boolean {
        val rect = paragraph.optJSONArray("rect") ?: return false
        if (rect.length() < 4) return false
        val left = rect.optDouble(0, Double.NaN).toFloat()
        val top = rect.optDouble(1, Double.NaN).toFloat()
        val right = rect.optDouble(2, Double.NaN).toFloat()
        val bottom = rect.optDouble(3, Double.NaN).toFloat()
        if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return false
        if (right <= left || bottom <= top) return false
        val expanded = RectF(left - 3f, top - 3f, right + 3f, bottom + 3f)
        return expanded.contains(selection.centerX(), selection.centerY()) ||
            RectF.intersects(expanded, selection)
    }

    private fun execute(session: MobileSession, tool: String, args: JSONObject): JSONObject {
        val raw = session.execute(tool, args.toString())
        return JSONObject(raw)
    }

    private fun closeQuietly(session: MobileSession, documentId: Long) {
        runCatching {
            session.execute(
                "doc_close",
                JSONObject().put("doc", documentId).put("discard_changes", true).toString()
            )
        }
    }

    private fun whitespaceTolerantPattern(text: String): Regex {
        val parts = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        require(parts.isNotEmpty()) { "Select some existing PDF text first." }
        return Regex(parts.joinToString("\\s+") { Regex.escape(it) })
    }

    private fun normalize(text: String): String =
        text.replace(Regex("\\s+"), " ").trim()

    private data class ParagraphMatch(
        val number: Int,
        val originalText: String,
        val match: MatchResult?,
        val paragraph: JSONObject
    )
}

/** Keeps API 26-28 install compatibility while routing newer devices through PdfCraft. */
class PdfTextEditEngine(context: Context) {
    private val pdfCraft = PdfCraftNativeTextEditEngine(context)
    private val pdfBoxFallback = PdfNativeTextEditEngine(context)

    suspend fun replaceText(
        sourceUri: Uri,
        pageIndex: Int,
        oldText: String,
        newText: String,
        outputFileName: String,
        selectionBounds: RectF? = null
    ): File {
        if (Build.VERSION.SDK_INT < 29) {
            return pdfBoxFallback.replaceText(sourceUri, pageIndex, oldText, newText, outputFileName, selectionBounds)
        }
        return try {
            pdfCraft.replaceText(sourceUri, pageIndex, oldText, newText, outputFileName, selectionBounds)
        } catch (engineError: Exception) {
            val message = engineError.message.orEmpty().lowercase()
            val canUseNativeFallback = selectionBounds != null && (
                message.contains("tapped text position could not be matched") ||
                    message.contains("not implemented: type3")
                )
            if (!canUseNativeFallback) throw engineError
            try {
                // PdfCraft's paragraph layer can reject valid PDFs whose text is split into
                // positioned runs, and its Type 3 encoder cannot write existing source glyphs.
                // The PDFBox path edits the original Tj/TJ operands using the actual tap bounds.
                pdfBoxFallback.replaceText(
                    sourceUri = sourceUri,
                    pageIndex = pageIndex,
                    oldText = oldText,
                    newText = newText,
                    outputFileName = outputFileName,
                    selectionBounds = selectionBounds
                )
            } catch (fallbackError: Exception) {
                fallbackError.addSuppressed(engineError)
                throw fallbackError
            }
        }
    }
}

// Trigger CI for corrected PdfCraft patch after hunk context-count fix.

// CI trigger: validate PdfCraft patch EOF newline.
