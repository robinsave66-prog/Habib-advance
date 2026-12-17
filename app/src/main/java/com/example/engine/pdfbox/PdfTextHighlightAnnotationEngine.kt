package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDColor
import com.tom_roush.pdfbox.pdmodel.graphics.color.PDDeviceRGB
import com.tom_roush.pdfbox.pdmodel.interactive.annotation.PDAnnotationTextMarkup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * Reads and writes native PDF Highlight annotations. PDF text/content streams remain unchanged,
 * keeping highlighted text searchable and selectable.
 */
class PdfTextHighlightAnnotationEngine(private val context: Context) {

    suspend fun readHighlights(sourceUri: Uri): Map<Int, List<PdfTextHighlight>> =
        withContext(Dispatchers.IO) {
            withLoadedDocument(sourceUri) { document ->
                buildMap {
                    for (pageIndex in 0 until document.numberOfPages) {
                        val page = document.getPage(pageIndex)
                        val marks = page.annotations
                            .filterIsInstance<PDAnnotationTextMarkup>()
                            .filter { it.subtype == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT }
                            .mapNotNull { annotation ->
                                val quads = annotation.quadPoints ?: return@mapNotNull null
                                if (quads.size < 8 || quads.size % 8 != 0) return@mapNotNull null
                                val rects = quads.asList().chunked(8).map { q ->
                                    val left = minOf(q[0], q[2], q[4], q[6])
                                    val right = maxOf(q[0], q[2], q[4], q[6])
                                    val bottom = minOf(q[1], q[3], q[5], q[7])
                                    val top = maxOf(q[1], q[3], q[5], q[7])
                                    pdfRectToDisplay(
                                        left, bottom, right, top,
                                        page.cropBox,
                                        normalizedRotation(page.rotation)
                                    )
                                }
                                val components = annotation.color?.components
                                val color = if (components != null && components.size >= 3) {
                                    0xFF000000L or
                                        ((components[0].coerceIn(0f, 1f) * 255).toLong() shl 16) or
                                        ((components[1].coerceIn(0f, 1f) * 255).toLong() shl 8) or
                                        (components[2].coerceIn(0f, 1f) * 255).toLong()
                                } else 0xFFFFFF00L
                                PdfTextHighlight(
                                    pageIndex = pageIndex,
                                    bounds = rects,
                                    color = color,
                                    opacity = annotation.constantOpacity.coerceIn(0f, 1f)
                                )
                            }
                        if (marks.isNotEmpty()) put(pageIndex, marks)
                    }
                }
            }
        }

