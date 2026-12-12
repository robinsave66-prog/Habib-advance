package com.example.feature.documentcreator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import com.example.engine.editor.localStrokesPt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

object DocumentCreatorEngine {

    /**
     * Creates a new clean PDF document with title and author notes.
     */
    suspend fun createNewPdf(
        context: Context,
        title: String,
        contentLines: List<String>
    ): File = withContext(Dispatchers.IO) {
        val docsDir = File(context.filesDir, "documents")
        if (!docsDir.exists()) docsDir.mkdirs()

        val fileName = "${title.trim().replace("\\s+".toRegex(), "_")}_${System.currentTimeMillis()}.pdf"
        val targetFile = File(docsDir, fileName)

        val doc = PdfDocument()
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create() // A4 at 72 DPI
        val page = doc.startPage(pageInfo)
        val canvas = page.canvas

        // Header
        val headerPaint = Paint().apply {
            color = Color.parseColor("#0F3B66")
            style = Paint.Style.FILL
        }
        canvas.drawRect(0f, 0f, 595f, 100f, headerPaint)

        // Title text
        val titlePaint = Paint().apply {
            color = Color.WHITE
            textSize = 22f
            isFakeBoldText = true
            isAntiAlias = true
        }
        canvas.drawText(title, 40f, 60f, titlePaint)

        // Body content
        val bodyPaint = Paint().apply {
            color = Color.parseColor("#1E293B")
            textSize = 13f
            isAntiAlias = true
        }

        var yPos = 140f
        for (line in contentLines) {
            canvas.drawText(line, 40f, yPos, bodyPaint)
            yPos += 22f
        }

        // Footer
        val footerPaint = Paint().apply {
            color = Color.parseColor("#94A3B8")
            textSize = 11f
            isAntiAlias = true
        }
        canvas.drawText("Generated with Habib Advance Editor • Page 1 of 1", 160f, 810f, footerPaint)

        doc.finishPage(page)

        FileOutputStream(targetFile).use { out ->
            doc.writeTo(out)
        }
        doc.close()

        targetFile
    }

    /**
     * Converts a selected image into an A4 PDF document.
     */
    suspend fun convertImageToPdf(
        context: Context,
        imageUri: Uri,
        documentName: String
    ): File = withContext(Dispatchers.IO) {
        val docsDir = File(context.filesDir, "documents")
        if (!docsDir.exists()) docsDir.mkdirs()

        val fileName = "${documentName.trim().replace("\\s+".toRegex(), "_")}.pdf"
        val targetFile = uniqueOutputFile(docsDir, fileName)
        val originalBitmap = decodeSampledBitmap(context, imageUri)

        val doc = PdfDocument()
        try {
            val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
            val page = doc.startPage(pageInfo)
            val canvas = page.canvas
            canvas.drawColor(Color.WHITE)

            try {
                val margin = 36f
                val availableWidth = 595f - (margin * 2)
                val availableHeight = 842f - (margin * 2)
                val scale = minOf(
                    availableWidth / originalBitmap.width,
                    availableHeight / originalBitmap.height
                )
                val scaledWidth = (originalBitmap.width * scale).toInt().coerceAtLeast(1)
                val scaledHeight = (originalBitmap.height * scale).toInt().coerceAtLeast(1)
                val scaledBitmap = Bitmap.createScaledBitmap(originalBitmap, scaledWidth, scaledHeight, true)
                try {
                    val left = margin + (availableWidth - scaledWidth) / 2
                    val top = margin + (availableHeight - scaledHeight) / 2
                    canvas.drawBitmap(scaledBitmap, left, top, null)
                } finally {
                    if (scaledBitmap !== originalBitmap) scaledBitmap.recycle()
                }
            } finally {
                originalBitmap.recycle()
            }

            doc.finishPage(page)
            FileOutputStream(targetFile).use { out -> doc.writeTo(out) }
            targetFile
        } catch (error: Exception) {
            targetFile.delete()
            throw IOException("Image-to-PDF conversion failed: ${error.localizedMessage ?: error.javaClass.simpleName}", error)
        } finally {
            doc.close()
        }
    }

