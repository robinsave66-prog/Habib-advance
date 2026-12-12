package com.example.feature.pdfeditor

import com.example.engine.editor.TextElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class EditorDraftStoreTest {

    private val elements = mapOf(
        0 to listOf(
            TextElement(
                id = "a", pageIndex = 0, x = 10f, y = 20f, width = 200f, height = 40f,
                text = "নোট", isBold = true
            )
        ),
        3 to listOf(
            TextElement(
                id = "b", pageIndex = 3, x = 5f, y = 6f, width = 100f, height = 30f,
                text = "page four"
            )
        )
    )

    @Test
    fun draftRoundTripsForSameDocument() {
        val uri = "content://com.android.providers.downloads.documents/document/123"
        val restored = EditorDraftStore.deserialize(
            EditorDraftStore.serialize(uri, elements), uri
        )
        assertEquals(elements, restored)
    }

    @Test
    fun draftForDifferentDocumentIsIgnored() {
        val text = EditorDraftStore.serialize("content://a/1", elements)
        assertNull(EditorDraftStore.deserialize(text, "content://a/2"))
    }

    @Test
    fun corruptDraftIsIgnored() {
        assertNull(EditorDraftStore.deserialize("garbage", "content://a/1"))
        assertNull(EditorDraftStore.deserialize("", "content://a/1"))
    }

    @Test
    fun sourceRecoveryRestoresWorkingPdfForMatchingOriginalDocument() {
        val filesDir = Files.createTempDirectory("editor-recovery").toFile()
        try {
            val documentsDir = File(filesDir, "documents").apply { mkdirs() }
            val workingPdf = File(documentsDir, "edited.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val originalUri = "content://provider/document/original"

            assertEquals(true, EditorSourceRecoveryStore.save(filesDir, originalUri, workingPdf))
            assertEquals(workingPdf.canonicalFile,
                EditorSourceRecoveryStore.load(filesDir, originalUri))
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun openingDifferentDocumentDoesNotEraseRecoveryRecord() {
        val filesDir = Files.createTempDirectory("editor-recovery-other").toFile()
        try {
            val documentsDir = File(filesDir, "documents").apply { mkdirs() }
            val workingPdf = File(documentsDir, "edited.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val originalUri = "content://provider/document/original"

            assertEquals(true, EditorSourceRecoveryStore.save(filesDir, originalUri, workingPdf))
            assertNull(EditorSourceRecoveryStore.load(filesDir, "content://provider/document/other"))
            assertEquals(workingPdf.canonicalFile,
                EditorSourceRecoveryStore.load(filesDir, originalUri))
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun sourceRecoveryRejectsFilesOutsideDocumentsDirectory() {
        val filesDir = Files.createTempDirectory("editor-recovery-path").toFile()
        try {
            val outsidePdf = File(filesDir, "outside.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertEquals(false,
                EditorSourceRecoveryStore.save(filesDir, "content://provider/document/original", outsidePdf))
        } finally {
            filesDir.deleteRecursively()
        }
    }

}
