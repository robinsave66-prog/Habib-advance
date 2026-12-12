package com.example.feature.pdfeditor

import com.example.core.state.DraftFiles
import java.io.File
import java.util.Base64

/**
 * Maps the URI originally opened by the user to the latest app-private PDF
 * produced by source-replacing editor operations. The PDF itself lives in
 * files/documents; this small manifest lets the editor find it after process
 * death or an app restart.
 */
object EditorSourceRecoveryStore {

    const val RECOVERY_FILE_NAME = "editor_source_recovery_v1.txt"
    private const val HEADER = "HABIB_EDITOR_SOURCE_RECOVERY"
    private const val VERSION = 1

    fun manifestFile(filesDir: File): File = File(filesDir, RECOVERY_FILE_NAME)

    fun save(filesDir: File, originalDocumentUri: String, workingPdf: File): Boolean {
        val documentsDir = File(filesDir, "documents").canonicalFile
        val candidate = runCatching { workingPdf.canonicalFile }.getOrNull() ?: return false
        if (candidate.parentFile != documentsDir || !candidate.isFile ||
            candidate.length() <= 0L || !candidate.extension.equals("pdf", ignoreCase = true)
        ) return false

        val payload = listOf(
            "$HEADER\t$VERSION",
            encode(originalDocumentUri),
            encode(candidate.name)
        ).joinToString("\n", postfix = "\n")
        return DraftFiles.writeAtomically(manifestFile(filesDir), payload)
    }

    /** Returns only a validated PDF directly inside files/documents. */
    fun load(filesDir: File, originalDocumentUri: String): File? {
        val manifest = manifestFile(filesDir)
        val text = DraftFiles.read(manifest) ?: return null
        val parsed = runCatching {
            val lines = text.lineSequence().filter { it.isNotEmpty() }.toList()
            require(lines.size == 3)
            val header = lines[0].split('\\t')
            require(header.size == 2 && header[0] == HEADER && header[1].toInt() == VERSION)
            decode(lines[1]) to decode(lines[2])
        }.getOrElse {
            DraftFiles.clear(manifest)
            return null
        }
        // Opening another PDF must not erase the recovery record for this one.
        if (parsed.first != originalDocumentUri) return null
        return runCatching {
            val name = parsed.second
            require(name.isNotBlank() && File(name).name == name && name.endsWith(".pdf", ignoreCase = true))
            val documentsDir = File(filesDir, "documents").canonicalFile
            val candidate = File(documentsDir, name).canonicalFile
            require(candidate.parentFile == documentsDir && candidate.isFile && candidate.length() > 0L)
            candidate
        }.getOrElse {
            DraftFiles.clear(manifest)
            null
        }
    }

    fun clear(filesDir: File) = DraftFiles.clear(manifestFile(filesDir))

    private fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun decode(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
}