    /**
     * Compiles a multi-page authoring project into a unified standard PDF document.
     * Renders all vector elements (text, images, shapes, signatures) for every page.
     */
    suspend fun compileMultiPageDocument(
        context: Context,
        pageCount: Int,
        pageWidthPt: Int,
        pageHeightPt: Int,
        elementsByPage: Map<Int, List<com.example.engine.editor.EditorElement>>,
        outputFileName: String,
        /** Page background shown in the creator preview; exported as-is (WYSIWYG). */
        pageBackgroundColor: Long = 0xFFFFFFFF
    ): File = withContext(Dispatchers.IO) {
        require(pageCount > 0) { "A PDF must contain at least one page." }
        require(pageWidthPt > 0 && pageHeightPt > 0) { "PDF page dimensions must be positive." }
        val docsDir = File(context.filesDir, "documents").apply {
            if (!exists() && !mkdirs()) throw IOException("Cannot create the documents folder.")
            if (!isDirectory) throw IOException("The documents path is not a directory.")
        }
        val requestedName = outputFileName.trim().ifBlank { "Document" }
        val safeName = if (requestedName.endsWith(".pdf", ignoreCase = true)) {
            requestedName.replace("\\s+".toRegex(), "_")
        } else {
            "${requestedName.replace("\\s+".toRegex(), "_")}.pdf"
        }
        val targetFile = uniqueOutputFile(docsDir, safeName)

        val doc = PdfDocument()
        try {
            for (p in 0 until pageCount) {
                val pageInfo = PdfDocument.PageInfo.Builder(pageWidthPt, pageHeightPt, p + 1).create()
                val page = doc.startPage(pageInfo)
                val canvas = page.canvas

                // Background: the color chosen in the creator preview.
                canvas.drawColor(pageBackgroundColor.toInt())

                val elements = elementsByPage[p].orEmpty().sortedBy { it.zIndex }
                for (elem in elements) {
                    canvas.save()
                    if (elem.rotationDegrees % 360f != 0f) {
                        canvas.rotate(elem.rotationDegrees, elem.x + elem.width / 2f, elem.y + elem.height / 2f)
                    }

                    when (elem) {
                        is com.example.engine.editor.TextElement -> {
                            // Shaped, wrapped layout (Bengali/Arabic/Latin) with
                            // bold/italic, matching the creator preview instead
                            // of one overflowing drawText line. 2pt inset
                            // matches the preview padding.
                            val inset = 2f
                            val hasBengali = elem.text.any { it.code in 0x0980..0x09FF }
                            val baseTypeface = if (hasBengali) {
                                runCatching {
                                    Typeface.createFromAsset(
                                        context.assets, "fonts/NotoSansBengali[wdth,wght].ttf"
                                    )
                                }.getOrElse { Typeface.create("sans-serif", Typeface.NORMAL) }
                            } else {
                                Typeface.create("sans-serif", Typeface.NORMAL)
                            }
                            val typefaceStyle = when {
                                elem.isBold && elem.isItalic -> Typeface.BOLD_ITALIC
                                elem.isBold -> Typeface.BOLD
                                elem.isItalic -> Typeface.ITALIC
                                else -> Typeface.NORMAL
                            }
                            val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = elem.textColor.toInt()
                                textSize = elem.fontSizePt.coerceAtLeast(1f)
                                typeface = Typeface.create(baseTypeface, typefaceStyle)
                                isUnderlineText = elem.isUnderline
                                alpha = (elem.opacity.coerceIn(0f, 1f) * 255).toInt()
                            }
                            val layoutWidth = (elem.width - inset * 2).toInt().coerceAtLeast(1)
                            val layout = StaticLayout.Builder
                                .obtain(elem.text, 0, elem.text.length, textPaint, layoutWidth)
                                .setAlignment(
                                    when (elem.textAlign.uppercase()) {
                                        "CENTER" -> Layout.Alignment.ALIGN_CENTER
                                        "RIGHT" -> Layout.Alignment.ALIGN_OPPOSITE
                                        else -> Layout.Alignment.ALIGN_NORMAL
                                    }
                                )
                                .setIncludePad(false)
                                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                                .setTextDirection(
                                    if (elem.text.any {
                                            it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F ||
                                                it.code in 0x08A0..0x08FF
                                        }
                                    ) TextDirectionHeuristics.FIRSTSTRONG_RTL
                                    else TextDirectionHeuristics.FIRSTSTRONG_LTR
                                )
                                .build()
                            if (elem.backgroundColor != null) {
                                val bgPaint = Paint().apply {
                                    color = elem.backgroundColor.toInt()
                                    style = Paint.Style.FILL
                                }
                                // Background covers the full wrapped height.
                                val bgHeight = maxOf(elem.height, layout.height + inset * 2)
                                canvas.drawRect(
                                    elem.x, elem.y, elem.x + elem.width, elem.y + bgHeight, bgPaint
                                )
                            }
                            canvas.save()
                            canvas.translate(elem.x + inset, elem.y + inset)
                            layout.draw(canvas)
                            canvas.restore()
                        }
                        is com.example.engine.editor.ImageElement -> {
                            val uri = Uri.parse(elem.imageUri)
                            val bmp = try {
                                decodeSampledBitmap(context, uri)
                            } catch (error: Exception) {
                                throw IOException("Unable to add image ${uri.lastPathSegment ?: "to PDF"}: ${error.localizedMessage ?: error.javaClass.simpleName}", error)
                            }
                            try {
                                val destRect = android.graphics.RectF(elem.x, elem.y, elem.x + elem.width, elem.y + elem.height)
                                canvas.drawBitmap(bmp, null, destRect, null)
                            } finally {
                                bmp.recycle()
                            }
                        }
                        is com.example.engine.editor.ShapeElement -> {
                            val shapePaint = Paint().apply {
                                color = elem.strokeColor.toInt()
                                strokeWidth = elem.strokeWidthPt
                                style = Paint.Style.STROKE
                                isAntiAlias = true
                                alpha = (elem.opacity.coerceIn(0f, 1f) * 255).toInt()
                            }
                            when (elem.shapeType) {
                                com.example.engine.editor.ShapeType.RECTANGLE -> {
                                    if (elem.fillColor != null) {
                                        val fillPaint = Paint().apply {
                                            color = elem.fillColor.toInt()
                                            style = Paint.Style.FILL
                                        }
                                        canvas.drawRect(elem.x, elem.y, elem.x + elem.width, elem.y + elem.height, fillPaint)
                                    }
                                    canvas.drawRect(elem.x, elem.y, elem.x + elem.width, elem.y + elem.height, shapePaint)
                                }
                                com.example.engine.editor.ShapeType.CIRCLE -> {
                                    // Circle/Oval inscribed in the box, as previewed.
                                    val oval = android.graphics.RectF(
                                        elem.x, elem.y, elem.x + elem.width, elem.y + elem.height
                                    )
                                    if (elem.fillColor != null) {
                                        val fillPaint = Paint().apply {
                                            color = elem.fillColor.toInt()
                                            style = Paint.Style.FILL
                                            isAntiAlias = true
                                        }
                                        canvas.drawOval(oval, fillPaint)
                                    }
                                    canvas.drawOval(oval, shapePaint)
                                }
                                com.example.engine.editor.ShapeType.LINE -> {
                                    canvas.drawLine(elem.x, elem.y, elem.x + elem.width, elem.y + elem.height, shapePaint)
                                }
                                com.example.engine.editor.ShapeType.ARROW -> {
                                    val midY = elem.y + elem.height / 2f
                                    val head = 10f
                                    canvas.drawLine(elem.x, midY, elem.x + elem.width, midY, shapePaint)
                                    canvas.drawLine(
                                        elem.x + elem.width - head, midY - head * 0.6f,
                                        elem.x + elem.width, midY, shapePaint
                                    )
                                    canvas.drawLine(
                                        elem.x + elem.width - head, midY + head * 0.6f,
                                        elem.x + elem.width, midY, shapePaint
                                    )
                                }
                                com.example.engine.editor.ShapeType.HIGHLIGHT_BOX -> {
                                    val hlPaint = Paint().apply {
                                        color = (elem.strokeColor and 0x55FFFFFF).toInt()
                                        style = Paint.Style.FILL
                                    }
                                    canvas.drawRect(elem.x, elem.y, elem.x + elem.width, elem.y + elem.height, hlPaint)
                                }
                            }
                        }
                        is com.example.engine.editor.SignatureElement -> {
                            val sigPaint = Paint().apply {
                                color = elem.inkColor.toInt()
                                strokeWidth = elem.inkWidthPt
                                style = Paint.Style.STROKE
                                strokeCap = Paint.Cap.ROUND
                                strokeJoin = Paint.Join.ROUND
                                isAntiAlias = true
                                alpha = (elem.opacity.coerceIn(0f, 1f) * 255).toInt()
                            }
                            // Normalized strokes scale with the element box;
                            // each pen stroke is drawn separately.
                            for (stroke in elem.localStrokesPt()) {
                                if (stroke.size == 1) {
                                    val dotPaint = Paint(sigPaint).apply { style = Paint.Style.FILL }
                                    canvas.drawCircle(
                                        elem.x + stroke.first().first,
                                        elem.y + stroke.first().second,
                                        elem.inkWidthPt.coerceAtLeast(0.5f) / 2f,
                                        dotPaint
                                    )
                                    continue
                                }
                                val path = android.graphics.Path().apply {
                                    moveTo(elem.x + stroke[0].first, elem.y + stroke[0].second)
                                    for (i in 1 until stroke.size) {
                                        lineTo(elem.x + stroke[i].first, elem.y + stroke[i].second)
                                    }
                                }
                                canvas.drawPath(path, sigPaint)
                            }
                        }
                    }
                    canvas.restore()
                }

                doc.finishPage(page)
            }

            FileOutputStream(targetFile).use { out -> doc.writeTo(out) }
            targetFile
        } catch (error: Exception) {
            targetFile.delete()
            throw IOException("PDF document export failed: ${error.localizedMessage ?: error.javaClass.simpleName}", error)
        } finally {
            doc.close()
        }
    }

    internal fun calculateInSampleSize(width: Int, height: Int, maxDimension: Int): Int {
        if (width <= 0 || height <= 0 || maxDimension <= 0) return 1
        var sampleSize = 1
        while (maxOf(width / sampleSize, height / sampleSize) > maxDimension) {
            sampleSize *= 2
        }
        return sampleSize
    }

    private fun decodeSampledBitmap(context: Context, uri: Uri, maxDimension: Int = 4096): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            ?: throw IOException("Cannot open the selected image.")
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw IOException("The selected file is not a readable image.")
        }
        val options = BitmapFactory.Options().apply {
            inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, options)
        } ?: throw IOException("The selected image could not be decoded.")
    }

    private fun uniqueOutputFile(directory: File, requestedName: String): File {
        val base = File(requestedName).name.ifBlank { "Document.pdf" }
        val stem = base.removeSuffix(".pdf").ifBlank { "Document" }
        var candidate = File(directory, "$stem.pdf")
        var suffix = 1
        while (candidate.exists()) {
            candidate = File(directory, "$stem($suffix).pdf")
            suffix++
        }
        return candidate
    }
}
