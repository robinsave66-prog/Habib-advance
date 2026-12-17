package com.example.engine.editor

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import java.util.UUID

/**
 * Model objects for Future Phase 2 Advanced PDF Editor.
 * All coordinates are defined in PDF Page Points (72 DPI) rather than display pixels.
 */
sealed class EditorElement(
    open val id: String = UUID.randomUUID().toString(),
    open val pageIndex: Int,
    open val x: Float, // PDF points from left
    open val y: Float, // PDF points from top
    open val width: Float,
    open val height: Float,
    open val rotationDegrees: Float = 0f,
    open val zIndex: Int = 0,
    open val isLocked: Boolean = false,
    open val opacity: Float = 1.0f
) {
    abstract fun copyWithPosition(x: Float, y: Float): EditorElement
    abstract fun copyWithSize(width: Float, height: Float): EditorElement
    abstract fun copyWithRotation(rotationDegrees: Float): EditorElement
}

data class TextElement(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    override val x: Float,
    override val y: Float,
    override val width: Float,
    override val height: Float,
    override val rotationDegrees: Float = 0f,
    override val zIndex: Int = 0,
    override val isLocked: Boolean = false,
    override val opacity: Float = 1.0f,
    val text: String,
    val fontSizePt: Float = 14f,
    val fontName: String = "Helvetica",
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val textColor: Long = 0xFF000000,
    val backgroundColor: Long? = null,
    val textAlign: String = "LEFT"
) : EditorElement(id, pageIndex, x, y, width, height, rotationDegrees, zIndex, isLocked, opacity) {
    override fun copyWithPosition(x: Float, y: Float) = copy(x = x, y = y)
    override fun copyWithSize(width: Float, height: Float) = copy(width = width, height = height)
    override fun copyWithRotation(rotationDegrees: Float) = copy(rotationDegrees = rotationDegrees)
}

data class ImageElement(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    override val x: Float,
    override val y: Float,
    override val width: Float,
    override val height: Float,
    override val rotationDegrees: Float = 0f,
    override val zIndex: Int = 0,
    override val isLocked: Boolean = false,
    override val opacity: Float = 1.0f,
    val imageUri: String,
    val maintainAspectRatio: Boolean = true
) : EditorElement(id, pageIndex, x, y, width, height, rotationDegrees, zIndex, isLocked, opacity) {
    override fun copyWithPosition(x: Float, y: Float) = copy(x = x, y = y)
    override fun copyWithSize(width: Float, height: Float) = copy(width = width, height = height)
    override fun copyWithRotation(rotationDegrees: Float) = copy(rotationDegrees = rotationDegrees)
}

enum class ShapeType { RECTANGLE, CIRCLE, LINE, ARROW, HIGHLIGHT_BOX }

data class ShapeElement(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    override val x: Float,
    override val y: Float,
    override val width: Float,
    override val height: Float,
    override val rotationDegrees: Float = 0f,
    override val zIndex: Int = 0,
    override val isLocked: Boolean = false,
    override val opacity: Float = 1.0f,
    val shapeType: ShapeType,
    val strokeColor: Long = 0xFF000000,
    val fillColor: Long? = null,
    val strokeWidthPt: Float = 2f
) : EditorElement(id, pageIndex, x, y, width, height, rotationDegrees, zIndex, isLocked, opacity) {
    override fun copyWithPosition(x: Float, y: Float) = copy(x = x, y = y)
    override fun copyWithSize(width: Float, height: Float) = copy(width = width, height = height)
    override fun copyWithRotation(rotationDegrees: Float) = copy(rotationDegrees = rotationDegrees)
}

data class SignatureElement(
    override val id: String = UUID.randomUUID().toString(),
    override val pageIndex: Int,
    override val x: Float,
    override val y: Float,
    override val width: Float,
    override val height: Float,
    override val rotationDegrees: Float = 0f,
    override val zIndex: Int = 0,
    override val isLocked: Boolean = false,
    override val opacity: Float = 1.0f,
    val pathPoints: List<Pair<Float, Float>>,
    /**
     * True when [pathPoints] are normalized 0..1 fractions of this element's
     * width/height, so resizing the element scales the strokes with it
     * (WYSIWYG). False is the legacy form: points are PDF-point offsets from
     * the element's top-left corner and do not scale on resize.
     */
    val pathPointsNormalized: Boolean = false,
    /**
     * Indices into [pathPoints] where a new pen stroke begins (pen lifted).
     * Empty means one continuous stroke. Without this, multi-stroke
     * signatures were flattened into one polyline with spurious connecting
     * lines between strokes.
     */
    val strokeStartIndices: List<Int> = emptyList(),
    val inkColor: Long = 0xFF0F3B66,
    val inkWidthPt: Float = 2.5f
) : EditorElement(id, pageIndex, x, y, width, height, rotationDegrees, zIndex, isLocked, opacity) {
    override fun copyWithPosition(x: Float, y: Float) = copy(x = x, y = y)
    override fun copyWithSize(width: Float, height: Float) = copy(width = width, height = height)
    override fun copyWithRotation(rotationDegrees: Float) = copy(rotationDegrees = rotationDegrees)
}

