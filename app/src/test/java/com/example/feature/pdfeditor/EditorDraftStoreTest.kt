package com.example.feature.pdfeditor

import com.example.engine.editor.EditorElementCodec
import com.example.engine.editor.TextElement
import com.example.engine.editor.SignatureElement
import com.example.engine.editor.ImageElement
import com.example.engine.editor.ShapeElement
import com.example.engine.editor.ShapeType
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.example.core.state.DraftFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.Executors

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
    fun signatureDraftRoundTripPreservesNormalizedCoordinatesAndStrokeBreaks() {
        val signature = SignatureElement(
            id = "signature-multistroke",
            pageIndex = 2,
            x = 12f,
            y = 24f,
            width = 90f,
            height = 35f,
            pathPoints = listOf(0f to 0f, 0.4f to 0.3f, 0.6f to 0.2f, 1f to 1f),
            pathPointsNormalized = true,
            strokeStartIndices = listOf(0, 2),
            inkColor = 0xFF123456,
            inkWidthPt = 3.25f
        )

        val encoded = EditorElementCodec.serializeElement(2, signature)
        val restored = EditorElementCodec.deserializeElement(encoded)

        assertEquals(signature, restored)
    }

    @Test
    fun imageElementDraftRoundTripPreservesUriGeometryAndAspectRatio() {
        val uri = "content://provider/document/image-draft"
        val image = ImageElement(
            id = "image-overlay-1",
            pageIndex = 4,
            x = 18.5f,
            y = 42.25f,
            width = 210f,
            height = 135f,
            rotationDegrees = 17.5f,
            zIndex = 6,
            isLocked = true,
            opacity = 0.72f,
            imageUri = "content://media/picker/0/com.android.providers.media.photopicker/media/42?name=cover%20photo",
            maintainAspectRatio = false
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, mapOf(4 to listOf(image))),
            uri
        )

        assertEquals(mapOf(4 to listOf(image)), restored?.elementsByPage)
    }

    @Test
    fun shapeElementDraftRoundTripPreservesStyleAndGeometry() {
        val uri = "content://provider/document/shape-draft"
        val shape = ShapeElement(
            id = "shape-overlay-1",
            pageIndex = 5,
            x = 14.25f,
            y = 29.5f,
            width = 180f,
            height = 96f,
            rotationDegrees = 33f,
            zIndex = 8,
            isLocked = true,
            opacity = 0.64f,
            shapeType = ShapeType.ARROW,
            strokeColor = 0xFF12AB34,
            fillColor = 0x80445566,
            strokeWidthPt = 4.75f
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, mapOf(5 to listOf(shape))),
            uri
        )

        assertEquals(mapOf(5 to listOf(shape)), restored?.elementsByPage)
    }

    @Test
    fun shapeWithoutFillColorRemainsUnfilledAfterDraftRestore() {
        val uri = "content://provider/document/outline-shape"
        val shape = ShapeElement(
            id = "outline-only",
            pageIndex = 1,
            x = 3f,
            y = 7f,
            width = 44f,
            height = 22f,
            shapeType = ShapeType.RECTANGLE,
            strokeColor = 0xFF0000FF,
            fillColor = null,
            strokeWidthPt = 1.5f
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, mapOf(1 to listOf(shape))),
            uri
        )

        assertEquals(mapOf(1 to listOf(shape)), restored?.elementsByPage)
        assertNull((restored?.elementsByPage?.get(1)?.singleOrNull() as? ShapeElement)?.fillColor)
    }

    @Test
    fun mixedOverlayDraftRoundTripPreservesEveryElementTypeAndPage() {
        val uri = "content://provider/document/mixed-overlays"
        val text = TextElement(
            id = "mixed-text", pageIndex = 0, x = 1f, y = 2f, width = 90f, height = 24f,
            text = "বাংলা and English", fontSizePt = 16f, fontName = "Noto Sans",
            isBold = true, textColor = 0xFF123456, textAlign = "CENTER"
        )
        val image = ImageElement(
            id = "mixed-image", pageIndex = 1, x = 3f, y = 4f, width = 80f, height = 60f,
            imageUri = "content://provider/image/mixed", maintainAspectRatio = true
        )
        val shape = ShapeElement(
            id = "mixed-shape", pageIndex = 1, x = 5f, y = 6f, width = 70f, height = 40f,
            shapeType = ShapeType.CIRCLE, strokeColor = 0xFFABCDEF,
            fillColor = 0x80445566, strokeWidthPt = 3f
        )
        val signature = SignatureElement(
            id = "mixed-signature", pageIndex = 2, x = 7f, y = 8f, width = 50f, height = 20f,
            pathPoints = listOf(0f to 0f, 1f to 1f), pathPointsNormalized = true,
            strokeStartIndices = listOf(0), inkColor = 0xFF0F3B66, inkWidthPt = 2f
        )
        val elementsByPage = mapOf(
            0 to listOf(text),
            1 to listOf(image, shape),
            2 to listOf(signature)
        )
        val highlights = mapOf(
            1 to listOf(
                PdfTextHighlight(
                    id = "mixed-highlight", pageIndex = 1,
                    bounds = listOf(PdfHighlightRect(2f, 3f, 40f, 14f)),
                    color = 0xFFFFFF00, opacity = 0.35f
                )
            )
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, elementsByPage, highlights), uri
        )

        assertEquals(elementsByPage, restored?.elementsByPage)
        assertEquals(highlights, restored?.highlightsByPage)
        assertEquals(true, restored?.hasHighlightState)
    }

    @Test
    fun textElementDraftRoundTripPreservesFormattingAndUnicodeContent() {
        val uri = "content://provider/document/formatted-text"
        val text = TextElement(
            id = "formatted-text-overlay",
            pageIndex = 6,
            x = 15.25f,
            y = 28.5f,
            width = 245f,
            height = 82f,
            rotationDegrees = 12.5f,
            zIndex = 9,
            isLocked = true,
            opacity = 0.83f,
            text = "বাংলা\tEnglish\nالعربية — 😀",
            fontSizePt = 18.75f,
            fontName = "Noto Sans Bengali",
            isBold = true,
            isItalic = true,
            isUnderline = true,
            textColor = 0xFF123456,
            backgroundColor = 0x80445566,
            textAlign = "RIGHT"
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, mapOf(6 to listOf(text))),
            uri
        )

        assertEquals(mapOf(6 to listOf(text)), restored?.elementsByPage)
    }

    @Test
    fun textElementWithoutBackgroundRemainsTransparentAfterDraftRestore() {
        val uri = "content://provider/document/transparent-text"
        val text = TextElement(
            id = "transparent-text-overlay",
            pageIndex = 0,
            x = 2f,
            y = 4f,
            width = 120f,
            height = 32f,
            text = "No background",
            backgroundColor = null
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, mapOf(0 to listOf(text))),
            uri
        )

        assertEquals(mapOf(0 to listOf(text)), restored?.elementsByPage)
        assertNull((restored?.elementsByPage?.get(0)?.singleOrNull() as? TextElement)?.backgroundColor)
    }

    @Test
    fun legacySignatureRecordStillLoadsWithLegacyDefaults() {
        val encodedId = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("legacy-signature".toByteArray(Charsets.UTF_8))
        val legacyRecord = listOf(
            "E", "SIGNATURE", encodedId, "0", "1.0", "2.0", "30.0", "12.0",
            "0.0", "0", "0", "1.0", "4278190080", "2.5", "2",
            "0.1", "0.2", "0.8", "0.9"
        ).joinToString("\t")

        val restored = EditorElementCodec.deserializeElement(legacyRecord) as? SignatureElement

        assertEquals(false, restored?.pathPointsNormalized)
        assertEquals(emptyList<Int>(), restored?.strokeStartIndices)
        assertEquals(listOf(0.1f to 0.2f, 0.8f to 0.9f), restored?.pathPoints)
    }

    @Test
    fun highlightChangesRoundTripWithOverlayDraft() {
        val uri = "content://provider/document/highlights"
        val highlights = mapOf(
            2 to listOf(
                PdfTextHighlight(
                    id = "highlight-1",
                    pageIndex = 2,
                    bounds = listOf(
                        PdfHighlightRect(10f, 20f, 80f, 35f),
                        PdfHighlightRect(12f, 38f, 90f, 52f)
                    ),
                    color = 0xFF33AA77,
                    opacity = 0.42f
                )
            )
        )

        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, elements, highlights), uri
        )

        assertEquals(elements, restored?.elementsByPage)
        assertEquals(highlights, restored?.highlightsByPage)
        assertEquals(true, restored?.hasHighlightState)
    }

    @Test
    fun malformedBooleanFieldsAreRejectedAcrossOverlayTypes() {
        val text = TextElement(
            id = "boolean-check", pageIndex = 0, x = 1f, y = 2f,
            width = 30f, height = 12f, text = "strict flags"
        )
        val encodedText = EditorElementCodec.serializeElement(0, text)
        val malformedLock = encodedText.replace("\t0\t1.0\t", "\ttrue\t1.0\t")
        val malformedBold = encodedText.replace("\t0\t0\t0\t", "\t2\t0\t0\t")
        assertNull(EditorElementCodec.deserializeElement(malformedLock))
        assertNull(EditorElementCodec.deserializeElement(malformedBold))

        val image = ImageElement(
            id = "boolean-image", pageIndex = 0, x = 0f, y = 0f,
            width = 10f, height = 10f, imageUri = "content://image"
        )
        val malformedAspectRatio = EditorElementCodec.serializeElement(0, image)
            .split('\t').toMutableList().also { it[13] = "maybe" }
            .joinToString("\t")
        assertNull(EditorElementCodec.deserializeElement(malformedAspectRatio))

        val signature = SignatureElement(
            id = "boolean-signature", pageIndex = 0, x = 0f, y = 0f,
            width = 10f, height = 10f, pathPoints = listOf(0f to 0f)
        )
        val malformedNormalized = EditorElementCodec.serializeElement(0, signature)
            .split('\t').toMutableList().also { it[17] = "true" }
            .joinToString("\t")
        assertNull(EditorElementCodec.deserializeElement(malformedNormalized))
    }

    @Test
    fun malformedOverlayGeometryAndStyleValuesAreRejected() {
        val text = TextElement(
            id = "finite-check", pageIndex = 0, x = 10f, y = 20f,
            width = 100f, height = 30f, text = "safe"
        )
        val encodedText = EditorElementCodec.serializeElement(0, text)
        val malformedPosition = encodedText.replace("\t10.0\t20.0\t", "\tNaN\t20.0\t")
        val malformedOpacity = encodedText.replace("\t1.0\t", "\t2.0\t")

        assertNull(EditorElementCodec.deserializeElement(malformedPosition))
        assertNull(EditorElementCodec.deserializeElement(malformedOpacity))

        val signature = SignatureElement(
            id = "finite-signature", pageIndex = 0, x = 0f, y = 0f,
            width = 20f, height = 20f, pathPoints = listOf(0f to 0f, 1f to 1f)
        )
        val encodedSignature = EditorElementCodec.serializeElement(0, signature)
        val malformedPoint = encodedSignature.replace("\t0.0\t0.0\t1.0\t1.0\t", "\t0.0\t0.0\tInfinity\t1.0\t")

        assertNull(EditorElementCodec.deserializeElement(malformedPoint))
    }

    @Test
    fun malformedHighlightGeometryAndOpacityAreRejected() {
        val uri = "content://provider/document/malformed-highlight"
        val highlight = PdfTextHighlight(
            id = "valid-highlight",
            pageIndex = 0,
            bounds = listOf(PdfHighlightRect(1f, 2f, 30f, 12f)),
            color = 0xFFFFFF00,
            opacity = 0.4f
        )
        val valid = EditorDraftStore.serialize(uri, emptyMap(), mapOf(0 to listOf(highlight)))
        val malformedGeometry = valid.replace("\t1.0\t2.0\t30.0\t12.0", "\tNaN\t2.0\t30.0\t12.0")
        val malformedOpacity = valid.replace("\t0.4\t1\t", "\t1.5\t1\t")

        assertNull(EditorDraftStore.deserializeSnapshot(malformedGeometry, uri))
        assertNull(EditorDraftStore.deserializeSnapshot(malformedOpacity, uri))
    }

    @Test
    fun versionOneDraftRemainsReadableWithoutOverwritingSourceHighlights() {
        val uri = "content://provider/document/version-one"
        val encodedUri = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(uri.toByteArray(Charsets.UTF_8))
        val legacyText = listOf(
            "HABIB_EDITOR_DRAFT\t1",
            encodedUri,
            com.example.engine.editor.EditorElementCodec.serializeElement(0, elements.getValue(0).first())
        ).joinToString("\n", postfix = "\n")

        val restored = EditorDraftStore.deserializeSnapshot(legacyText, uri)

        assertEquals(mapOf(0 to listOf(elements.getValue(0).first())), restored?.elementsByPage)
        assertEquals(emptyMap<Int, List<PdfTextHighlight>>(), restored?.highlightsByPage)
        assertEquals(false, restored?.hasHighlightState)
    }

    @Test
    fun emptyHighlightSnapshotIsPreservedAsAnIntentionalRemoval() {
        val uri = "content://provider/document/removed-highlights"
        val restored = EditorDraftStore.deserializeSnapshot(
            EditorDraftStore.serialize(uri, elements, emptyMap()), uri
        )

        assertEquals(emptyMap<Int, List<PdfTextHighlight>>(), restored?.highlightsByPage)
        assertEquals(true, restored?.hasHighlightState)
    }


    @Test
    fun restoredUnchangedHighlightsReuseCurrentBaselineIds() {
        val restored = mapOf(
            1 to listOf(
                PdfTextHighlight(
                    id = "saved-old-id",
                    pageIndex = 1,
                    bounds = listOf(PdfHighlightRect(1f, 2f, 30f, 12f)),
                    color = 0xFFFFFF00,
                    opacity = 0.38f
                )
            )
        )
        val baseline = mapOf(
            1 to listOf(
                PdfTextHighlight(
                    id = "fresh-pdf-id",
                    pageIndex = 1,
                    bounds = listOf(PdfHighlightRect(1f, 2f, 30f, 12f)),
                    color = 0xFFFFFF00,
                    opacity = 0.38f
                )
            )
        )

        val reconciled = EditorDraftStore.reconcileHighlightsWithBaseline(restored, baseline)

        assertEquals("fresh-pdf-id", reconciled.getValue(1).single().id)
    }

    @Test
    fun restoredEditedHighlightDoesNotMatchOriginalBaseline() {
        val restored = mapOf(
            1 to listOf(
                PdfTextHighlight(
                    id = "saved-edited-id",
                    pageIndex = 1,
                    bounds = listOf(PdfHighlightRect(1f, 2f, 30f, 12f)),
                    color = 0xFF00FF00,
                    opacity = 0.5f
                )
            )
        )
        val baseline = mapOf(
            1 to listOf(
                PdfTextHighlight(
                    id = "fresh-pdf-id",
                    pageIndex = 1,
                    bounds = listOf(PdfHighlightRect(1f, 2f, 30f, 12f)),
                    color = 0xFFFFFF00,
                    opacity = 0.38f
                )
            )
        )

        val reconciled = EditorDraftStore.reconcileHighlightsWithBaseline(restored, baseline)

        assertEquals("saved-edited-id", reconciled.getValue(1).single().id)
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
    fun draftsForDifferentDocumentsUseSeparateFiles() {
        val filesDir = Files.createTempDirectory("editor-drafts-per-document").toFile()
        try {
            val firstUri = "content://provider/document/first"
            val secondUri = "content://provider/document/second"
            val firstFile = EditorDraftStore.draftFile(filesDir, firstUri)
            val secondFile = EditorDraftStore.draftFile(filesDir, secondUri)

            assertEquals(false, firstFile == secondFile)
            assertEquals(true, EditorDraftStore.save(firstFile, firstUri, elements))
            assertEquals(true, EditorDraftStore.save(secondFile, secondUri, emptyMap()))
            assertEquals(elements, EditorDraftStore.load(firstFile, firstUri))
            assertEquals(emptyMap<Int, List<com.example.engine.editor.EditorElement>>(),
                EditorDraftStore.load(secondFile, secondUri))
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun sourceRecoveryRecordsForDifferentDocumentsCoexist() {
        val filesDir = Files.createTempDirectory("editor-recovery-per-document").toFile()
        try {
            val documentsDir = File(filesDir, "documents").apply { mkdirs() }
            val firstPdf = File(documentsDir, "first.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val secondPdf = File(documentsDir, "second.pdf").apply { writeBytes(byteArrayOf(4, 5, 6)) }
            val firstUri = "content://provider/document/first"
            val secondUri = "content://provider/document/second"

            assertEquals(true, EditorSourceRecoveryStore.save(filesDir, firstUri, firstPdf))
            assertEquals(true, EditorSourceRecoveryStore.save(filesDir, secondUri, secondPdf))
            assertEquals(firstPdf.canonicalFile, EditorSourceRecoveryStore.load(filesDir, firstUri))
            assertEquals(secondPdf.canonicalFile, EditorSourceRecoveryStore.load(filesDir, secondUri))
            EditorSourceRecoveryStore.clear(filesDir, firstUri)
            assertNull(EditorSourceRecoveryStore.load(filesDir, firstUri))
            assertEquals(secondPdf.canonicalFile, EditorSourceRecoveryStore.load(filesDir, secondUri))
        } finally {
            filesDir.deleteRecursively()
        }
    }


    @Test
    fun legacySingleDraftMigratesOnlyForMatchingDocument() {
        val filesDir = Files.createTempDirectory("editor-draft-migration").toFile()
        try {
            val uri = "content://provider/document/legacy"
            val legacy = File(filesDir, "editor_draft_v1.txt")
            legacy.writeText(EditorDraftStore.serialize(uri, elements))
            val current = EditorDraftStore.draftFile(filesDir, uri)

            assertEquals(elements, EditorDraftStore.load(current, uri))
            assertEquals(true, current.isFile)
            assertEquals(false, legacy.exists())
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun legacyDraftForAnotherDocumentIsPreserved() {
        val filesDir = Files.createTempDirectory("editor-draft-migration-mismatch").toFile()
        try {
            val legacy = File(filesDir, "editor_draft_v1.txt")
            legacy.writeText(EditorDraftStore.serialize("content://provider/document/other", elements))
            val requestedUri = "content://provider/document/requested"
            val current = EditorDraftStore.draftFile(filesDir, requestedUri)

            assertNull(EditorDraftStore.load(current, requestedUri))
            assertEquals(true, legacy.isFile)
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun legacySourceRecoveryManifestMigratesForMatchingDocument() {
        val filesDir = Files.createTempDirectory("editor-recovery-migration").toFile()
        try {
            val documentsDir = File(filesDir, "documents").apply { mkdirs() }
            val workingPdf = File(documentsDir, "legacy-edited.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val uri = "content://provider/document/legacy"
            fun enc(value: String) = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.toByteArray(Charsets.UTF_8))
            val legacy = File(filesDir, "editor_source_recovery_v1.txt")
            legacy.writeText(listOf(
                "HABIB_EDITOR_SOURCE_RECOVERY\t1",
                enc(uri),
                enc(workingPdf.name)
            ).joinToString("\n", postfix = "\n"))

            assertEquals(workingPdf.canonicalFile, EditorSourceRecoveryStore.load(filesDir, uri))
            assertEquals(true, EditorSourceRecoveryStore.manifestFile(filesDir, uri).isFile)
            assertEquals(false, legacy.exists())
        } finally {
            filesDir.deleteRecursively()
        }
    }

    @Test
    fun legacySourceRecoveryForAnotherDocumentIsPreserved() {
        val filesDir = Files.createTempDirectory("editor-recovery-migration-mismatch").toFile()
        try {
            val documentsDir = File(filesDir, "documents").apply { mkdirs() }
            val workingPdf = File(documentsDir, "legacy-edited.pdf").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            fun enc(value: String) = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.toByteArray(Charsets.UTF_8))
            val legacy = File(filesDir, "editor_source_recovery_v1.txt")
            legacy.writeText(listOf(
                "HABIB_EDITOR_SOURCE_RECOVERY\t1",
                enc("content://provider/document/other"),
                enc(workingPdf.name)
            ).joinToString("\n", postfix = "\n"))

            assertNull(EditorSourceRecoveryStore.load(filesDir, "content://provider/document/requested"))
            assertEquals(true, legacy.isFile)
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


    @Test
    fun concurrentDraftWritesKeepOneCompleteSnapshot() {
        val filesDir = Files.createTempDirectory("draft-concurrent-writes").toFile()
        val file = File(filesDir, "editor-draft.txt")
        val payloads = (0 until 12).map { index ->
            "complete-draft-$index\n" + "x".repeat(20_000 + index)
        }
        val executor = Executors.newFixedThreadPool(6)
        try {
            val tasks = payloads.map { payload ->
                java.util.concurrent.Callable { DraftFiles.writeAtomically(file, payload) }
            }
            val results = executor.invokeAll(tasks).map { it.get() }

            assertEquals(true, results.all { it })
            assertEquals(true, payloads.contains(DraftFiles.read(file)))
            assertEquals(emptyList<File>(), filesDir.listFiles()
                ?.filter { it.name.endsWith(".tmp") || it.name.contains(".tmp") }
                .orEmpty())
        } finally {
            executor.shutdownNow()
            filesDir.deleteRecursively()
        }
    }


    @Test
    fun atomicDraftWriteReplacesPreviousCompleteSnapshot() {
        val filesDir = Files.createTempDirectory("draft-atomic-replace").toFile()
        val file = File(filesDir, "editor-draft.txt")
        try {
            assertEquals(true, DraftFiles.writeAtomically(file, "previous-complete-draft"))
            assertEquals(true, DraftFiles.writeAtomically(file, "new-complete-draft"))
            assertEquals("new-complete-draft", DraftFiles.read(file))
            assertEquals(listOf("editor-draft.txt"), filesDir.list()?.toList())
        } finally {
            filesDir.deleteRecursively()
        }
    }


    @Test
    fun documentDraftsAndSourceRecoverySurviveRestartWithoutCrossDocumentLeakage() {
        val filesDir = Files.createTempDirectory("editor-restart-round-trip").toFile()
        try {
            val documentsDir = File(filesDir, "documents").apply { mkdirs() }
            val documentA = "content://provider/document/restart-a"
            val documentB = "content://provider/document/restart-b"
            val workingA = File(documentsDir, "working-a.pdf").apply {
                writeBytes(byteArrayOf(1, 2, 3, 4))
            }
            val workingB = File(documentsDir, "working-b.pdf").apply {
                writeBytes(byteArrayOf(5, 6, 7, 8))
            }
            val elementA = TextElement(
                id = "restart-a-overlay", pageIndex = 0, x = 10f, y = 20f,
                width = 100f, height = 30f, text = "Document A unsaved work"
            )
            val elementB = TextElement(
                id = "restart-b-overlay", pageIndex = 2, x = 30f, y = 40f,
                width = 120f, height = 35f, text = "Document B unsaved work"
            )
            val highlightA = PdfTextHighlight(
                id = "restart-a-highlight", pageIndex = 0,
                bounds = listOf(PdfHighlightRect(1f, 2f, 30f, 12f)),
                color = 0xFFFFFF00, opacity = 0.4f
            )
            val highlightB = PdfTextHighlight(
                id = "restart-b-highlight", pageIndex = 2,
                bounds = listOf(PdfHighlightRect(4f, 5f, 40f, 18f)),
                color = 0xFF00FF00, opacity = 0.6f
            )

            // Persist each document independently before simulating process death.
            assertEquals(
                true,
                EditorDraftStore.save(
                    EditorDraftStore.draftFile(filesDir, documentA),
                    documentA, mapOf(0 to listOf(elementA)), mapOf(0 to listOf(highlightA))
                )
            )
            assertEquals(
                true,
                EditorDraftStore.save(
                    EditorDraftStore.draftFile(filesDir, documentB),
                    documentB, mapOf(2 to listOf(elementB)), mapOf(2 to listOf(highlightB))
                )
            )
            assertEquals(true, EditorSourceRecoveryStore.save(filesDir, documentA, workingA))
            assertEquals(true, EditorSourceRecoveryStore.save(filesDir, documentB, workingB))

            // A fresh read models a new ViewModel/process restoring either document.
            val restoredA = EditorDraftStore.loadSnapshot(
                EditorDraftStore.draftFile(filesDir, documentA), documentA
            )
            val restoredB = EditorDraftStore.loadSnapshot(
                EditorDraftStore.draftFile(filesDir, documentB), documentB
            )

            assertEquals(mapOf(0 to listOf(elementA)), restoredA?.elementsByPage)
            assertEquals(mapOf(0 to listOf(highlightA)), restoredA?.highlightsByPage)
            assertEquals(true, restoredA?.hasHighlightState)
            assertEquals(mapOf(2 to listOf(elementB)), restoredB?.elementsByPage)
            assertEquals(mapOf(2 to listOf(highlightB)), restoredB?.highlightsByPage)
            assertEquals(true, restoredB?.hasHighlightState)
            assertEquals(workingA.canonicalFile, EditorSourceRecoveryStore.load(filesDir, documentA))
            assertEquals(workingB.canonicalFile, EditorSourceRecoveryStore.load(filesDir, documentB))
        } finally {
            filesDir.deleteRecursively()
        }
    }

}
