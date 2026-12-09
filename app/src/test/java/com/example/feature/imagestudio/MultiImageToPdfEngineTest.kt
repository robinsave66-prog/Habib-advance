package com.example.feature.imagestudio

import org.junit.Assert.assertEquals
import org.junit.Test

class MultiImageToPdfEngineTest {

    @Test
    fun largeCameraImageIsDownsampledToConfiguredMaximumDimension() {
        assertEquals(2, MultiImageToPdfEngine.calculateInSampleSize(4000, 3000, 2105))
        assertEquals(4, MultiImageToPdfEngine.calculateInSampleSize(8000, 6000, 2105))
    }

    @Test
    fun smallerImageIsNotUpsampledOrDownsampled() {
        assertEquals(1, MultiImageToPdfEngine.calculateInSampleSize(1600, 1200, 2105))
    }

    @Test
    fun invalidDimensionsUseSafeDefaultSampleSize() {
        assertEquals(1, MultiImageToPdfEngine.calculateInSampleSize(0, 3000, 2105))
        assertEquals(1, MultiImageToPdfEngine.calculateInSampleSize(3000, 3000, 0))
    }
}