    /**
     * Merges editor highlights into [document] without destroying highlights that
     * are already in the PDF but unknown to the editor (for example when reading
     * them failed, or another tool added them). Existing Highlight annotations are
     * kept, editor highlights that already exist (same geometry and color) are not
     * duplicated, and only annotations matching [removedHighlightsByPage] — the
     * highlights the user explicitly removed/recolored in the editor — are deleted.
     *
     * Removing entries from /Annots is not by itself enough to make the old
     * highlights unrecoverable: they can stay reachable through the structure tree
     * or through other annotations' /IRT and /Popup references, which are stripped
     * below when a removal happens. The caller must additionally save with
     * [saveWithFreshDocumentCopy] instead of `document.save(...)`, so no other
     * reference in the loaded document (catalog name trees, AcroForm, outlines,
     * metadata) can carry removed annotation content into the output file.
     */
    suspend fun appendHighlights(
        document: PDDocument,
        highlightsByPage: Map<Int, List<PdfTextHighlight>>,
        removedHighlightsByPage: Map<Int, List<PdfTextHighlight>> = emptyMap()
    ) = withContext(Dispatchers.IO) {
        highlightsByPage.keys.forEach { pageIndex ->
            require(pageIndex in 0 until document.numberOfPages) {
                "A highlight refers to a page that no longer exists."
            }
        }
        removedHighlightsByPage.keys.forEach { pageIndex ->
            require(pageIndex in 0 until document.numberOfPages) {
                "A removed highlight refers to a page that no longer exists."
            }
        }
        val removedAnnotations = mutableSetOf<COSDictionary>()
        for (pageIndex in 0 until document.numberOfPages) {
            val removed = removedHighlightsByPage[pageIndex].orEmpty()
            if (removed.isEmpty()) continue
            val page = document.getPage(pageIndex)
            // PDPage.annotations may be exposed through a wrapper whose bulk-removal
            // operation does not reliably update the underlying /Annots COSArray.
            // Edit the page dictionary array directly.
            val annotationArray = page.cosObject.getCOSArray(COSName.ANNOTS) ?: continue
            val current = highlightsByPage[pageIndex].orEmpty()
            for (index in annotationArray.size() - 1 downTo 0) {
                val entry = annotationArray.getObject(index)
                if (entry !is COSDictionary ||
                    entry.getNameAsString(COSName.SUBTYPE) != PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                ) continue
                val matchesRemoved = removed.any { annotationMatchesHighlight(entry, it, page.cropBox, page.rotation) }
                val matchesCurrent = current.any { annotationMatchesHighlight(entry, it, page.cropBox, page.rotation) }
                if (matchesRemoved && !matchesCurrent) {
                    removedAnnotations += entry
                    annotationArray.remove(index)
                }
            }
        }
        if (removedAnnotations.isNotEmpty()) {
            // The structure tree can reference removed annotations and retain their
            // alternate text; remaining annotations can reference them via /IRT or
            // /Popup. Drop those references so the removed highlights are not
            // reachable even if the caller saves this document directly.
            val catalog = document.documentCatalog.cosObject
            catalog.removeItem(COSName.getPDFName("StructTreeRoot"))
            catalog.removeItem(COSName.getPDFName("MarkInfo"))
            for (pageIndex in 0 until document.numberOfPages) {
                val pageDictionary = document.getPage(pageIndex).cosObject
                pageDictionary.removeItem(COSName.getPDFName("StructParents"))
                val annotationArray = pageDictionary.getCOSArray(COSName.ANNOTS) ?: continue
                for (index in 0 until annotationArray.size()) {
                    val entry = annotationArray.getObject(index) as? COSDictionary ?: continue
                    listOf("IRT", "Popup").forEach { key ->
                        val reference = entry.getDictionaryObject(COSName.getPDFName(key))
                        if (reference is COSDictionary && reference in removedAnnotations) {
                            entry.removeItem(COSName.getPDFName(key))
                        }
                    }
                }
            }
        }
        highlightsByPage.toSortedMap().forEach { (pageIndex, highlights) ->
            val page = document.getPage(pageIndex)
            // Mutable: annotations added below join this list so duplicate
            // editor entries in the same call cannot duplicate a highlight.
            val existing = page.cosObject.getCOSArray(COSName.ANNOTS)
                ?.let { array ->
                    (0 until array.size()).mapNotNull { array.getObject(it) as? COSDictionary }
                        .filter {
                            it.getNameAsString(COSName.SUBTYPE) ==
                                PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                        }
                }.orEmpty().toMutableList()
            highlights.forEach { highlight ->
                require(highlight.pageIndex == pageIndex)
                // Merge, do not duplicate a highlight already present in the PDF.
                if (existing.any { annotationMatchesHighlight(it, highlight, page.cropBox, page.rotation) }) {
                    return@forEach
                }
                val quads = mutableListOf<Float>()
                var left = Float.POSITIVE_INFINITY
                var bottom = Float.POSITIVE_INFINITY
                var right = Float.NEGATIVE_INFINITY
                var top = Float.NEGATIVE_INFINITY
                highlight.bounds.forEach { rect ->
                    val pdf = displayRectToPdf(rect, page.cropBox, normalizedRotation(page.rotation))
                    left = minOf(left, pdf.left)
                    bottom = minOf(bottom, pdf.bottom)
                    right = maxOf(right, pdf.right)
                    top = maxOf(top, pdf.top)
                    // PDF text-markup quad order: top-left, top-right, bottom-left, bottom-right.
                    quads += pdf.left
                    quads += pdf.top
                    quads += pdf.right
                    quads += pdf.top
                    quads += pdf.left
                    quads += pdf.bottom
                    quads += pdf.right
                    quads += pdf.bottom
                }
                val argb = highlight.color
                val annotation = PDAnnotationTextMarkup(PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT).apply {
                    setRectangle(PDRectangle(left, bottom, right - left, top - bottom))
                    setQuadPoints(quads.toFloatArray())
                    setColor(
                        PDColor(
                            floatArrayOf(
                                ((argb shr 16) and 0xFF).toFloat() / 255f,
                                ((argb shr 8) and 0xFF).toFloat() / 255f,
                                (argb and 0xFF).toFloat() / 255f
                            ),
                            PDDeviceRGB.INSTANCE
                        )
                    )
                    setConstantOpacity(highlight.opacity)
                    setPage(page)
                    setPrinted(true)
                }
                page.annotations.add(annotation)
                existing += annotation.cosObject
            }
        }
    }

