package com.example.engine.editor

import java.util.Base64

/**
 * Line codec for [EditorElement]s, shared by the document-creator draft
 * and the PDF-editor draft. Tab-separated; free-text fields are Base64url
 * so arbitrary user text round-trips exactly. Pure JVM, unit-testable.
 */
object EditorElementCodec {

    const val MAX_SIGNATURE_POINTS = 100_000

    fun serializeElement(page: Int, element: EditorElement): String {
        val f = mutableListOf<String>()
        f += "E"
        f += when (element) {
            is TextElement -> "TEXT"
            is ImageElement -> "IMAGE"
            is ShapeElement -> "SHAPE"
            is SignatureElement -> "SIGNATURE"
        }
        // Common fields. The map key (page) wins over element.pageIndex so
        // a draft always restores elements onto the page they were shown on.
        f += enc(element.id)
        f += page.toString()
        f += element.x.toString()
        f += element.y.toString()
        f += element.width.toString()
        f += element.height.toString()
        f += element.rotationDegrees.toString()
        f += element.zIndex.toString()
        f += bool(element.isLocked)
        f += element.opacity.toString()
        when (element) {
            is TextElement -> {
                f += enc(element.text)
                f += element.fontSizePt.toString()
                f += enc(element.fontName)
                f += bool(element.isBold)
                f += bool(element.isItalic)
                f += bool(element.isUnderline)
                f += element.textColor.toString()
                f += element.backgroundColor?.toString() ?: ""
                f += enc(element.textAlign)
            }
            is ImageElement -> {
                f += enc(element.imageUri)
                f += bool(element.maintainAspectRatio)
            }
            is ShapeElement -> {
                f += element.shapeType.name
                f += element.strokeColor.toString()
                f += element.fillColor?.toString() ?: ""
                f += element.strokeWidthPt.toString()
            }
            is SignatureElement -> {
                f += element.inkColor.toString()
                f += element.inkWidthPt.toString()
                val points = element.pathPoints.take(MAX_SIGNATURE_POINTS)
                f += points.size.toString()
                for ((px, py) in points) {
                    f += px.toString()
                    f += py.toString()
                }
                // Persist stroke boundaries and normalized coordinates so a
                // restored signature keeps pen lifts and resize behavior.
                f += bool(element.pathPointsNormalized)
                val strokeStarts = element.strokeStartIndices.filter { it in points.indices }.distinct().sorted()
                f += strokeStarts.size.toString()
                strokeStarts.forEach { f += it.toString() }
            }
        }
        return f.joinToString("\t")
    }

    fun deserializeElement(line: String): EditorElement? = runCatching {
        val f = line.split('\t')
        require(f.size >= 12 && f[0] == "E")
        val type = f[1]
        val id = dec(f[2])
        val pageIndex = f[3].toInt()
        val x = f[4].toFloat()
        val y = f[5].toFloat()
        val width = f[6].toFloat()
        val height = f[7].toFloat()
        val rotation = f[8].toFloat()
        val zIndex = f[9].toInt()
        val locked = parseBool(f[10])
        val opacity = f[11].toFloat()
        require(pageIndex >= 0)
        require(listOf(x, y, width, height, rotation, opacity).all { it.isFinite() })
        require(width >= 0f && height >= 0f && opacity in 0f..1f)
        when (type) {
            "TEXT" -> {
                require(f.size == 21)
                val fontSize = f[13].toFloat()
                require(fontSize.isFinite() && fontSize > 0f)
                TextElement(
                    id = id, pageIndex = pageIndex, x = x, y = y,
                    width = width, height = height, rotationDegrees = rotation,
                    zIndex = zIndex, isLocked = locked, opacity = opacity,
                    text = dec(f[12]),
                    fontSizePt = fontSize,
                    fontName = dec(f[14]),
                    isBold = parseBool(f[15]),
                    isItalic = parseBool(f[16]),
                    isUnderline = parseBool(f[17]),
                    textColor = f[18].toLong(),
                    backgroundColor = f[19].takeIf { it.isNotEmpty() }?.toLong(),
                    textAlign = dec(f[20])
                )
            }
            "IMAGE" -> {
                require(f.size == 14)
                ImageElement(
                    id = id, pageIndex = pageIndex, x = x, y = y,
                    width = width, height = height, rotationDegrees = rotation,
                    zIndex = zIndex, isLocked = locked, opacity = opacity,
                    imageUri = dec(f[12]),
                    maintainAspectRatio = parseBool(f[13])
                )
            }
            "SHAPE" -> {
                require(f.size == 16)
                val strokeWidth = f[15].toFloat()
                require(strokeWidth.isFinite() && strokeWidth >= 0f)
                ShapeElement(
                    id = id, pageIndex = pageIndex, x = x, y = y,
                    width = width, height = height, rotationDegrees = rotation,
                    zIndex = zIndex, isLocked = locked, opacity = opacity,
                    shapeType = enumOrDefault(f[12], ShapeType.RECTANGLE),
                    strokeColor = f[13].toLong(),
                    fillColor = f[14].takeIf { it.isNotEmpty() }?.toLong(),
                    strokeWidthPt = strokeWidth
                )
            }
            "SIGNATURE" -> {
                require(f.size >= 15)
                val pointCount = f[14].toInt().also {
                    require(it in 0..MAX_SIGNATURE_POINTS)
                }
                val pointsEnd = 15 + pointCount * 2
                require(f.size == pointsEnd || f.size >= pointsEnd + 2)
                val points = ArrayList<Pair<Float, Float>>(pointCount)
                for (i in 0 until pointCount) {
                    val px = f[15 + i * 2].toFloat()
                    val py = f[16 + i * 2].toFloat()
                    require(px.isFinite() && py.isFinite())
                    points += px to py
                }
                val inkWidth = f[13].toFloat()
                require(inkWidth.isFinite() && inkWidth > 0f)
                // Old records end immediately after the points and retain the
                // original defaults. New records append normalized + breaks.
                val normalized = if (f.size == pointsEnd) false else parseBool(f[pointsEnd])
                val strokeStarts = if (f.size == pointsEnd) emptyList() else {
                    val count = f[pointsEnd + 1].toInt()
                    require(count in 0..pointCount)
                    require(f.size == pointsEnd + 2 + count)
                    (0 until count).map { f[pointsEnd + 2 + it].toInt() }.also { starts ->
                        require(starts.all { it in points.indices })
                        require(starts == starts.distinct().sorted())
                    }
                }
                SignatureElement(
                    id = id, pageIndex = pageIndex, x = x, y = y,
                    width = width, height = height, rotationDegrees = rotation,
                    zIndex = zIndex, isLocked = locked, opacity = opacity,
                    pathPoints = points,
                    pathPointsNormalized = normalized,
                    strokeStartIndices = strokeStarts,
                    inkColor = f[12].toLong(),
                    inkWidthPt = inkWidth
                )
            }
            else -> null
        }
    }.getOrNull()

    private fun parseBool(value: String): Boolean = when (value) {
        "1" -> true
        "0" -> false
        else -> throw IllegalArgumentException("Invalid boolean field")
    }

    private fun bool(value: Boolean): String = if (value) "1" else "0"

    private fun enc(value: String): String =
        Base64.getUrlEncoder().withoutPadding()
            .encodeToString(value.toByteArray(Charsets.UTF_8))

    private fun dec(value: String): String =
        String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)

    private inline fun <reified T : Enum<T>> enumOrDefault(name: String, default: T): T =
        runCatching { enumValueOf<T>(name) }.getOrDefault(default)
}
