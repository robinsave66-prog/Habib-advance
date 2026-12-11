package com.example.engine.pdfbox

import android.content.Context
import android.net.Uri
import com.example.engine.editor.PdfHighlightRect
import com.example.engine.editor.PdfTextHighlight
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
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
                                        page.mediaBox.width, page.mediaBox.height,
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
     * Replaces the editor-owned Highlight annotations in [document] in place.
     *
     * Removing entries from /Annots is not by itself enough to make the old
     * highlights unrecoverable: they can stay reachable through the structure tree
     * or through other annotations' /IRT and /Popup references, which are stripped
     * below. The caller must additionally save with [saveWithFreshDocumentCopy]
     * instead of `document.save(...)`, so no other reference in the loaded document
     * (catalog name trees, AcroForm, outlines, metadata) can carry removed
     * annotation content into the output file.
     */
    suspend fun appendHighlights(
        document: PDDocument,
        highlightsByPage: Map<Int, List<PdfTextHighlight>>
    ) = withContext(Dispatchers.IO) {
        val removedHighlights = mutableSetOf<COSDictionary>()
        for (pageIndex in 0 until document.numberOfPages) {
            // PDPage.annotations may be exposed through a wrapper whose bulk-removal
            // operation does not reliably update the underlying /Annots COSArray.
            // Edit the page dictionary array directly so old highlight entries are
            // actually removed before the replacement set is appended.
            val annotationArray = document.getPage(pageIndex).cosObject.getCOSArray(COSName.ANNOTS)
                ?: continue
            for (index in annotationArray.size() - 1 downTo 0) {
                val entry = annotationArray.getObject(index)
                if (entry is COSDictionary &&
                    entry.getNameAsString(COSName.SUBTYPE) == PDAnnotationTextMarkup.SUB_TYPE_HIGHLIGHT
                ) {
                    removedHighlights += entry
                    annotationArray.remove(index)
                }
            }
        }
        if (removedHighlights.isNotEmpty()) {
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
                        if (reference is COSDictionary && reference in removedHighlights) {
                            entry.removeItem(COSName.getPDFName(key))
                        }
                    }
                }
            }
        }
        highlightsByPage.toSortedMap().forEach { (pageIndex, highlights) ->
            require(pageIndex in 0 until document.numberOfPages) {
                "A highlight refers to a page that no longer exists."
            }
            val page = document.getPage(pageIndex)
            highlights.forEach { highlight ->
                require(highlight.pageIndex == pageIndex)
                val quads = mutableListOf<Float>()
                var left = Float.POSITIVE_INFINITY
                var bottom = Float.POSITIVE_INFINITY
                var right = Float.NEGATIVE_INFINITY
                var top = Float.NEGATIVE_INFINITY
                highlight.bounds.forEach { rect ->
                    val pdf = displayRectToPdf(
                        rect, page.mediaBox.width, page.mediaBox.height,
                        normalizedRotation(page.rotation)
                    )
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
            }
        }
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
        pageWidth: Float,
        pageHeight: Float,
        rotation: Int
    ): PdfRect = when (rotation) {
        90 -> PdfRect(rect.top, rect.left, rect.bottom, rect.right)
        180 -> PdfRect(pageWidth - rect.right, rect.top, pageWidth - rect.left, rect.bottom)
        270 -> PdfRect(pageWidth - rect.bottom, pageHeight - rect.right, pageWidth - rect.top, pageHeight - rect.left)
        else -> PdfRect(rect.left, pageHeight - rect.bottom, rect.right, pageHeight - rect.top)
    }

    private fun pdfRectToDisplay(
        left: Float,
        bottom: Float,
        right: Float,
        top: Float,
        pageWidth: Float,
        pageHeight: Float,
        rotation: Int
    ): PdfHighlightRect = when (rotation) {
        90 -> PdfHighlightRect(bottom, left, top, right)
        180 -> PdfHighlightRect(pageWidth - right, bottom, pageWidth - left, top)
        270 -> PdfHighlightRect(pageHeight - top, pageWidth - right, pageHeight - bottom, pageWidth - left)
        else -> PdfHighlightRect(left, pageHeight - top, right, pageHeight - bottom)
    }

    private fun normalizedRotation(value: Int): Int = ((value % 360) + 360) % 360

    private fun <T> withLoadedDocument(sourceUri: Uri, block: (PDDocument) -> T): T {
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "pdf-highlight-${System.currentTimeMillis()}.pdf")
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
