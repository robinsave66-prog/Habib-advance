package com.example.engine.pdfbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.net.Uri
import com.example.engine.editor.EditorElement
import com.example.engine.editor.ImageElement
import com.example.engine.editor.ShapeElement
import com.example.engine.editor.ShapeType
import com.example.engine.editor.SignatureElement
import com.example.engine.editor.TextElement
import com.example.engine.editor.localStrokesPt
import com.example.engine.editor.PdfTextHighlight
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID

/**
 * Appends editor objects to the original PDF page content streams.
 * Existing PDF page content is retained; this is not arbitrary inline text-object editing.
 */
class PdfBoxOverlayExportEngine(private val context: Context) {
    private val highlightAnnotationEngine = PdfTextHighlightAnnotationEngine(context)
    // Bundle a deterministic Bengali typeface; do not rely on OEM/system font fallback.
    private val bengaliTypeface: Typeface by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        Typeface.createFromAsset(context.assets, "fonts/NotoSansBengali[wdth,wght].ttf")
    }

    suspend fun export(
        sourceUri: Uri,
        elementsByPage: Map<Int, List<EditorElement>>,
        outputFileName: String,
        highlightsByPage: Map<Int, List<PdfTextHighlight>> = emptyMap(),
        removedHighlightsByPage: Map<Int, List<PdfTextHighlight>> = emptyMap()
    ): File = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context)
        val source = File(context.cacheDir, "overlay-export-${UUID.randomUUID()}.pdf")
        val output = createOutputFile(outputFileName)
        try {
            context.contentResolver.openInputStream(sourceUri)?.use { input ->
                FileOutputStream(source).use { destination -> input.copyTo(destination) }
            } ?: throw IllegalArgumentException("Cannot open the source PDF.")

            PDDocument.load(source).use { document ->
                require(document.numberOfPages > 0) { "The source PDF has no pages." }
                elementsByPage.toSortedMap().forEach { (pageIndex, elements) ->
                    require(pageIndex in 0 until document.numberOfPages) {
                        "An edited object refers to a page that no longer exists."
                    }
                    if (elements.isNotEmpty()) {
                        val page = document.getPage(pageIndex)
                        PDPageContentStream(
                            document, page,
                            PDPageContentStream.AppendMode.APPEND,
                            true, true
                        ).use { stream ->
                            elements.sortedBy { it.zIndex }.forEach { element ->
                                drawElement(
                                    document,
                                    stream,
                                    page.mediaBox.height,
                                    mapRotatedDisplayElementToPdf(element, page.cropBox, page.mediaBox.height, page.rotation)
                                )
                            }
                        }
                    }
                }
                highlightAnnotationEngine.appendHighlights(document, highlightsByPage, removedHighlightsByPage)
                highlightAnnotationEngine.saveWithFreshDocumentCopy(document, output)
            }
            output
        } catch (error: Exception) {
            output.delete()
            throw error
        } finally {
            source.delete()
        }
    }

    /**
     * Editor coordinates follow the page orientation shown by PdfRenderer (display
     * space: CropBox size, rotation applied, origin top-left, rotation clockwise).
     * PDF content streams use unrotated content space (origin at the MediaBox
     * lower-left as drawn by [drawElement], y up, rotation counter-clockwise).
     *
     * The element keeps its own width/height and is rotated as a whole around its
     * centre; only the centre is mapped through the page rotation/CropBox offset.
     * Swapping width/height instead would distort asymmetric content (text lines,
     * signature paths, arrows). The mapped rotation is `pageRotation -
     * element.rotationDegrees`: the editor angle is clockwise in display space,
     * while Matrix.getRotateInstance takes a counter-clockwise angle in content
     * space, so the sign must be negated (for an unrotated page this is simply
     * `-element.rotationDegrees`).
     */
    private fun mapRotatedDisplayElementToPdf(
        element: EditorElement,
        cropBox: PDRectangle,
        mediaBoxHeight: Float,
        pageRotation: Int
    ): EditorElement {
        val rotation = ((pageRotation % 360) + 360) % 360
        val cx = cropBox.lowerLeftX
        val cy = cropBox.lowerLeftY
        val w = cropBox.width
        val h = cropBox.height
        val centerDisplayX = element.x + element.width / 2f
        val centerDisplayY = element.y + element.height / 2f
        // Display point (u right, v down from CropBox top-left after rotation)
        // to unrotated content point (x right, y up).
        val (centerContentX, centerContentY) = when (rotation) {
            90 -> (cx + centerDisplayY) to (cy + centerDisplayX)
            180 -> (cx + w - centerDisplayX) to (cy + centerDisplayY)
            270 -> (cx + w - centerDisplayY) to (cy + h - centerDisplayX)
            else -> (cx + centerDisplayX) to (cy + h - centerDisplayY)
        }
        return element
            .copyWithPosition(
                centerContentX - element.width / 2f,
                mediaBoxHeight - centerContentY - element.height / 2f
            )
            .copyWithRotation(rotation - element.rotationDegrees)
    }

    private fun drawElement(
        document: PDDocument,
        stream: PDPageContentStream,
        pageHeight: Float,
        element: EditorElement
    ) {
        stream.saveGraphicsState()
        try {
            stream.transform(Matrix.getTranslateInstance(element.x, pageHeight - element.y - element.height))
            if (element.rotationDegrees != 0f) {
                stream.transform(
                    Matrix.getRotateInstance(
                        Math.toRadians(element.rotationDegrees.toDouble()),
                        element.width / 2f, element.height / 2f
                    )
                )
            }
            val alpha = element.opacity.coerceIn(0f, 1f)
            val state = PDExtendedGraphicsState().apply {
                nonStrokingAlphaConstant = alpha
                strokingAlphaConstant = alpha
            }
            stream.setGraphicsStateParameters(state)
            when (element) {
                is TextElement -> drawText(document, stream, element)
                is ShapeElement -> drawShape(stream, element)
                is SignatureElement -> drawSignature(stream, element)
                is ImageElement -> drawImage(document, stream, element)
            }
        } finally {
            stream.restoreGraphicsState()
        }
    }

    private fun drawText(document: PDDocument, stream: PDPageContentStream, element: TextElement) {
        // Android shapes Bengali and Arabic scripts (including RTL text); PDFBox's
        // built-in Helvetica Type 1 font cannot encode them. Render these overlays with
        // Android's text layout engine rather than failing the whole PDF export.
        if (element.text.any { it.code in 0x0980..0x09FF || it.code in 0x0600..0x06FF ||
                it.code in 0x0750..0x077F || it.code in 0x08A0..0x08FF ||
                it.code in 0xFB50..0xFDFF || it.code in 0xFE70..0xFEFF ||
                it.code in 0x1EE00..0x1EEFF }) {
            drawComplexScriptTextImage(document, stream, element)
            return
        }
        // Background is drawn after wrapping below, sized to the wrapped
        // height so reflowed lines keep their background.
        val font = when {
            element.isBold && element.isItalic -> PDType1Font.HELVETICA_BOLD_OBLIQUE
            element.isBold -> PDType1Font.HELVETICA_BOLD
            element.isItalic -> PDType1Font.HELVETICA_OBLIQUE
            else -> PDType1Font.HELVETICA
        }
        val fontSize = element.fontSizePt.coerceAtLeast(1f)
        fun measure(text: String): Float = try {
            font.getStringWidth(text) / 1000f * fontSize
        } catch (error: Exception) {
            throw IllegalArgumentException(
                "The built-in PDF font cannot encode this text. Bengali export needs a compatible embedded font.",
                error
            )
        }
        // The editor wraps text inside its box; export must do the same instead of
        // drawing one overflowing line (and must honour explicit newlines).
        // 2pt inset matches the editor/creator preview padding (WYSIWYG).
        val inset = 2f
        val textWidth = (element.width - inset * 2).coerceAtLeast(1f)
        val lines = wrapLatinText(element.text, textWidth, ::measure)
        val lineHeight = fontSize * 1.3f
        if (element.backgroundColor != null) {
            // Cover the full wrapped height: added lines reflow below the
            // original box instead of losing their background (or clipping).
            val bgHeight = maxOf(element.height, lines.size * lineHeight + inset)
            setFillColor(stream, element.backgroundColor)
            stream.addRect(0f, element.height - bgHeight, element.width, bgHeight)
            stream.fill()
        }
        setFillColor(stream, element.textColor)
        var baseline = (element.height - inset - fontSize * 0.85f).coerceAtLeast(0f)
        lines.forEach { line ->
            val lineWidth = measure(line)
            val x = when (element.textAlign.uppercase()) {
                "CENTER" -> inset + ((textWidth - lineWidth) / 2f).coerceAtLeast(0f)
                "RIGHT" -> inset + (textWidth - lineWidth).coerceAtLeast(0f)
                else -> inset
            }
            if (line.isNotEmpty()) {
                stream.beginText()
                stream.setFont(font, fontSize)
                stream.newLineAtOffset(x, baseline)
                try {
                    stream.showText(line)
                } catch (error: Exception) {
                    throw IllegalArgumentException(
                        "The built-in PDF font cannot encode this text. Bengali/Arabic export needs a compatible embedded font.",
                        error
                    )
                } finally {
                    stream.endText()
                }
                if (element.isUnderline) {
                    setStrokeColor(stream, element.textColor)
                    stream.setLineWidth((fontSize / 16f).coerceAtLeast(0.5f))
                    val y = (baseline - 2f).coerceAtLeast(0f)
                    stream.moveTo(x, y)
                    stream.lineTo((x + lineWidth).coerceAtMost(element.width - inset), y)
                    stream.stroke()
                }
            }
            baseline -= lineHeight
        }
    }

    private fun drawComplexScriptTextImage(
        document: PDDocument,
        stream: PDPageContentStream,
        element: TextElement
    ) {
        require(element.width > 0f && element.height > 0f) {
            "Bengali text needs a text box with positive width and height."
        }

            val typefaceStyle = when {
                element.isBold && element.isItalic -> Typeface.BOLD_ITALIC
                element.isBold -> Typeface.BOLD
                element.isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            val hasBengali = element.text.any { it.code in 0x0980..0x09FF }
            val baseTypeface = if (hasBengali) {
                bengaliTypeface
            } else {
                // Android's sans-serif fallback includes Arabic glyphs and shaping.
                Typeface.create("sans-serif", Typeface.NORMAL)
            }
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
                color = element.textColor.toInt()
                textSize = element.fontSizePt.coerceAtLeast(1f)
                typeface = Typeface.create(baseTypeface, typefaceStyle)
                isUnderlineText = element.isUnderline
            }
            val alignment = when (element.textAlign.uppercase()) {
                "CENTER" -> Layout.Alignment.ALIGN_CENTER
                "RIGHT" -> Layout.Alignment.ALIGN_OPPOSITE
                else -> Layout.Alignment.ALIGN_NORMAL
            }
            // 2pt inset matches the editor/creator preview padding (WYSIWYG).
            val inset = 2f
            val layoutWidth = (element.width - inset * 2).toInt().coerceAtLeast(1)
            val layout = StaticLayout.Builder
                .obtain(element.text, 0, element.text.length, paint, layoutWidth)
                .setAlignment(alignment)
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setTextDirection(
                    if (element.text.any { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F ||
                            it.code in 0x08A0..0x08FF || it.code in 0xFB50..0xFDFF ||
                            it.code in 0xFE70..0xFEFF || it.code in 0x1EE00..0x1EEFF }) {
                        android.text.TextDirectionHeuristics.FIRSTSTRONG_RTL
                    } else {
                        android.text.TextDirectionHeuristics.FIRSTSTRONG_LTR
                    }
                )
                .build()
            // Reflow: text added to a paragraph wraps inside the block width
            // and grows downward past the original box height instead of
            // being clipped at the box edge.
            val drawnHeight = maxOf(element.height, layout.height + inset * 2)
            // Cap raster size so a huge text box cannot exhaust memory; scale
            // down instead of failing so the text still exports.
            val maxScale = kotlin.math.sqrt(
                MAX_TEXT_BITMAP_PIXELS.toDouble() /
                    (element.width.toDouble() * drawnHeight.toDouble())
            ).toFloat()
            val scale = minOf(3f, maxScale).coerceAtLeast(0.1f)
            val bitmapWidth = (element.width * scale).toInt().coerceAtLeast(1)
            val bitmapHeight = (drawnHeight * scale).toInt().coerceAtLeast(1)
            val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.scale(scale, scale)
                element.backgroundColor?.let { background ->
                    val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = background.toInt()
                        style = Paint.Style.FILL
                    }
                    canvas.drawRect(0f, 0f, element.width, drawnHeight, backgroundPaint)
                }
                canvas.save()
                canvas.translate(inset, inset)
                layout.draw(canvas)
                canvas.restore()

                ByteArrayOutputStream().use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                        "Unable to render Bengali text for PDF export."
                    }
                    val image = PDImageXObject.createFromByteArray(
                        document, output.toByteArray(), "bengali-text-overlay"
                    )
                    // Top-aligned with the element box; extra wrapped height
                    // extends below it (PDF y grows upward from the box bottom).
                    stream.drawImage(
                        image, 0f, element.height - drawnHeight,
                        element.width, drawnHeight
                    )
                }
            } finally {
                bitmap.recycle()
            }
    }

    private fun drawShape(stream: PDPageContentStream, element: ShapeElement) {
        if (element.fillColor != null || element.shapeType == ShapeType.HIGHLIGHT_BOX) {
            setFillColor(stream, element.fillColor ?: element.strokeColor)
            if (element.shapeType == ShapeType.HIGHLIGHT_BOX) {
                val highlightState = PDExtendedGraphicsState().apply {
                    nonStrokingAlphaConstant = element.opacity.coerceIn(0f, 1f) * 0.35f
                }
                stream.setGraphicsStateParameters(highlightState)
            }
            if (element.shapeType == ShapeType.CIRCLE) {
                // Circle/Oval is inscribed in the element box (an oval when
                // width != height), matching the editor/creator previews.
                addEllipse(stream, element.width / 2f, element.height / 2f,
                    element.width / 2f, element.height / 2f)
            } else {
                stream.addRect(0f, 0f, element.width, element.height)
            }
            stream.fill()
        }
        if (element.shapeType == ShapeType.HIGHLIGHT_BOX || element.strokeWidthPt <= 0f) return
        setStrokeColor(stream, element.strokeColor)
        stream.setLineWidth(element.strokeWidthPt)
        when (element.shapeType) {
            ShapeType.RECTANGLE, ShapeType.HIGHLIGHT_BOX -> {
                stream.addRect(0f, 0f, element.width, element.height)
                stream.stroke()
            }
            ShapeType.CIRCLE -> {
                addEllipse(stream, element.width / 2f, element.height / 2f,
                    element.width / 2f, element.height / 2f)
                stream.stroke()
            }
            ShapeType.LINE -> {
                stream.moveTo(0f, element.height)
                stream.lineTo(element.width, 0f)
                stream.stroke()
            }
            ShapeType.ARROW -> {
                val mid = element.height / 2f
                stream.moveTo(0f, mid)
                stream.lineTo(element.width, mid)
                stream.stroke()
                val head = 10f
                stream.moveTo(element.width - head, mid + head * 0.6f)
                stream.lineTo(element.width, mid)
                stream.lineTo(element.width - head, mid - head * 0.6f)
                stream.stroke()
            }
        }
    }

    private fun drawSignature(stream: PDPageContentStream, element: SignatureElement) {
        val strokes = element.localStrokesPt()
        if (strokes.isEmpty()) return
        setStrokeColor(stream, element.inkColor)
        stream.setLineWidth(element.inkWidthPt.coerceAtLeast(0.5f))
        stream.setLineCapStyle(1)
        stream.setLineJoinStyle(1)
        for (stroke in strokes) {
            if (stroke.size == 1) {
                // A single tap is a dot, not an invisible zero-length line.
                val dot = stroke.first()
                val radius = element.inkWidthPt.coerceAtLeast(0.5f) / 2f
                setFillColor(stream, element.inkColor)
                addEllipse(stream, dot.first, element.height - dot.second, radius, radius)
                stream.fill()
                continue
            }
            val first = stroke.first()
            stream.moveTo(first.first, element.height - first.second)
            stroke.drop(1).forEach { point ->
                stream.lineTo(point.first, element.height - point.second)
            }
            stream.stroke()
        }
    }

    private fun drawImage(document: PDDocument, stream: PDPageContentStream, element: ImageElement) {
        val bytes = context.contentResolver.openInputStream(Uri.parse(element.imageUri))?.use {
            readBytesLimited(it, MAX_IMAGE_BYTES)
        } ?: throw IllegalArgumentException("Cannot read the inserted image.")
        val image = PDImageXObject.createFromByteArray(document, bytes, "editor-image")
        stream.drawImage(image, 0f, 0f, element.width, element.height)
    }

    private fun addEllipse(
        stream: PDPageContentStream, cx: Float, cy: Float, radiusX: Float, radiusY: Float
    ) {
        val kx = 0.55228475f * radiusX
        val ky = 0.55228475f * radiusY
        stream.moveTo(cx + radiusX, cy)
        stream.curveTo(cx + radiusX, cy + ky, cx + kx, cy + radiusY, cx, cy + radiusY)
        stream.curveTo(cx - kx, cy + radiusY, cx - radiusX, cy + ky, cx - radiusX, cy)
        stream.curveTo(cx - radiusX, cy - ky, cx - kx, cy - radiusY, cx, cy - radiusY)
        stream.curveTo(cx + kx, cy - radiusY, cx + radiusX, cy - ky, cx + radiusX, cy)
        stream.closePath()
    }

    private fun setFillColor(stream: PDPageContentStream, argb: Long) {
        stream.setNonStrokingColor(
            ((argb shr 16) and 0xFF).toInt(),
            ((argb shr 8) and 0xFF).toInt(),
            (argb and 0xFF).toInt()
        )
    }

    private fun setStrokeColor(stream: PDPageContentStream, argb: Long) {
        stream.setStrokingColor(
            ((argb shr 16) and 0xFF).toInt(),
            ((argb shr 8) and 0xFF).toInt(),
            (argb and 0xFF).toInt()
        )
    }

    private companion object {
        const val MAX_IMAGE_BYTES = 25L * 1024 * 1024
        const val MAX_TEXT_BITMAP_PIXELS = 16_000_000L
    }

    private fun createOutputFile(fileName: String): File {
        val directory = File(context.filesDir, "documents").apply { if (!exists()) mkdirs() }
        val base = fileName.trim().replace(Regex("[^A-Za-z0-9._-]+"), "_")
            .removeSuffix(".pdf").ifBlank { "Edited_Document" }
        var candidate = File(directory, "$base.pdf")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(directory, "$base($suffix).pdf")
            suffix++
        }
        return candidate
    }
}

