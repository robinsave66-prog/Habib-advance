package com.example.feature.pdfeditor

import com.example.core.state.DraftFiles
import java.io.File
import java.util.Base64
import java.security.MessageDigest

/**
 * Maps the URI originally opened by the user to the latest app-private PDF
 * produced by source-replacing editor operations. The PDF itself lives in
 * files/documents; this small manifest lets the editor find it after process
 * death or an app restart.
 */
object EditorSourceRecoveryStore {

    private const val RECOVERY_FILE_PREFIX = "editor_source_recovery_v1_"
    private const val LEGACY_RECOVERY_FILE_NAME = "editor_source_recovery_v1.txt"
    private const val HEADER = "HABIB_EDITOR_SOURCE_RECOVERY"
    private const val VERSION = 1

    /** Recovery manifests are isolated by original document URI. */
    fun manifestFile(filesDir: File, originalDocumentUri: String): File =
        File(filesDir, RECOVERY_FILE_PREFIX + documentKey(originalDocumentUri) + ".txt")

    private fun documentKey(documentUri: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(documentUri.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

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
        return DraftFiles.writeAtomically(manifestFile(filesDir, originalDocumentUri), payload)
    }

    /** Returns only a validated PDF directly inside files/documents. */
    fun load(filesDir: File, originalDocumentUri: String): File? {
        val manifest = manifestFile(filesDir, originalDocumentUri)
        val currentText = DraftFiles.read(manifest)
        if (currentText != null) return loadManifestText(filesDir, originalDocumentUri, manifest, currentText)

        // Migrate the old global manifest only when it names this exact URI.
        // Keep it until the per-document manifest has been safely written.
        val legacy = File(filesDir, LEGACY_RECOVERY_FILE_NAME)
        val legacyText = DraftFiles.read(legacy) ?: return null
        val recovered = loadManifestText(filesDir, originalDocumentUri, legacy, legacyText)
            ?: return null
        if (save(filesDir, originalDocumentUri, recovered)) DraftFiles.clear(legacy)
        return recovered
    }

    private fun loadManifestText(
        filesDir: File,
        originalDocumentUri: String,
        manifest: File,
        text: String
    ): File? {
        val parsed = runCatching {
            val lines = text.lineSequence().filter { it.isNotEmpty() }.toList()
            require(lines.size == 3)
            val header = lines[0].split('\t')
            require(header.size == 2 && header[0] == HEADER && header[1].toInt() == VERSION)
            decode(lines[1]) to decode(lines[2])
        }.getOrElse {
            if (manifest.name != LEGACY_RECOVERY_FILE_NAME) DraftFiles.clear(manifest)
            return null
        }
        if (parsed.first != originalDocumentUri) return null
        return runCatching {
            val name = parsed.second
            require(name.isNotBlank() && File(name).name == name && name.endsWith(".pdf", ignoreCase = true))
            val documentsDir = File(filesDir, "documents").canonicalFile
            val candidate = File(documentsDir, name).canonicalFile
            require(candidate.parentFile == documentsDir && candidate.isFile && candidate.length() > 0L)
            candidate
        }.getOrElse {
            if (manifest.name != LEGACY_RECOVERY_FILE_NAME) DraftFiles.clear(manifest)
            null
        }
    }

    fun clear(filesDir: File, originalDocumentUri: String) =
        DraftFiles.clear(manifestFile(filesDir, originalDocumentUri))

    private fun encode(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun decode(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
}
