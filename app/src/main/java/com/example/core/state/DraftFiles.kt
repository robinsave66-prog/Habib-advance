package com.example.core.state

import java.io.File

/**
 * Small file-backed draft persistence for state that is too large or too
 * structured for the saved-instance-state Bundle (creator documents, OCR
 * results, signature strokes). Writes use a same-directory temporary file
 * followed by rename so an interrupted write cannot replace a complete draft.
 */
object DraftFiles {

    /** Drafts larger than this are treated as corrupt and ignored. */
    const val MAX_DRAFT_BYTES: Long = 8L * 1024 * 1024

    @Synchronized
    fun read(file: File): String? = runCatching {
        if (!file.isFile || file.length() == 0L || file.length() > MAX_DRAFT_BYTES) {
            null
        } else {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    /**
     * Serialize all in-process draft file operations. A unique temporary file
     * prevents overlapping autosave/manual-save calls from sharing or deleting
     * one another's in-progress data. If rename fails, keep the previous draft
     * intact and report failure rather than using a non-atomic copy fallback.
     */
    @Synchronized
    fun writeAtomically(file: File, text: String): Boolean {
        var tmp: File? = null
        return try {
            val parent = file.absoluteFile.parentFile ?: return false
            if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
            tmp = File.createTempFile(file.name + ".", ".tmp", parent)
            tmp.writeText(text, Charsets.UTF_8)
            tmp.renameTo(file)
        } catch (_: Exception) {
            false
        } finally {
            tmp?.let { runCatching { it.delete() } }
        }
    }

    @Synchronized
    fun clear(file: File) {
        runCatching { file.delete() }
        // Clean up only the legacy shared temp name; unique in-flight temp
        // files are owned and cleaned by their writer.
        runCatching { File(file.parentFile, file.name + ".tmp").delete() }
    }
}
