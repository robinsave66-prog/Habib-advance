package com.example.feature.pdfeditor

import com.example.core.state.DraftFiles
import com.example.engine.editor.EditorElement
import com.example.engine.editor.EditorElementCodec
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** Complete unsaved PDF-editor state, including overlays and text highlights. */
data class EditorDraftSnapshot(
    val elementsByPage: Map<Int, List<EditorElement>>,
    val highlightsByPage: Map<Int, List<PdfTextHighlight>>,
    /** False for version-1 drafts, which predate highlight persistence. */
    val hasHighlightState: Boolean
)

object EditorDraftStore {

    private const val DRAFT_FILE_PREFIX = "editor_draft_v1_"
    private const val LEGACY_DRAFT_FILE_NAME = "editor_draft_v1.txt"
    private const val HEADER = "HABIB_EDITOR_DRAFT"
    private const val VERSION = 2
    private const val LEGACY_VERSION = 1
    private const val MAX_ELEMENTS = 10_000
    private const val MAX_HIGHLIGHTS = 10_000
    private const val MAX_RECTS_PER_HIGHLIGHT = 10_000

    fun draftFile(filesDir: File, documentUri: String): File =
        File(filesDir, DRAFT_FILE_PREFIX + documentKey(documentUri) + ".txt")

    private fun documentKey(documentUri: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(documentUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun save(
        file: File,
        documentUri: String,
        elementsByPage: Map<Int, List<EditorElement>>,
        highlightsByPage: Map<Int, List<PdfTextHighlight>> = emptyMap()
    ): Boolean = DraftFiles.writeAtomically(
        file,
        serialize(documentUri, elementsByPage, highlightsByPage)
    )

    /** Backward-compatible elements-only view for existing callers/tests. */
    fun load(file: File, documentUri: String): Map<Int, List<EditorElement>>? =
        loadSnapshot(file, documentUri)?.elementsByPage

    /**
     * Loads this document's complete draft. A legacy global draft is migrated
     * only after its embedded URI matches and the per-document write succeeds.
     */
    fun loadSnapshot(file: File, documentUri: String): EditorDraftSnapshot? {
        val currentText = DraftFiles.read(file)
        if (currentText != null) return deserializeSnapshot(currentText, documentUri)

        val legacyFile = File(file.parentFile, LEGACY_DRAFT_FILE_NAME)
        val legacyText = DraftFiles.read(legacyFile) ?: return null
        val legacyDraft = deserializeSnapshot(legacyText, documentUri) ?: return null
        if (!DraftFiles.writeAtomically(file, legacyText)) return null
        DraftFiles.clear(legacyFile)
        return legacyDraft
    }

    fun clear(file: File) = DraftFiles.clear(file)

    /**
     * PDF annotation IDs are regenerated when a PDF is read. Reattach a restored
     * draft highlight to the freshly-read baseline ID when its visible content
     * is unchanged, so unchanged marks are not mistaken for removals.
     */
    fun reconcileHighlightsWithBaseline(
        restored: Map<Int, List<PdfTextHighlight>>,
        baseline: Map<Int, List<PdfTextHighlight>>
    ): Map<Int, List<PdfTextHighlight>> {
        val matchedBaselineIds = mutableSetOf<String>()
        return restored.mapValues { (page, marks) ->
            marks.map { mark ->
                val match = baseline[page].orEmpty().firstOrNull { original ->
                    original.id !in matchedBaselineIds &&
                        original.bounds == mark.bounds &&
                        original.color == mark.color &&
                        original.opacity == mark.opacity
                }
                if (match == null) mark else {
                    matchedBaselineIds += match.id
                    mark.copy(id = match.id)
                }
            }
        }
    }

    fun serialize(
        documentUri: String,
        elementsByPage: Map<Int, List<EditorElement>>,
        highlightsByPage: Map<Int, List<PdfTextHighlight>> = emptyMap()
    ): String {
        val out = StringBuilder()
        out.append(HEADER).append('\t').append(VERSION).append('\n')
        out.append(enc(documentUri)).append('\n')
        var elementCount = 0
        for ((page, elements) in elementsByPage.toSortedMap()) {
            for (element in elements) {
                require(++elementCount <= MAX_ELEMENTS) { "Too many editor elements in draft." }
                out.append(EditorElementCodec.serializeElement(page, element)).append('\n')
            }
        }
        var highlightCount = 0
        for ((page, highlights) in highlightsByPage.toSortedMap()) {
            for (highlight in highlights) {
                require(++highlightCount <= MAX_HIGHLIGHTS) { "Too many highlights in draft." }
                require(highlight.pageIndex == page)
                require(highlight.bounds.size <= MAX_RECTS_PER_HIGHLIGHT)
                out.append("H").append('\t')
                    .append(page).append('\t')
                    .append(enc(highlight.id)).append('\t')
                    .append(highlight.color).append('\t')
                    .append(highlight.opacity).append('\t')
                    .append(highlight.bounds.size)
                for (rect in highlight.bounds) {
                    out.append('\t').append(rect.left)
                        .append('\t').append(rect.top)
                        .append('\t').append(rect.right)
                        .append('\t').append(rect.bottom)
                }
                out.append('\n')
            }
        }
        return out.toString()
    }

    fun deserialize(text: String, documentUri: String): Map<Int, List<EditorElement>>? =
        deserializeSnapshot(text, documentUri)?.elementsByPage

    fun deserializeSnapshot(text: String, documentUri: String): EditorDraftSnapshot? =
        runCatching {
            val lines = text.lineSequence().filter { it.isNotEmpty() }.toList()
            require(lines.size >= 2)
            val header = lines[0].split('\t')
            require(header.size == 2 && header[0] == HEADER)
            val version = header[1].toInt()
            require(version == VERSION || version == LEGACY_VERSION)
            require(dec(lines[1]) == documentUri)

            val elements = sortedMapOf<Int, MutableList<EditorElement>>()
            val highlights = sortedMapOf<Int, MutableList<PdfTextHighlight>>()
            var elementCount = 0
            var highlightCount = 0
            for (line in lines.drop(2)) {
                if (line.startsWith("H\t")) {
                    require(version >= VERSION)
                    require(++highlightCount <= MAX_HIGHLIGHTS)
                    val fields = line.split('\t')
                    require(fields.size >= 6)
                    val page = fields[1].toInt()
                    require(page >= 0)
                    val rectCount = fields[5].toInt()
                    require(rectCount in 1..MAX_RECTS_PER_HIGHLIGHT)
                    require(fields.size == 6 + rectCount * 4)
                    val rects = (0 until rectCount).map { index ->
                        val offset = 6 + index * 4
                        PdfHighlightRect(
                            left = fields[offset].toFloat(),
                            top = fields[offset + 1].toFloat(),
                            right = fields[offset + 2].toFloat(),
                            bottom = fields[offset + 3].toFloat()
                        )
                    }.also { bounds ->
                        require(bounds.all { rect ->
                            rect.left.isFinite() && rect.top.isFinite() &&
                                rect.right.isFinite() && rect.bottom.isFinite() &&
                                rect.left <= rect.right && rect.top <= rect.bottom
                        })
                    }
                    val opacity = fields[4].toFloat()
                    require(opacity.isFinite() && opacity in 0f..1f)
                    val highlight = PdfTextHighlight(
                        id = dec(fields[2]),
                        pageIndex = page,
                        bounds = rects,
                        color = fields[3].toLong(),
                        opacity = opacity
                    )
                    highlights.getOrPut(page) { mutableListOf() }.add(highlight)
                } else {
                    require(++elementCount <= MAX_ELEMENTS)
                    val element = EditorElementCodec.deserializeElement(line) ?: continue
                    if (element.pageIndex >= 0) {
                        elements.getOrPut(element.pageIndex) { mutableListOf() }.add(element)
                    }
                }
            }
            EditorDraftSnapshot(elements, highlights, version >= VERSION)
        }.getOrNull()

    private fun enc(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun dec(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
}
