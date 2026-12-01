package com.example.engine.pdfbox

import org.junit.Assert.assertEquals
import org.junit.Test

class PdfCraftFontNameTest {

    @Test
    fun missingFontNameDoesNotAbortTextEditing() {
        assertEquals("", safePdfFontName { null })
    }

    @Test
    fun unreadableFontNameDoesNotAbortTextEditing() {
        assertEquals("", safePdfFontName { error("font dictionary has no readable BaseFont name") })
    }

    @Test
    fun preservesAvailableFontName() {
        assertEquals("Helvetica-Bold", safePdfFontName { "Helvetica-Bold" })
    }
}
