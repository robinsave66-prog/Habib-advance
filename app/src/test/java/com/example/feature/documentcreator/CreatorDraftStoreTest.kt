package com.example.feature.documentcreator

import com.example.engine.editor.ImageElement
import com.example.engine.editor.ShapeElement
import com.example.engine.editor.ShapeType
import com.example.engine.editor.SignatureElement
import com.example.engine.editor.TextElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class CreatorDraftStoreTest {

    private fun sampleDraft() = CreatorDraft(
        title = "প্রতিবেদন\t2026\nfinal",
        standardSize = PageStandardSize.LETTER,
        orientation = PageOrientation.LANDSCAPE,
        margins = PageMargins.WIDE,
        pageBgColorArgb = 0xFFFFF8E1,
        totalPages = 3,
        currentPageIndex = 2,
        elementsByPage = mapOf(
            0 to listOf(
                TextElement(
                    id = "t1", pageIndex = 0, x = 36.5f, y = 48f, width = 300f, height = 60f,
                    rotationDegrees = 15f, zIndex = 2, isLocked = true, opacity = 0.8f,
                    text = "Hello\tবাংলা\nline two", fontSizePt = 18.5f, fontName = "Serif",
                    isBold = true, isItalic = true, isUnderline = false,
                    textColor = 0xFF0F3B66, backgroundColor = null, textAlign = "CENTER"
                ),
                ShapeElement(
                    id = "s1", pageIndex = 0, x = 10f, y = 20f, width = 100f, height = 50f,
                    shapeType = ShapeType.CIRCLE, strokeColor = 0xFFDC2626,
                    fillColor = 0x3300FF00, strokeWidthPt = 3.25f
                )
            ),
            2 to listOf(
                ImageElement(
                    id = "i1", pageIndex = 2, x = 72f, y = 72f, width = 180f, height = 120f,
                    imageUri = "content://media/external/images/42",
                    maintainAspectRatio = false
                ),
                SignatureElement(
                    id = "g1", pageIndex = 2, x = 300f, y = 650f, width = 160f, height = 60f,
                    pathPoints = listOf(0f to 30f, 12.5f to 4.25f, 160f to 30f),
                    inkColor = 0xFF1E3A8A, inkWidthPt = 2.5f
                )
            )
        ),
        savedAtMillis = 123456789L
    )

    @Test
    fun draftRoundTripsExactly() {
        val draft = sampleDraft()
        val restored = CreatorDraftStore.deserialize(CreatorDraftStore.serialize(draft))
        assertEquals(draft, restored)
        assertTrue(restored!!.hasContent)
    }

    @Test
    fun emptyDraftRoundTripsAndHasNoContent() {
        val draft = CreatorDraft(
            title = "New_Document_1",
            standardSize = PageStandardSize.A4,
            orientation = PageOrientation.PORTRAIT,
            margins = PageMargins.NORMAL,
            pageBgColorArgb = 0xFFFFFFFF,
            totalPages = 1,
            currentPageIndex = 0,
            elementsByPage = emptyMap()
        )
        val restored = CreatorDraftStore.deserialize(CreatorDraftStore.serialize(draft))
        assertEquals(draft, restored)
        assertFalse(restored!!.hasContent)
    }

    @Test
    fun corruptOrForeignDraftsAreRejectedNotThrown() {
        assertNull(CreatorDraftStore.deserialize(""))
        assertNull(CreatorDraftStore.deserialize("not a draft"))
        assertNull(CreatorDraftStore.deserialize("HABIB_CREATOR_DRAFT\t99\nM\t"))
        assertNull(CreatorDraftStore.deserialize("HABIB_CREATOR_DRAFT\t1\nM\tbroken"))
    }

    @Test
    fun unknownElementLinesAreSkippedAndPageIndexIsClamped() {
        val draft = sampleDraft().copy(totalPages = 1, currentPageIndex = 9)
        val text = CreatorDraftStore.serialize(draft) +
            "E\tFUTURE_TYPE\twhatever\n"
        val restored = CreatorDraftStore.deserialize(text)!!
        assertEquals(0, restored.currentPageIndex)
        // Elements on page 2 are outside the 1-page document and dropped.
        assertEquals(setOf(0), restored.elementsByPage.keys)
        assertEquals(2, restored.elementsByPage[0]!!.size)
    }

    @Test
    fun fileSaveLoadClearRoundTrip() {
        val dir = Files.createTempDirectory("creator-draft-test").toFile()
        try {
            val file = CreatorDraftStore.draftFile(dir)
            assertNull(CreatorDraftStore.load(file))
            assertTrue(CreatorDraftStore.save(file, sampleDraft()))
            assertEquals(sampleDraft(), CreatorDraftStore.load(file))
            CreatorDraftStore.clear(file)
            assertNull(CreatorDraftStore.load(file))
            assertFalse(File(dir, CreatorDraftStore.DRAFT_FILE_NAME + ".tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
