package com.example.feature.pdfeditor

import com.example.core.state.DraftFiles
import com.example.engine.editor.EditorElement
import com.example.engine.editor.EditorElementCodec
import java.io.File
import java.util.Base64
import java.security.MessageDigest

/**
 * Autosaved overlay-element draft for the PDF editor, keyed to the source
 * document URI. Restored when the same document is reopened (including
 * after process death); cleared on export or explicit discard.
 *
 * Only overlay elements are stored here. When an operation replaces the
 * source PDF, EditorSourceRecoveryStore first restores that matching working
 * PDF; this overlay draft is then applied to the recovered page structure.
 */
object EditorDraftStore {

    private const val DRAFT_FILE_PREFIX = "editor_draft_v1_"
    private const val LEGACY_DRAFT_FILE_NAME = "editor_draft_v1.txt"
    private const val HEADER = "HABIB_EDITOR_DRAFT"
    private const val VERSION = 1
    private const val MAX_ELEMENTS = 10_000

    /** One durable draft per source URI, so opening another PDF cannot overwrite it. */
    fun draftFile(filesDir: File, documentUri: String): File =
        File(filesDir, DRAFT_FILE_PREFIX + documentKey(documentUri) + ".txt")

    private fun documentKey(documentUri: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(documentUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    fun save(file: File, documentUri: String, elementsByPage: Map<Int, List<EditorElement>>): Boolean =
        DraftFiles.writeAtomically(file, serialize(documentUri, elementsByPage))

    /** Elements for [documentUri], or null if no matching draft exists. */
    fun load(file: File, documentUri: String): Map<Int, List<EditorElement>>? {
        val currentText = DraftFiles.read(file)
        if (currentText != null) return deserialize(currentText, documentUri)

        // Migrate the previous single-draft format only when it belongs to
        // this exact document. Keep the legacy file if validation or writing fails.
        val legacyFile = File(file.parentFile, LEGACY_DRAFT_FILE_NAME)
        val legacyText = DraftFiles.read(legacyFile) ?: return null
        val legacyDraft = deserialize(legacyText, documentUri) ?: return null
        if (!DraftFiles.writeAtomically(file, legacyText)) return null
        DraftFiles.clear(legacyFile)
        return legacyDraft
    }

    fun clear(file: File) = DraftFiles.clear(file)

    fun serialize(documentUri: String, elementsByPage: Map<Int, List<EditorElement>>): String {
        val out = StringBuilder()
        out.append(HEADER).append('\t').append(VERSION).append('\n')
        out.append(enc(documentUri)).append('\n')
        for ((page, elements) in elementsByPage.toSortedMap()) {
            for (element in elements) {
                out.append(EditorElementCodec.serializeElement(page, element)).append('\n')
            }
        }
        return out.toString()
    }

    fun deserialize(text: String, documentUri: String): Map<Int, List<EditorElement>>? =
        runCatching {
            val lines = text.lineSequence().filter { it.isNotEmpty() }.toList()
            require(lines.size >= 2)
            val header = lines[0].split('\t')
            require(header.size == 2 && header[0] == HEADER && header[1].toInt() == VERSION)
            require(dec(lines[1]) == documentUri)
            val result = sortedMapOf<Int, MutableList<EditorElement>>()
            var count = 0
            for (line in lines.drop(2)) {
                if (++count > MAX_ELEMENTS) break
                val element = EditorElementCodec.deserializeElement(line) ?: continue
                if (element.pageIndex >= 0) {
                    result.getOrPut(element.pageIndex) { mutableListOf() }.add(element)
                }
            }
            result
        }.getOrNull()

    private fun enc(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun dec(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
}
