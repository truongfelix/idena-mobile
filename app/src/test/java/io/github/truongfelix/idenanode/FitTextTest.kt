package io.github.truongfelix.idenanode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FitTextTest {
    @Test
    fun aLineThatFitsKeepsItsSize() {
        assertEquals(1f, fitScale(80, 80))
        assertEquals(1f, fitScale(0, 0))
    }

    @Test
    fun aLineTooWideShrinksToFitDownToHalf() {
        val scale = fitScale(168, 160)
        assertTrue(scale < 1f && 168 * scale <= 160)
        assertEquals(0.5f, fitScale(1000, 100))
        assertEquals(0.5f, fitScale(100, 0))
    }
}
