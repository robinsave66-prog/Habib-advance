package com.example.engine.editor

import java.util.UUID

/** One persistent PDF text-markup highlight; bounds use the editor's top-left page-point coordinates. */
data class PdfHighlightRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    init {
        require(left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite())
        require(right > left && bottom > top)
    }
}

data class PdfTextHighlight(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val bounds: List<PdfHighlightRect>,
    val color: Long,
    val opacity: Float = 0.38f
) {
    init {
        require(pageIndex >= 0)
        require(bounds.isNotEmpty())
        require(opacity in 0f..1f)
    }
}