    /** True when an existing Highlight annotation has the same quads and color as [highlight]. */
    private fun annotationMatchesHighlight(
        annotation: COSDictionary,
        highlight: PdfTextHighlight,
        cropBox: PDRectangle,
        rotation: Int
    ): Boolean {
        val quadArray = annotation.getCOSArray(COSName.getPDFName("QuadPoints")) ?: return false
        if (quadArray.size() != highlight.bounds.size * 8) return false
        val annotationRects = (0 until quadArray.size() step 8).map { offset ->
            val values = (0 until 8).map { i ->
                (quadArray.getObject(offset + i) as? COSNumber)?.floatValue() ?: return false
            }
            PdfRect(
                left = minOf(values[0], values[2], values[4], values[6]),
                bottom = minOf(values[1], values[3], values[5], values[7]),
                right = maxOf(values[0], values[2], values[4], values[6]),
                top = maxOf(values[1], values[3], values[5], values[7])
            )
        }.toMutableList()
        val expected = highlight.bounds.map {
            displayRectToPdf(it, cropBox, normalizedRotation(rotation))
        }
        for (rect in expected) {
            val matchIndex = annotationRects.indexOfFirst { candidate ->
                kotlin.math.abs(candidate.left - rect.left) <= GEOMETRY_TOLERANCE_POINTS &&
                    kotlin.math.abs(candidate.bottom - rect.bottom) <= GEOMETRY_TOLERANCE_POINTS &&
                    kotlin.math.abs(candidate.right - rect.right) <= GEOMETRY_TOLERANCE_POINTS &&
                    kotlin.math.abs(candidate.top - rect.top) <= GEOMETRY_TOLERANCE_POINTS
            }
            if (matchIndex < 0) return false
            annotationRects.removeAt(matchIndex)
        }
        val colorArray = annotation.getCOSArray(COSName.getPDFName("C"))
        if (colorArray != null && colorArray.size() >= 3) {
            val components = (0 until 3).map {
                (colorArray.getObject(it) as? COSNumber)?.floatValue() ?: return false
            }
            val expectedComponents = listOf(
                ((highlight.color shr 16) and 0xFF).toFloat() / 255f,
                ((highlight.color shr 8) and 0xFF).toFloat() / 255f,
                (highlight.color and 0xFF).toFloat() / 255f
            )
            if (components.zip(expectedComponents).any { (actual, wanted) ->
                    kotlin.math.abs(actual - wanted) > COLOR_TOLERANCE
                }
            ) return false
        }
        return true
    }

    /**
     * Saves [document] by copying only its pages (with sanitized annotations,
     * including the current Highlight set) into a brand-new document. Callers that
     * removed highlights with [appendHighlights] must save through this instead of
     * `document.save(...)`, or removed highlight content can remain recoverable
     * through catalog/annotation references in the loaded document. Blocking I/O;
     * call from an IO dispatcher.
     */
    fun saveWithFreshDocumentCopy(document: PDDocument, output: File) {
        PdfFreshDocumentCopy.saveCopyOfPages(
            document,
            (0 until document.numberOfPages).toList(),
            output,
            preserveAnnotations = true
        )
    }

    private data class PdfRect(
        val left: Float,
        val bottom: Float,
        val right: Float,
        val top: Float
    )

    private fun displayRectToPdf(
        rect: PdfHighlightRect,
        cropBox: PDRectangle,
        rotation: Int
    ): PdfRect {
        val cx = cropBox.lowerLeftX
        val cy = cropBox.lowerLeftY
        val w = cropBox.width
        val h = cropBox.height
        return when (rotation) {
            90 -> PdfRect(cx + rect.top, cy + rect.left, cx + rect.bottom, cy + rect.right)
            180 -> PdfRect(cx + w - rect.right, cy + rect.top, cx + w - rect.left, cy + rect.bottom)
            270 -> PdfRect(cx + w - rect.bottom, cy + h - rect.right, cx + w - rect.top, cy + h - rect.left)
            else -> PdfRect(cx + rect.left, cy + h - rect.bottom, cx + rect.right, cy + h - rect.top)
        }
    }

    private fun pdfRectToDisplay(
        left: Float,
        bottom: Float,
        right: Float,
        top: Float,
        cropBox: PDRectangle,
        rotation: Int
    ): PdfHighlightRect {
        val cx = cropBox.lowerLeftX
        val cy = cropBox.lowerLeftY
        val w = cropBox.width
        val h = cropBox.height
        return when (rotation) {
            90 -> PdfHighlightRect(bottom - cy, left - cx, top - cy, right - cx)
            180 -> PdfHighlightRect(cx + w - right, bottom - cy, cx + w - left, top - cy)
            270 -> PdfHighlightRect(cy + h - top, cx + w - right, cy + h - bottom, cx + w - left)
            else -> PdfHighlightRect(left - cx, cy + h - top, right - cx, cy + h - bottom)
        }
    }

    private fun normalizedRotation(value: Int): Int = ((value % 360) + 360) % 360

    private companion object {
        const val GEOMETRY_TOLERANCE_POINTS = 1f
        const val COLOR_TOLERANCE = 0.02f
    }

    private fun <T> withLoadedDocument(sourceUri: Uri, block: (PDDocument) -> T): T {
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "pdf-highlight-${UUID.randomUUID()}.pdf")
        return try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(source).use { output -> input.copyTo(output) }
            } ?: throw IllegalArgumentException("Cannot open the source PDF.")
            PDDocument.load(source).use(block)
        } finally {
            source.delete()
        }
    }
}
