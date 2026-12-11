package com.example.feature.documentcreator

import org.junit.Assert.assertEquals
import org.junit.Test

class DocumentCreatorEngineTest {

    @Test
    fun largeCameraImagesAreDownsampledBeforeBitmapDecode() {
        assertEquals(2, DocumentCreatorEngine.calculateInSampleSize(4000, 3000, 2105))
        assertEquals(4, DocumentCreatorEngine.calculateInSampleSize(8000, 6000, 2105))
    }

    @Test
    fun imagesWithinDecodeLimitAreNotDownsampled() {
        assertEquals(1, DocumentCreatorEngine.calculateInSampleSize(1600, 1200, 4096))
        assertEquals(1, DocumentCreatorEngine.calculateInSampleSize(4096, 2160, 4096))
    }

    @Test
    fun invalidImageDimensionsUseSafeDefaultSampleSize() {
        assertEquals(1, DocumentCreatorEngine.calculateInSampleSize(0, 3000, 4096))
        assertEquals(1, DocumentCreatorEngine.calculateInSampleSize(3000, 0, 4096))
        assertEquals(1, DocumentCreatorEngine.calculateInSampleSize(3000, 3000, 0))
    }
}
