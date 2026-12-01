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
        require(newText.isNotEmpty()) { "Replacement text cannot be empty." }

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
            val candidates = if (selectionBounds != null) {
                locatedCandidates.map { candidate ->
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
                locatedCandidates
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
            val ranges = selectedRunStyleRanges(
                sourcePdf = cacheInput,
                pageIndex = pageIndex,
                selectedText = oldText,
                editorText = target.originalText,
                selectedStart = selectedRange.first,
                selectedEndExclusive = selectedRange.last + 1,
                replacementText = newText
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
            val normalizedExpected = normalize(newText)
            val savedText = buildString {
                for (index in 0 until verified.length()) {
                    val paragraph = verified.optJSONObject(index) ?: continue
                    append(' ')
                    append(paragraph.optString("editor_text").ifBlank { paragraph.optString("text") })
                }
            }
            check(normalize(savedText).contains(normalizedExpected)) {
                "The edited PDF was saved but the replacement text could not be verified after reopening."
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
     * selection belongs to one supported standard-font run.
     */
    private fun selectedRunStyleRanges(
        sourcePdf: File,
        pageIndex: Int,
        selectedText: String,
        editorText: String,
        selectedStart: Int,
        selectedEndExclusive: Int,
        replacementText: String
    ): JSONArray {
        // Paragraph/line summaries expose only a base style. A mixed-style paragraph
        // therefore cannot identify the selected run. Read the actual source glyphs
        // from PDFBox and use the font attached to the selected characters.
        data class Glyph(val text: String, val fontName: String)
        val glyphs = ArrayList<Glyph>()
        val stripper = object : com.tom_roush.pdfbox.text.PDFTextStripper() {
            override fun processTextPosition(position: com.tom_roush.pdfbox.text.TextPosition) {
                val value = position.unicode ?: ""
                if (value.isNotEmpty()) {
                    // Some real-world PDFs contain font dictionaries without a BaseFont name.
                    // PDFBox then returns null from getName(); Kotlin's non-null interop used
                    // to throw before the replacement could be saved. An unnamed font simply
                    // has no safe standard-family override, so let PdfCraft retain its fallback.
                    val fontName = safePdfFontName { position.font.name }
                    glyphs += Glyph(value, fontName)
                }
                super.processTextPosition(position)
            }
        }
        stripper.startPage = pageIndex + 1
        stripper.endPage = pageIndex + 1
        com.tom_roush.pdfbox.pdmodel.PDDocument.load(sourcePdf).use { document ->
            stripper.getText(document)
        }
        if (glyphs.isEmpty()) return JSONArray()

        // TextPosition callbacks do not include the synthetic spaces PDFTextStripper
        // inserts between separate showText operations. Match the selected phrase by
        // its non-whitespace characters so run boundaries do not shift the glyph offsets.
        val selectedCharacters = selectedText.filterNot { it.isWhitespace() }
        if (selectedCharacters.isEmpty()) return JSONArray()
        val characterGlyphs = glyphs.flatMap { glyph ->
            glyph.text.filterNot { it.isWhitespace() }.map { character -> character to glyph }
        }
        val wanted = selectedCharacters.toList()
        if (wanted.size > characterGlyphs.size) return JSONArray()
        val starts = (0..(characterGlyphs.size - wanted.size)).filter { start ->
            wanted.indices.all { offset -> characterGlyphs[start + offset].first == wanted[offset] }
        }
        // Do not guess when the selected phrase appears more than once on the page.
        if (starts.size != 1) return JSONArray()
        val selectedGlyphs = characterGlyphs
            .subList(starts.single(), starts.single() + wanted.size)
            .map { it.second }
            .distinct()
        val sourceFont = selectedGlyphs.first().fontName
        if (selectedGlyphs.any { it.fontName != sourceFont }) return JSONArray()

        val font = sourceFont.lowercase()
        val family = when {
            font.contains("helvetica") || font.contains("arial") -> "helvetica"
            font.contains("times") -> "times"
            font.contains("courier") -> "courier"
            else -> return JSONArray()
        }
        val bold = font.contains("bold") || font.contains("black") || font.contains("demi")
        val italic = font.contains("italic") || font.contains("oblique")
        val startByte = editorText.substring(0, selectedStart).toByteArray(Charsets.UTF_8).size
        val endByte = startByte + replacementText.toByteArray(Charsets.UTF_8).size
        if (startByte >= endByte || selectedEndExclusive <= selectedStart) return JSONArray()

        val result = JSONArray().put(
            JSONObject()
                .put("range", JSONArray().put(startByte).put(endByte))
                .put("font", family)
                .put("bold", bold)
                .put("italic", italic)
        )
        return result
    }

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
        return if (Build.VERSION.SDK_INT >= 29) {
            pdfCraft.replaceText(sourceUri, pageIndex, oldText, newText, outputFileName, selectionBounds)
        } else {
            pdfBoxFallback.replaceText(sourceUri, pageIndex, oldText, newText, outputFileName)
        }
    }
}
