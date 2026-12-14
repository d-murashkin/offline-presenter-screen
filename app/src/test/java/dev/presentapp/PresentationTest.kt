package dev.presentapp

import org.junit.Assert.*
import org.junit.Test

class PresentationTest {
    @Test fun navigationUsesOneBasedInputWithoutWrapping() {
        assertEquals(0, pageIndexFor(1, 3))
        assertEquals(2, pageIndexFor(3, 3))
        assertNull(pageIndexFor(0, 3))
        assertNull(pageIndexFor(4, 3))
        assertNull(pageIndexFor(-1, 3))
        assertEquals(0, pageIndexFor(1, 1))
        assertNull(pageIndexFor(2, 1))
    }

    @Test fun slideGeometryFitsBothPortraitAndLandscape() {
        assertEquals(1000 to 562, fittedBitmapSize(960, 540, 1000, 1000))
        assertEquals(562 to 1000, fittedBitmapSize(540, 960, 1000, 1000))
        assertEquals(400 to 225, fittedBitmapSize(960, 540, 400, 800))
    }

    @Test fun largeSlidesRespectPixelBudget() {
        val size = fittedBitmapSize(960, 540, 8000, 8000)
        assertTrue(size.first.toLong() * size.second <= 2_000_000L)
        assertTrue(kotlin.math.abs(size.first.toDouble() / size.second - 960.0 / 540) < 0.01)
    }

    @Test fun onePixelMinimumCannotDefeatThePixelBudget() {
        assertEquals(1 to 2_000_000, fittedBitmapSize(1, Int.MAX_VALUE, Int.MAX_VALUE, Int.MAX_VALUE))
        assertEquals(2_000_000 to 1, fittedBitmapSize(Int.MAX_VALUE, 1, Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
