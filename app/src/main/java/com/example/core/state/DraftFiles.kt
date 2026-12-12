package com.example.core.state

import java.io.File

/**
 * Small file-backed draft persistence for state that is too large or too
 * structured for the saved-instance-state Bundle (creator documents, OCR
 * results, signature strokes). Writes are atomic (temp file + rename) so a
 * process death mid-write cannot leave a half-written draft behind; the
 * previous complete draft stays readable.
 */
object DraftFiles {

    /** Drafts larger than this are treated as corrupt and ignored. */
    const val MAX_DRAFT_BYTES: Long = 8L * 1024 * 1024

    fun read(file: File): String? = runCatching {
        if (!file.isFile || file.length() == 0L || file.length() > MAX_DRAFT_BYTES) {
            null
        } else {
            file.readText(Charsets.UTF_8).takeIf { it.isNotBlank() }
        }
    }.getOrNull()

    fun writeAtomically(file: File, text: String): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(text, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            // renameTo can fail across filesystems / when target exists on
            // some devices; fall back to copy+delete.
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        true
    }.getOrDefault(false)

    fun clear(file: File) {
        runCatching { file.delete() }
        runCatching { File(file.parentFile, file.name + ".tmp").delete() }
    }
}