data class EditorState(
    val currentPageIndex: Int = 0,
    val elements: List<EditorElement> = emptyList(),
    val selectedElementIds: Set<String> = emptySet(),
    val undoStack: List<List<EditorElement>> = emptyList(),
    val redoStack: List<List<EditorElement>> = emptyList(),
    val clipboard: List<EditorElement> = emptyList(),
    val zoomLevel: Float = 1.0f
)

interface IPdfEditorEngine {
    fun addElement(element: EditorElement)
    fun removeElement(elementId: String)
    fun updateElement(element: EditorElement)
    fun selectElement(elementId: String, addToSelection: Boolean = false)
    fun clearSelection()
    fun moveSelected(deltaXPt: Float, deltaYPt: Float)
    fun undo(): Boolean
    fun redo(): Boolean
    fun copy()
    fun paste()
    fun bringToFront(elementId: String)
    fun sendToBack(elementId: String)
    suspend fun savePdfWithEdits(outputPath: String): Boolean
}


/** One signature point mapped into element-local PDF points (top-left origin). */
fun SignatureElement.localPointPt(point: Pair<Float, Float>): Pair<Float, Float> =
    if (pathPointsNormalized) {
        (point.first.coerceIn(0f, 1f) * width) to (point.second.coerceIn(0f, 1f) * height)
    } else {
        point
    }

/** Signature strokes split at pen lifts, each point in element-local PDF points. */
fun SignatureElement.localStrokesPt(): List<List<Pair<Float, Float>>> {
    if (pathPoints.isEmpty()) return emptyList()
    val starts = (listOf(0) + strokeStartIndices)
        .filter { it in pathPoints.indices }
        .distinct()
        .sorted()
    return starts.mapIndexed { index, start ->
        val end = starts.getOrNull(index + 1) ?: pathPoints.size
        pathPoints.subList(start, end).map { localPointPt(it) }
    }.filter { it.isNotEmpty() }
}

/**
 * Normalizes raw capture points (pad pixels, or page points) into 0..1
 * fractions of their own bounding box, preserving stroke breaks. Returns the
 * flattened normalized points, the stroke start indices, and the raw bounds
 * size so callers can size the element with the captured aspect ratio.
 */
fun normalizeSignatureStrokes(
    strokes: List<List<Pair<Float, Float>>>
): Triple<List<Pair<Float, Float>>, List<Int>, Pair<Float, Float>> {
    val usable = strokes.filter { it.isNotEmpty() }
    if (usable.isEmpty()) return Triple(emptyList(), emptyList(), 0f to 0f)
    val all = usable.flatten()
    val minX = all.minOf { it.first }
    val minY = all.minOf { it.second }
    val rawW = (all.maxOf { it.first } - minX).coerceAtLeast(1f)
    val rawH = (all.maxOf { it.second } - minY).coerceAtLeast(1f)
    val points = mutableListOf<Pair<Float, Float>>()
    val starts = mutableListOf<Int>()
    for (stroke in usable) {
        starts += points.size
        stroke.forEach { point ->
            points += ((point.first - minX) / rawW).coerceIn(0f, 1f) to
                ((point.second - minY) / rawH).coerceIn(0f, 1f)
        }
    }
    return Triple(points, starts, rawW to rawH)
}

/**
 * Conservative wrapped-height estimate (PDF points) for [text] laid out in a
 * box [widthPt] wide at [fontSizePt]. Used to size replacement/overlay text
 * boxes so reflowed paragraph text is not clipped to the original line
 * height. Average glyph advance is script-dependent: Bengali/Arabic clusters
 * are wider per code point than Latin, so they get a larger factor. This is
 * an estimate for box sizing only; actual shaping/wrapping is done by
 * Android's StaticLayout (complex scripts) or the PDF font metrics (Latin)
 * at export time, and export expands beyond the box rather than clipping.
 */
