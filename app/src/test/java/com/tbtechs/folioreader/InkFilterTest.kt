package com.tbtechs.folioreader

import com.tbtechs.folioreader.tools.InkFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InkFilterTest {
    private fun grey(level: Int) = (0xFF shl 24) or (level shl 16) or (level shl 8) or level

    private fun alpha(pixel: Int) = pixel ushr 24

    @Test
    fun paperGoesAndInkStays() {
        val pixels = IntArray(100) { grey(if (it < 10) 20 else 235) }
        InkFilter.clearPaper(pixels)
        for (i in 0 until 10) assertEquals(255, alpha(pixels[i]))
        for (i in 10 until 100) assertEquals(0, alpha(pixels[i]))
        assertEquals("the ink keeps its colour", grey(20), pixels[0])
    }

    @Test
    fun greyPaperCountsAsPaper() {
        val pixels = IntArray(100) { grey(if (it < 10) 30 else 150 + it % 5) }
        InkFilter.clearPaper(pixels)
        assertEquals(255, alpha(pixels[0]))
        for (i in 10 until 100) assertEquals(0, alpha(pixels[i]))
    }

    @Test
    fun theEdgeOfAStrokeIsHalfSeeThrough() {
        val pixels = IntArray(100) { grey(if (it == 0) 175 else 235) }
        InkFilter.clearPaper(pixels)
        assertTrue("alpha ${alpha(pixels[0])}", alpha(pixels[0]) in 60..200)
    }

    @Test
    fun aBlankOrBlackPictureHasNoInk() {
        for (level in intArrayOf(0, 128, 255)) {
            val pixels = IntArray(50) { grey(level) }
            InkFilter.clearPaper(pixels)
            for (pixel in pixels) assertEquals(0, alpha(pixel))
        }
        InkFilter.clearPaper(IntArray(0))
    }
}
