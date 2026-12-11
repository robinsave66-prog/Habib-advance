package com.example.feature.pdfeditor

import com.example.engine.editor.TextElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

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
}
