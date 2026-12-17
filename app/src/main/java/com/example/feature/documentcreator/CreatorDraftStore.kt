package com.example.feature.documentcreator

import com.example.core.state.DraftFiles
import com.example.engine.editor.EditorElement
import com.example.engine.editor.EditorElementCodec
import java.io.File
import java.util.Base64

/**
 * Serializable snapshot of the multi-page document creator.
 *
 * The creator previously kept ~40 pieces of state in plain `remember`, so
 * process death (or leaving the screen) destroyed the whole document.
 * This draft is autosaved to a file in internal storage and restored on
 * entry; it is cleared on successful export or explicit discard.
 *
 * Format: versioned, tab-separated lines. Free-text fields are Base64url
 * so arbitrary user text (newlines, tabs, Bengali/Arabic) round-trips
 * exactly. Pure JVM (no Android types) so it is unit-testable without
 * Robolectric.
 */
data class CreatorDraft(
    val title: String,
    val standardSize: PageStandardSize,
    val orientation: PageOrientation,
    val margins: PageMargins,
    val pageBgColorArgb: Long,
    val totalPages: Int,
    val currentPageIndex: Int,
    val elementsByPage: Map<Int, List<EditorElement>>,
    val savedAtMillis: Long = 0L
) {
    /** True when there is user work worth warning about / restoring. */
    val hasContent: Boolean
        get() = totalPages > 1 || elementsByPage.values.any { it.isNotEmpty() }
}

object CreatorDraftStore {

    const val DRAFT_FILE_NAME = "creator_draft_v1.txt"
    private const val HEADER = "HABIB_CREATOR_DRAFT"
    private const val VERSION = 1
    private const val MAX_PAGES = 500
    private const val MAX_ELEMENTS = 10_000

    fun draftFile(filesDir: File): File = File(filesDir, DRAFT_FILE_NAME)

    fun save(file: File, draft: CreatorDraft): Boolean =
        DraftFiles.writeAtomically(file, serialize(draft))

    fun load(file: File): CreatorDraft? =
        DraftFiles.read(file)?.let { deserialize(it) }

    fun clear(file: File) = DraftFiles.clear(file)

    fun serialize(draft: CreatorDraft): String {
        val out = StringBuilder()
        out.append(HEADER).append('\t').append(VERSION).append('\n')
        out.append('M')
            .append('\t').append(enc(draft.title))
            .append('\t').append(draft.standardSize.name)
            .append('\t').append(draft.orientation.name)
            .append('\t').append(draft.margins.name)
            .append('\t').append(draft.pageBgColorArgb)
            .append('\t').append(draft.totalPages)
            .append('\t').append(draft.currentPageIndex)
            .append('\t').append(draft.savedAtMillis)
            .append('\n')
        for ((page, elements) in draft.elementsByPage.toSortedMap()) {
            for (element in elements) {
                out.append(EditorElementCodec.serializeElement(page, element)).append('\n')
            }
        }
        return out.toString()
    }

    /** Returns null on any corruption / unknown version instead of throwing. */
    fun deserialize(text: String): CreatorDraft? = runCatching {
        val lines = text.lineSequence().filter { it.isNotEmpty() }.toList()
        require(lines.size >= 2)
        val header = lines[0].split('\t')
        require(header.size == 2 && header[0] == HEADER && header[1].toInt() == VERSION)

        val meta = lines[1].split('\t')
        require(meta.size == 9 && meta[0] == "M")
        val totalPages = meta[6].toInt().coerceIn(1, MAX_PAGES)
        val currentPageIndex = meta[7].toInt().coerceIn(0, totalPages - 1)

        val elementsByPage = sortedMapOf<Int, MutableList<EditorElement>>()
        var elementCount = 0
        for (line in lines.drop(2)) {
            if (++elementCount > MAX_ELEMENTS) break
            val element = EditorElementCodec.deserializeElement(line) ?: continue
            if (element.pageIndex in 0 until totalPages) {
                elementsByPage.getOrPut(element.pageIndex) { mutableListOf() }.add(element)
            }
        }

        CreatorDraft(
            title = dec(meta[1]),
            standardSize = enumOrDefault(meta[2], PageStandardSize.A4),
            orientation = enumOrDefault(meta[3], PageOrientation.PORTRAIT),
            margins = enumOrDefault(meta[4], PageMargins.NORMAL),
            pageBgColorArgb = meta[5].toLong(),
            totalPages = totalPages,
            currentPageIndex = currentPageIndex,
            elementsByPage = elementsByPage,
            savedAtMillis = meta[8].toLongOrNull() ?: 0L
        )
    }.getOrNull()

    private fun enc(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun dec(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(default)
}
