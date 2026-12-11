package com.example.engine.pdfbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix as AndroidMatrix
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.cos.COSArray
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSNumber
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdfparser.PDFStreamParser
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.PDResources
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.util.Matrix as PdfBoxMatrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * Rasterizes pages with selected redactions and preserves untouched page content. All page
 * annotations, interactive forms, document metadata and embedded-file name trees are stripped.
 */
class PdfSecureRedactionEngine(private val context: Context) {

    /** [hiddenTextWarningPages] are 1-based untouched pages that may still contain extractable hidden text. */
    data class RedactionResult(val file: File, val hiddenTextWarningPages: List<Int>)

    suspend fun redact(
        sourceUri: Uri,
        redactionsByPage: Map<Int, List<RectF>>,
        outputFileName: String,
        fillColor: Int? = Color.BLACK
    ): File = redactWithReport(sourceUri, redactionsByPage, outputFileName, fillColor).file

    suspend fun redactWithReport(
        sourceUri: Uri,
        redactionsByPage: Map<Int, List<RectF>>,
        outputFileName: String,
        fillColor: Int? = Color.BLACK
    ): RedactionResult = withContext(Dispatchers.IO) {
        require(redactionsByPage.isNotEmpty() && redactionsByPage.values.any { it.isNotEmpty() }) {
            "Select at least one area to redact."
        }
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "secure-redaction-source-${System.nanoTime()}.pdf")
        val output = createOutputFile(outputFileName)
        var hiddenTextWarningPages: List<Int> = emptyList()
        var descriptor: ParcelFileDescriptor? = null
        var renderer: PdfRenderer? = null
        try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(source).use { destination -> input.copyTo(destination) }
            } ?: throw IllegalArgumentException("Cannot read the source PDF.")
            require(source.isFile && source.length() > 0L) { "The source PDF is empty." }
            descriptor = ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY)
            renderer = PdfRenderer(descriptor)
            require(renderer.pageCount > 0) { "The source PDF has no pages." }
            require(redactionsByPage.keys.all { it in 0 until renderer.pageCount }) {
                "A selected redaction area refers to a page that does not exist."
            }

            // Build the output as a brand-new document: redacted pages become fresh
            // raster pages and untouched pages are imported without annotations or
            // private page entries. Saving the loaded source document would keep
            // redacted content reachable through catalog/annotation references even
            // after stripping keys. See PdfFreshDocumentCopy.
            PDDocument.load(source).use { sourceDocument ->
                require(sourceDocument.numberOfPages == renderer.pageCount) {
                    "The source PDF page count could not be verified for redaction."
                }
                // Untouched pages keep their native content stream (so their visible
                // text stays searchable). That also keeps any hidden extractable text
                // on those pages: invisible rendering mode, zero alpha/size, white
                // text, or optional-content marked text. Detect and report it rather
                // than implying the whole document was sanitized.
                hiddenTextWarningPages = pagesWithHiddenText(
                    sourceDocument,
                    (0 until sourceDocument.numberOfPages).filter { it !in redactionsByPage }
                )
                PDDocument().use { outputDocument ->
                    for (pageIndex in 0 until sourceDocument.numberOfPages) {
                        if (pageIndex !in redactionsByPage) {
                            PdfFreshDocumentCopy.importKeptPage(
                                outputDocument,
                                sourceDocument.getPage(pageIndex),
                                preserveAnnotations = false
                            )
                            continue
                        }
                        val page = renderer.openPage(pageIndex)
                        var bitmap: Bitmap? = null
                        try {
                            val scale = TARGET_DPI / POINTS_PER_INCH
                            val width = (page.width * scale).roundToInt().coerceAtLeast(1)
                            val height = (page.height * scale).roundToInt().coerceAtLeast(1)
                            require(width.toLong() * height.toLong() <= MAX_BITMAP_PIXELS) {
                                "Page ${pageIndex + 1} is too large to redact safely at 300 DPI."
                            }
                            bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                            bitmap.eraseColor(Color.WHITE)
                            val matrix = AndroidMatrix().apply {
                                setScale(width.toFloat() / page.width, height.toFloat() / page.height)
                            }
                            page.render(bitmap, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                            val boxes = redactionsByPage[pageIndex].orEmpty()
                            if (boxes.isNotEmpty()) {
                                if (fillColor == null) {
                                    reconstructBackgroundAroundText(bitmap, boxes, page.width.toFloat(), page.height.toFloat())
                                } else {
                                    applyRedactionRectangles(bitmap, boxes, page.width.toFloat(), page.height.toFloat(), fillColor = fillColor)
                                }
                            }
                            appendRasterizedReplacementPage(
                                document = outputDocument,
                                sourcePage = sourceDocument.getPage(pageIndex),
                                bitmap = bitmap,
                                widthPoints = page.width.toFloat(),
                                heightPoints = page.height.toFloat()
                            )
                        } finally {
                            bitmap?.recycle()
                            page.close()
                        }
                    }
                    // Defence in depth: the fresh document has no catalog private data,
                    // but strip again so a future import change cannot reintroduce it.
                    stripInteractiveAndPrivateDocumentData(outputDocument)
                    outputDocument.save(output)
                }
            }
            require(output.isFile && output.length() > 0L) { "The redacted PDF could not be saved." }
            RedactionResult(output, hiddenTextWarningPages)
        } catch (error: Exception) {
            output.delete()
            throw error
        } catch (error: LinkageError) {
            // Native PdfRenderer unavailable (e.g. Robolectric): clean up the
            // reserved output and fail honestly instead of leaking the file
            // and crashing with an Error callers do not expect.
            output.delete()
            throw IllegalStateException(
                "PDF rendering is unavailable, so the page could not be redacted safely.",
                error
            )
        } finally {
            try { renderer?.close() } catch (_: Exception) {} catch (_: LinkageError) {}
            try { descriptor?.close() } catch (_: Exception) {} catch (_: LinkageError) {}
            source.delete()
        }
    }

    /** Removes interactive objects and document-level private data before saving flattened pages. */
    internal fun stripInteractiveAndPrivateDocumentData(document: PDDocument) {
        // Widget annotations are stored in page /Annots; remove all annotations,
        // not only those on pages whose visible content is rasterized.
        for (page in document.pages) {
            page.cosObject.removeItem(COSName.ANNOTS)
            page.cosObject.removeItem(COSName.AA)
            page.cosObject.removeItem(COSName.getPDFName("AF"))
            // Page-level metadata and private application data may contain alternate
            // text or copies of content not represented by the visible page stream.
            page.cosObject.removeItem(COSName.METADATA)
            page.cosObject.removeItem(COSName.getPDFName("PieceInfo"))
            page.cosObject.removeItem(COSName.getPDFName("StructParents"))
            page.cosObject.removeItem(COSName.getPDFName("OC"))
            page.cosObject.removeItem(COSName.getPDFName("VP"))
            page.cosObject.removeItem(COSName.getPDFName("Dur"))
            page.cosObject.removeItem(COSName.getPDFName("Trans"))
            page.cosObject.removeItem(COSName.getPDFName("Thumb"))
        }
        val catalog = document.documentCatalog.cosObject
        // /AcroForm contains the interactive form field tree. /Names may contain
        // EmbeddedFiles and other document-level name trees. /Metadata is XMP.
        catalog.removeItem(COSName.ACRO_FORM)
        catalog.removeItem(COSName.NAMES)
        catalog.removeItem(COSName.METADATA)
        catalog.removeItem(COSName.AA)
        catalog.removeItem(COSName.OPEN_ACTION)
        catalog.removeItem(COSName.getPDFName("AF"))
        // Structure trees can retain /ActualText and alternate descriptions for
        // content removed from the visible page. Bookmarks and article threads can
        // also retain sensitive text or references to the original content.
        catalog.removeItem(COSName.getPDFName("StructTreeRoot"))
        catalog.removeItem(COSName.getPDFName("MarkInfo"))
        catalog.removeItem(COSName.getPDFName("Outlines"))
        catalog.removeItem(COSName.getPDFName("Threads"))
        catalog.removeItem(COSName.getPDFName("Perms"))
        catalog.removeItem(COSName.getPDFName("DSS"))
        catalog.removeItem(COSName.getPDFName("Collection"))
        // Optional-content configuration can define hidden layers whose text would
        // otherwise survive on untouched pages; page labels/viewer preferences and
        // legal/requirements entries can carry document-level text or references.
        catalog.removeItem(COSName.getPDFName("OCProperties"))
        catalog.removeItem(COSName.getPDFName("PageLabels"))
        catalog.removeItem(COSName.getPDFName("ViewerPreferences"))
        catalog.removeItem(COSName.getPDFName("Legal"))
        catalog.removeItem(COSName.getPDFName("Requirements"))
        catalog.removeItem(COSName.getPDFName("NeedsRendering"))
        // Remove the complete Info dictionary so title, author, subject, keywords,
        // creator, producer, and custom document properties are not retained.
        document.documentInformation.cosObject.clear()
    }

    internal fun applyRedactionRectangles(
        bitmap: Bitmap,
        rectanglesInPoints: List<RectF>,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        expansionPoints: Float = REDACTION_EXPANSION_POINTS,
        fillColor: Int? = Color.BLACK
    ) {
        require(!bitmap.isRecycled) { "Cannot redact a recycled page image." }
        require(pageWidthPoints > 0f && pageHeightPoints > 0f) { "Page dimensions must be positive." }
        val scaleX = bitmap.width / pageWidthPoints
        val scaleY = bitmap.height / pageHeightPoints
        rectanglesInPoints.forEach { bounds ->
            require(bounds.left.isFinite() && bounds.top.isFinite() &&
                bounds.right.isFinite() && bounds.bottom.isFinite() &&
                bounds.width() > 0f && bounds.height() > 0f) {
                "A redaction area has invalid coordinates."
            }
            val left = kotlin.math.floor(((bounds.left - expansionPoints) * scaleX).coerceIn(0f, bitmap.width.toFloat())).toInt()
            val top = kotlin.math.floor(((bounds.top - expansionPoints) * scaleY).coerceIn(0f, bitmap.height.toFloat())).toInt()
            val right = kotlin.math.ceil(((bounds.right + expansionPoints) * scaleX).coerceIn(0f, bitmap.width.toFloat())).toInt()
            val bottom = kotlin.math.ceil(((bounds.bottom + expansionPoints) * scaleY).coerceIn(0f, bitmap.height.toFloat())).toInt()
            require(right > left && bottom > top) {
                "A redaction area does not intersect the rendered page; refusing to save an unredacted result."
            }
            // Write opaque pixels directly so redaction is baked into the exported image.
            val color = requireNotNull(fillColor) { "A fill color is required for solid redaction." }
            val row = IntArray(right - left) { color }
            for (y in top until bottom) bitmap.setPixels(row, 0, row.size, left, y, row.size, 1)
        }
    }

    /**
     * Reconstructs a local background from narrow strips outside the selected text.
     * Directional interpolation preserves simple horizontal/vertical page structure
     * (such as rules and table lines) better than blending both axes together. It is
     * still not general-purpose texture-aware inpainting; complex photographs,
     * patterned paper and intersecting graphics require a dedicated inpainting engine.
     */
    internal fun reconstructBackgroundAroundText(
        bitmap: Bitmap,
        rectanglesInPoints: List<RectF>,
        pageWidthPoints: Float,
        pageHeightPoints: Float,
        expansionPoints: Float = REDACTION_EXPANSION_POINTS
    ) {
        require(!bitmap.isRecycled) { "Cannot reconstruct a recycled page image." }
        require(pageWidthPoints > 0f && pageHeightPoints > 0f) { "Page dimensions must be positive." }
        val scaleX = bitmap.width / pageWidthPoints
        val scaleY = bitmap.height / pageHeightPoints
        rectanglesInPoints.forEach { bounds ->
            require(bounds.left.isFinite() && bounds.top.isFinite() &&
                bounds.right.isFinite() && bounds.bottom.isFinite() &&
                bounds.width() > 0f && bounds.height() > 0f) {
                "A reconstruction area has invalid coordinates."
            }
            val left = kotlin.math.floor(((bounds.left - expansionPoints) * scaleX).coerceIn(0f, bitmap.width.toFloat())).toInt()
            val top = kotlin.math.floor(((bounds.top - expansionPoints) * scaleY).coerceIn(0f, bitmap.height.toFloat())).toInt()
            val right = kotlin.math.ceil(((bounds.right + expansionPoints) * scaleX).coerceIn(0f, bitmap.width.toFloat())).toInt()
            val bottom = kotlin.math.ceil(((bounds.bottom + expansionPoints) * scaleY).coerceIn(0f, bitmap.height.toFloat())).toInt()
            require(right > left && bottom > top) { "A reconstruction area does not intersect the rendered page." }

            val band = 3
            val topY = (top - band).coerceAtLeast(0)
            val bottomY = (bottom + band - 1).coerceAtMost(bitmap.height - 1)
            val leftX = (left - band).coerceAtLeast(0)
            val rightX = (right + band - 1).coerceAtMost(bitmap.width - 1)
            val width = right - left
            val height = bottom - top
            val topColors = IntArray(width) { x -> averageVertical(bitmap, left + x, topY, top.coerceAtMost(bitmap.height)) }
            val bottomColors = IntArray(width) { x -> averageVertical(bitmap, left + x, bottom.coerceAtLeast(0), (bottomY + 1).coerceAtMost(bitmap.height)) }
            val leftColors = IntArray(height) { y -> averageHorizontal(bitmap, leftX, left.coerceAtMost(bitmap.width), top + y) }
            val rightColors = IntArray(height) { y -> averageHorizontal(bitmap, right.coerceAtLeast(0), (rightX + 1).coerceAtMost(bitmap.width), top + y) }

            // Interpolate along the axis whose opposing borders best agree. When the
            // border differences tie, prefer the axis carrying more visible structure;
            // this keeps horizontal/vertical rules continuous instead of averaging them
            // into a soft grey blur.
            val horizontalMismatch = averageColorDifference(leftColors, rightColors)
            val verticalMismatch = averageColorDifference(topColors, bottomColors)
            val horizontalStructure = averageColorVariation(leftColors) + averageColorVariation(rightColors)
            val verticalStructure = averageColorVariation(topColors) + averageColorVariation(bottomColors)
            // Strong variation along both axes is a sign of a textured/photo background.
            // Directional interpolation would average that texture into a visible blur,
            // so fail safely instead of damaging the page with a guessed fill.
            if (horizontalStructure >= COMPLEX_BACKGROUND_VARIATION &&
                verticalStructure >= COMPLEX_BACKGROUND_VARIATION) {
                throw IllegalArgumentException(
                    "This scanned text is on a detailed or patterned background. " +
                        "Deletion was cancelled to avoid leaving a blurred patch."
                )
            }
            val useHorizontal = horizontalMismatch < verticalMismatch ||
                (kotlin.math.abs(horizontalMismatch - verticalMismatch) < 2f &&
                    horizontalStructure >= verticalStructure)

            for (y in 0 until height) {
                val ty = if (height <= 1) 0f else y.toFloat() / (height - 1)
                val row = IntArray(width)
                for (x in 0 until width) {
                    val tx = if (width <= 1) 0f else x.toFloat() / (width - 1)
                    row[x] = if (useHorizontal) {
                        blend(leftColors[y], rightColors[y], tx)
                    } else {
                        blend(topColors[x], bottomColors[x], ty)
                    }
                }
                bitmap.setPixels(row, 0, width, left, top + y, width, 1)
            }
        }
    }

    private fun averageVertical(bitmap: Bitmap, x: Int, startY: Int, endY: Int): Int {
        val start = startY.coerceIn(0, bitmap.height - 1)
        val end = endY.coerceIn(start + 1, bitmap.height)
        var a = 0L; var r = 0L; var g = 0L; var b = 0L
        for (y in start until end) {
            val c = bitmap.getPixel(x.coerceIn(0, bitmap.width - 1), y)
            a += Color.alpha(c); r += Color.red(c); g += Color.green(c); b += Color.blue(c)
        }
        val n = (end - start).toLong()
        return Color.argb((a / n).toInt(), (r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun averageHorizontal(bitmap: Bitmap, startX: Int, endX: Int, y: Int): Int {
        val start = startX.coerceIn(0, bitmap.width - 1)
        val end = endX.coerceIn(start + 1, bitmap.width)
        var a = 0L; var r = 0L; var g = 0L; var b = 0L
        for (x in start until end) {
            val c = bitmap.getPixel(x, y.coerceIn(0, bitmap.height - 1))
            a += Color.alpha(c); r += Color.red(c); g += Color.green(c); b += Color.blue(c)
        }
        val n = (end - start).toLong()
        return Color.argb((a / n).toInt(), (r / n).toInt(), (g / n).toInt(), (b / n).toInt())
    }

    private fun averageColorDifference(first: IntArray, second: IntArray): Float {
        if (first.isEmpty() || second.isEmpty()) return Float.MAX_VALUE
        val count = minOf(first.size, second.size)
        return (0 until count).sumOf { index ->
            val a = first[index]
            val b = second[index]
            (kotlin.math.abs(Color.red(a) - Color.red(b)) +
                kotlin.math.abs(Color.green(a) - Color.green(b)) +
                kotlin.math.abs(Color.blue(a) - Color.blue(b))).toDouble()
        }.toFloat() / count
    }

    private fun averageColorVariation(colors: IntArray): Float {
        if (colors.size < 2) return 0f
        return (1 until colors.size).sumOf { index ->
            val current = colors[index]
            val previous = colors[index - 1]
            (kotlin.math.abs(Color.red(current) - Color.red(previous)) +
                kotlin.math.abs(Color.green(current) - Color.green(previous)) +
                kotlin.math.abs(Color.blue(current) - Color.blue(previous))).toDouble() / 3.0
        }.toFloat() / (colors.size - 1)
    }

    private fun blend(first: Int, second: Int, fraction: Float): Int {
        val t = fraction.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(first) + (Color.alpha(second) - Color.alpha(first)) * t).roundToInt(),
            (Color.red(first) + (Color.red(second) - Color.red(first)) * t).roundToInt(),
            (Color.green(first) + (Color.green(second) - Color.green(first)) * t).roundToInt(),
            (Color.blue(first) + (Color.blue(second) - Color.blue(first)) * t).roundToInt()
        )
    }

    /**
     * Appends a fresh raster-only page to [document] (the new output document),
     * preserving the source page's media/crop boxes and rotation. Nothing from the
     * source page dictionary besides box geometry and user unit is carried over, so
     * its content, resources, annotations and thumbnail cannot reach the output.
     */
    private fun appendRasterizedReplacementPage(
        document: PDDocument,
        sourcePage: PDPage,
        bitmap: Bitmap,
        widthPoints: Float,
        heightPoints: Float
    ) {
        require(widthPoints > 0f && heightPoints > 0f) { "Page dimensions must be positive." }
        val mediaBox = sourcePage.mediaBox
        val page = PDPage(
            PDRectangle(mediaBox.lowerLeftX, mediaBox.lowerLeftY, mediaBox.width, mediaBox.height)
        )
        val cropBox = sourcePage.cropBox
        page.cropBox = PDRectangle(
            cropBox.lowerLeftX, cropBox.lowerLeftY, cropBox.width, cropBox.height
        )
        page.rotation = sourcePage.rotation
        listOf("BleedBox", "TrimBox", "ArtBox", "UserUnit").forEach { key ->
            sourcePage.cosObject.getItem(COSName.getPDFName(key))?.let { value ->
                page.cosObject.setItem(COSName.getPDFName(key), value)
            }
        }
        document.addPage(page)
        ByteArrayOutputStream().use { imageBytes ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, imageBytes)) {
                "Unable to encode the redacted page image."
            }
            val image = PDImageXObject.createFromByteArray(
                document, imageBytes.toByteArray(), "redacted-page"
            )
            PDPageContentStream(document, page).use { stream ->
                drawDisplayRaster(stream, image, page.cropBox, page.rotation, widthPoints, heightPoints)
            }
        }
    }

    /**
     * Draws a raster rendered in display space (PdfRenderer: CropBox size, page
     * rotation applied, origin top-left) into unrotated PDF content space.
     * Drawing at (0,0) with display dimensions would double-apply rotation and
     * ignore a non-zero CropBox origin, misplacing/squashing the page (and the
     * redaction boxes baked into it). The matrix maps image-local coordinates
     * (s right, t up from the display bottom edge) back to content coordinates.
     */
    internal fun displayRasterTransform(cropBox: PDRectangle, rotation: Int): PdfBoxMatrix {
        val cx = cropBox.lowerLeftX
        val cy = cropBox.lowerLeftY
        val w = cropBox.width
        val h = cropBox.height
        return when (((rotation % 360) + 360) % 360) {
            90 -> PdfBoxMatrix(0f, 1f, -1f, 0f, cx + w, cy)
            180 -> PdfBoxMatrix(-1f, 0f, 0f, -1f, cx + w, cy + h)
            270 -> PdfBoxMatrix(0f, -1f, 1f, 0f, cx, cy + h)
            else -> PdfBoxMatrix(1f, 0f, 0f, 1f, cx, cy)
        }
    }

    private fun drawDisplayRaster(
        stream: PDPageContentStream,
        image: PDImageXObject,
        cropBox: PDRectangle,
        rotation: Int,
        widthPoints: Float,
        heightPoints: Float
    ) {
        stream.saveGraphicsState()
        try {
            stream.transform(displayRasterTransform(cropBox, rotation))
            stream.drawImage(image, 0f, 0f, widthPoints, heightPoints)
        } finally {
            stream.restoreGraphicsState()
        }
    }

    /**
     * Replaces only the selected page's content stream in place. This alone is not
     * secure redaction: the caller must copy the result into a fresh document
     * (see PdfFreshDocumentCopy) before saving, as [redact] does, or removed
     * content can remain recoverable through other references.
     */
    internal fun replacePageWithRasterizedImage(
        document: PDDocument,
        page: PDPage,
        bitmap: Bitmap,
        widthPoints: Float,
        heightPoints: Float
    ) {
        require(widthPoints > 0f && heightPoints > 0f) { "Page dimensions must be positive." }
        // The old page resource dictionary can still hold the original embedded fonts,
        // images, and color spaces after its content stream is overwritten. Drop it before
        // adding the single new raster image so redacted source objects are not retained.
        page.resources = PDResources()
        page.cosObject.removeItem(COSName.getPDFName("Thumb"))
        ByteArrayOutputStream().use { imageBytes ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, imageBytes)) {
                "Unable to encode the redacted page image."
            }
            val image = PDImageXObject.createFromByteArray(document, imageBytes.toByteArray(), "redacted-page")
            PDPageContentStream(
                document,
                page,
                PDPageContentStream.AppendMode.OVERWRITE,
                true,
                true
            ).use { stream ->
                drawDisplayRaster(stream, image, page.cropBox, page.rotation, widthPoints, heightPoints)
            }
        }
    }

    internal fun appendRasterizedPage(
        document: PDDocument,
        bitmap: Bitmap,
        widthPoints: Float,
        heightPoints: Float
    ) {
        require(widthPoints > 0f && heightPoints > 0f) { "Page dimensions must be positive." }
        ByteArrayOutputStream().use { imageBytes ->
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, imageBytes)) {
                "Unable to encode the redacted page image."
            }
            val page = PDPage(PDRectangle(widthPoints, heightPoints))
            document.addPage(page)
            val image = PDImageXObject.createFromByteArray(document, imageBytes.toByteArray(), "flattened-redacted-page")
            PDPageContentStream(document, page).use { stream ->
                stream.drawImage(image, 0f, 0f, widthPoints, heightPoints)
            }
        }
    }

    /**
     * Returns 1-based numbers of [pageIndices] whose content stream shows text in a
     * way that is extractable but not (reliably) visible: text rendering mode 3
     * (invisible, e.g. an OCR layer) or 7 (clip only), zero non-stroking alpha,
     * zero font size, white fill, or optional-content marked content (whose layer
     * visibility is not preserved by the fresh-document copy). This is a warning
     * heuristic, not proof of concealment: white text on a dark background and OCR
     * layers are legitimate, and text clipped/off-page or inside Type3 glyphs is
     * not detected. Form XObjects are followed (depth-capped, cycle-safe).
     */
    internal fun pagesWithHiddenText(document: PDDocument, pageIndices: List<Int>): List<Int> =
        pageIndices.filter { index ->
            runCatching {
                val page = document.getPage(index)
                val parser = PDFStreamParser(page)
                parser.parse()
                streamShowsHiddenText(parser.tokens, page.resources, HiddenTextState(), 0, mutableSetOf())
            }.getOrDefault(false)
        }.map { it + 1 }

    private data class HiddenTextState(
        var renderingMode: Int = 0,
        var nonStrokingAlpha: Float = 1f,
        var fontSize: Float = 1f,
        var whiteFill: Boolean = false,
        var optionalContentDepth: Int = 0
    ) {
        fun copyState() = copy()
        val isHidden: Boolean
            get() = renderingMode == 3 || renderingMode == 7 ||
                nonStrokingAlpha <= 0f || fontSize <= 0f || whiteFill ||
                optionalContentDepth > 0
    }

    private fun streamShowsHiddenText(
        tokens: List<Any>,
        resources: PDResources?,
        initial: HiddenTextState,
        depth: Int,
        visitedForms: MutableSet<COSDictionary>
    ): Boolean {
        var state = initial.copyState()
        val stack = ArrayDeque<HiddenTextState>()
        val markedContentStack = ArrayDeque<Boolean>()
        fun numberAt(index: Int): Float? =
            (tokens.getOrNull(index) as? COSNumber)?.floatValue()
        for (index in tokens.indices) {
            val operator = tokens[index] as? Operator ?: continue
            when (operator.name) {
                "q" -> stack.addLast(state.copyState())
                "Q" -> if (stack.isNotEmpty()) state = stack.removeLast()
                "Tr" -> numberAt(index - 1)?.let { state.renderingMode = it.toInt() }
                "Tf" -> numberAt(index - 1)?.let { state.fontSize = it }
                "rg" -> {
                    val r = numberAt(index - 3); val g = numberAt(index - 2); val b = numberAt(index - 1)
                    if (r != null && g != null && b != null) {
                        state.whiteFill = r >= 0.99f && g >= 0.99f && b >= 0.99f
                    }
                }
                "g" -> numberAt(index - 1)?.let { state.whiteFill = it >= 0.99f }
                "k" -> {
                    val values = (1..4).map { numberAt(index - it) }
                    if (values.all { it != null }) {
                        state.whiteFill = values.all { (it ?: 1f) <= 0.01f }
                    }
                }
                "gs" -> {
                    val name = tokens.getOrNull(index - 1) as? COSName
                    val extState = name?.let {
                        runCatching { resources?.getExtGState(it) }.getOrNull()
                    }
                    extState?.nonStrokingAlphaConstant?.let { state.nonStrokingAlpha = it }
                }
                "BDC", "BMC" -> {
                    val tag = tokens.getOrNull(index - if (operator.name == "BDC") 2 else 1) as? COSName
                    val properties = if (operator.name == "BDC") tokens.getOrNull(index - 1) else null
                    val isOptionalContent = tag?.name == "OC" ||
                        (properties is COSDictionary &&
                            properties.containsKey(COSName.getPDFName("OC")))
                    markedContentStack.addLast(isOptionalContent)
                    if (isOptionalContent) state.optionalContentDepth++
                }
                "EMC" -> {
                    if (markedContentStack.isNotEmpty() && markedContentStack.removeLast()) {
                        state.optionalContentDepth = (state.optionalContentDepth - 1).coerceAtLeast(0)
                    }
                }
                "Tj", "TJ", "'", "\"" -> {
                    if (state.isHidden && showsNonEmptyText(tokens, index)) return true
                }
                "Do" -> {
                    if (depth >= MAX_FORM_XOBJECT_DEPTH) continue
                    val name = tokens.getOrNull(index - 1) as? COSName ?: continue
                    val xObject = runCatching { resources?.getXObject(name) }.getOrNull()
                    if (xObject is PDFormXObject && visitedForms.add(xObject.cosObject)) {
                        val formParser = PDFStreamParser(xObject.cosObject)
                        formParser.parse()
                        if (streamShowsHiddenText(
                                formParser.tokens,
                                xObject.resources ?: resources,
                                state,
                                depth + 1,
                                visitedForms
                            )
                        ) return true
                    }
                }
            }
        }
        return false
    }

    private fun showsNonEmptyText(tokens: List<Any>, operatorIndex: Int): Boolean {
        fun stringHasText(value: Any?): Boolean =
            value is COSString && value.bytes.any { it.toInt() !in setOf(0, 9, 10, 13, 32) }
        val operand = tokens.getOrNull(operatorIndex - 1)
        if (stringHasText(operand)) return true
        if (operand is COSArray) {
            for (i in 0 until operand.size()) {
                if (stringHasText(operand.getObject(i))) return true
            }
        }
        return false
    }

    private fun createOutputFile(fileName: String): File {
        val directory = File(context.filesDir, "documents").apply { if (!exists()) mkdirs() }
        val base = fileName.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .removeSuffix(".pdf").ifBlank { "Redacted_Document" }
        var candidate = File(directory, "$base.pdf")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base($suffix).pdf")
            suffix++
        }
        return candidate
    }

    private companion object {
        const val POINTS_PER_INCH = 72f
        const val TARGET_DPI = 300f
        const val MAX_BITMAP_PIXELS = 18_000_000L
        const val COMPLEX_BACKGROUND_VARIATION = 18f
        const val REDACTION_EXPANSION_POINTS = 1.5f
        const val MAX_FORM_XOBJECT_DEPTH = 4
    }
}