/** Reads at most [maxBytes] from [input]; throws instead of exhausting memory on huge images. */
internal fun readBytesLimited(input: InputStream, maxBytes: Long): ByteArray {
    require(maxBytes > 0) { "Image size limit must be positive." }
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        total += read
        require(total <= maxBytes) {
            "The inserted image is larger than ${maxBytes / (1024 * 1024)} MB and cannot be exported safely."
        }
        output.write(buffer, 0, read)
    }
    return output.toByteArray()
}

/**
 * Word-wraps [text] to [maxWidth] using [measure], honouring explicit newlines
 * and hard-breaking words longer than a whole line. Blank paragraphs produce a
 * blank line so vertical spacing is preserved.
 */
internal fun wrapLatinText(text: String, maxWidth: Float, measure: (String) -> Float): List<String> {
    val lines = mutableListOf<String>()
    text.split("\n").forEach { paragraph ->
        val words = paragraph.split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) {
            lines += ""
            return@forEach
        }
        var current = ""
        fun flush() {
            if (current.isNotEmpty()) {
                lines += current
                current = ""
            }
        }
        words.forEach { word ->
            var remaining = word
            while (measure(remaining) > maxWidth && remaining.length > 1) {
                // Hard-break an over-long word at the widest fitting prefix.
                var fit = 1
                while (fit < remaining.length && measure(remaining.substring(0, fit + 1)) <= maxWidth) fit++
                flush()
                lines += remaining.substring(0, fit)
                remaining = remaining.substring(fit)
            }
            current = when {
                current.isEmpty() -> remaining
                measure("$current $remaining") <= maxWidth -> "$current $remaining"
                else -> {
                    flush()
                    remaining
                }
            }
        }
        flush()
    }
    return lines.ifEmpty { listOf("") }
}