fun estimateWrappedTextHeightPt(text: String, widthPt: Float, fontSizePt: Float): Float {
    val size = fontSizePt.coerceAtLeast(1f)
    val usableWidth = (widthPt - 4f).coerceAtLeast(size)
    val lineHeight = size * 1.3f
    if (text.isEmpty()) return lineHeight
    var lines = 0
    for (paragraph in text.split("\n")) {
        if (paragraph.isBlank()) {
            lines += 1
            continue
        }
        var lineWidth = 0f
        var paragraphLines = 1
        for (word in paragraph.split(Regex("\\s+")).filter { it.isNotEmpty() }) {
            val wordWidth = word.sumOf { ch ->
                val factor = when (ch.code) {
                    in 0x0980..0x09FF -> 0.62 // Bengali
                    in 0x0600..0x06FF, in 0x0750..0x077F, in 0x08A0..0x08FF -> 0.58 // Arabic
                    else -> 0.52 // Latin and others
                }
                (factor * size).toDouble()
            }.toFloat()
            val spaceWidth = size * 0.28f
            when {
                lineWidth == 0f -> {
                    // A single word wider than the box hard-wraps.
                    if (wordWidth > usableWidth) {
                        val extra = (wordWidth / usableWidth).toInt()
                        paragraphLines += extra
                        lineWidth = wordWidth - extra * usableWidth
                    } else {
                        lineWidth = wordWidth
                    }
                }
                lineWidth + spaceWidth + wordWidth <= usableWidth ->
                    lineWidth += spaceWidth + wordWidth
                else -> {
                    paragraphLines += 1
                    lineWidth = wordWidth.coerceAtMost(usableWidth)
                }
            }
        }
        lines += paragraphLines
    }
    return lines.coerceAtLeast(1) * lineHeight
}

/**
 * The minimal changed span between an original paragraph and its edited
 * version, at word granularity. [oldSpanWordStart]/[oldSpanWordCount] locate
 * the span within the original paragraph's words so callers can pass precise
 * selection bounds to the edit engine.
 */
data class ParagraphSpanEdit(
    val oldSpan: String,
    val newSpan: String,
    val oldSpanWordStart: Int,
    val oldSpanWordCount: Int
)

/**
 * Computes the minimal word-level edit turning [oldText] into [newText], or
 * null when they are identical (ignoring whitespace runs).
 *
 * Paragraph editing must not ask the PDF engine to match the whole edited
 * paragraph against the source: extracted paragraph text rarely matches the
 * PDF's internal paragraph text character-for-character (spacing, hyphenation,
 * ligatures), so whole-paragraph matching fails often. Sending only the
 * changed span lets the engine splice it into the original paragraph runs —
 * preserving the formatting of everything unchanged — and reflow the
 * paragraph around it. Pure insertions/deletions are anchored on a
 * neighbouring unchanged word so neither span is empty (an empty old span
 * cannot be located; an empty new span would take the no-reflow delete path
 * and leave a gap). Deleting the entire paragraph returns the whole text
 * with an empty new span, which is the intentional delete operation.
 */
fun minimalParagraphEdit(oldText: String, newText: String): ParagraphSpanEdit? {
    val oldWords = oldText.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val newWords = newText.split(Regex("\\s+")).filter { it.isNotEmpty() }
    if (oldWords == newWords) return null
    if (newWords.isEmpty()) {
        return ParagraphSpanEdit(oldWords.joinToString(" "), "", 0, oldWords.size)
    }
    if (oldWords.isEmpty()) {
        return ParagraphSpanEdit("", newWords.joinToString(" "), 0, 0)
    }
    var prefix = 0
    while (prefix < minOf(oldWords.size, newWords.size) &&
        oldWords[prefix] == newWords[prefix]
    ) prefix++
    var suffix = 0
    while (suffix < minOf(oldWords.size, newWords.size) - prefix &&
        oldWords[oldWords.size - 1 - suffix] == newWords[newWords.size - 1 - suffix]
    ) suffix++

    var oldStart = prefix
    var oldEnd = oldWords.size - suffix // exclusive
    var newStart = prefix
    var newEnd = newWords.size - suffix // exclusive

    if (oldStart == oldEnd || newStart == newEnd) {
        // Anchor on a neighbouring unchanged word.
        when {
            prefix > 0 -> {
                oldStart--; newStart--
            }
            suffix > 0 -> {
                oldEnd++; newEnd++
            }
        }
    }
    return ParagraphSpanEdit(
        oldSpan = oldWords.subList(oldStart, oldEnd).joinToString(" "),
        newSpan = newWords.subList(newStart, newEnd).joinToString(" "),
        oldSpanWordStart = oldStart,
        oldSpanWordCount = oldEnd - oldStart
    )
}
