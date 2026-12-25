package com.tbtechs.folioreader

import com.tbtechs.folioreader.tools.ImageLayout
import com.tbtechs.folioreader.tools.Jpeg
import com.tbtechs.folioreader.tools.Margin
import com.tbtechs.folioreader.tools.PageSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.floor

class ImageLayoutTest {
    private fun mirror(a: List<List<String>>) = a.map { it.reversed() }
    private fun flip(a: List<List<String>>) = a.reversed()

    /** Clockwise quarter turn. */
    private fun turn(a: List<List<String>>): List<List<String>> {
        val h = a.size
        val w = a[0].size
        return List(w) { row -> List(h) { col -> a[h - 1 - col][row] } }
    }

    /** What an EXIF orientation does to the stored picture, written from the EXIF definitions. */
    private fun upright(orientation: Int, a: List<List<String>>): List<List<String>> = when (orientation) {
        2 -> mirror(a)
        3 -> turn(turn(a))
        4 -> flip(a)
        5 -> turn(turn(turn(mirror(a))))
        6 -> turn(a)
        7 -> turn(mirror(a))
        8 -> turn(turn(turn(a)))
        else -> a
    }

    @Test
    fun everyOrientationPutsEachPixelWhereExifSaysItGoes() {
        val width = 3
        val height = 2
        val stored = List(height) { r -> List(width) { c -> "$r$c" } }
        for (orientation in 1..8) {
            val expected = upright(orientation, stored)
            val rows = expected.size
            val columns = expected[0].size
            val x = 10.0
            val y = 20.0
            val w = 30.0 * columns
            val h = 30.0 * rows
            val matrix = ImageLayout.matrix(orientation, x, y, w, h)
            for (r in 0 until height) {
                for (c in 0 until width) {
                    val (px, py) = ImageLayout.apply(matrix, (c + 0.5) / width, (r + 0.5) / height)
                    val column = floor((px - x) / w * columns).toInt()
                    val row = floor((y + h - py) / h * rows).toInt()
                    assertTrue("orientation $orientation", column in 0 until columns && row in 0 until rows)
                    assertEquals("orientation $orientation pixel $r$c", stored[r][c], expected[row][column])
                }
            }
        }
    }

    @Test
    fun aPageLikeThePictureKeepsItsShape() {
        val placement = ImageLayout.place(4000, 3000, 1, PageSize.PICTURE, Margin.NONE)
        assertEquals(842f, placement.pageWidth, 0.01f)
        assertEquals(631.5f, placement.pageHeight, 0.01f)
        assertEquals(0.0, placement.matrix[4], 0.001)
        assertEquals(0.0, placement.matrix[5], 0.001)
    }

    @Test
    fun aSidewaysPhotoGetsAPortraitPage() {
        // Stored 4000 x 3000, but the camera says to turn it a quarter: it is upright 3000 x 4000.
        val placement = ImageLayout.place(4000, 3000, 6, PageSize.A4, Margin.NONE)
        assertEquals(595f, placement.pageWidth, 0.01f)
        assertEquals(842f, placement.pageHeight, 0.01f)
        // Upright it is 3000 wide and 4000 tall, a little wider than the page, so the width decides.
        val scale = minOf(595.0 / 3000, 842.0 / 4000)
        val drawWidth = 3000 * scale
        val drawHeight = 4000 * scale
        assertEquals(drawWidth, placement.matrix[2], 0.01)
        assertEquals(-drawHeight, placement.matrix[1], 0.01)
        assertEquals((595.0 - drawWidth) / 2, placement.matrix[4], 0.01)
        assertEquals((842.0 - drawHeight) / 2 + drawHeight, placement.matrix[5], 0.01)
    }

    @Test
    fun marginsKeepThePictureInsideThePage() {
        val placement = ImageLayout.place(1000, 1000, 1, PageSize.LETTER, Margin.LARGE)
        val side = 612.0 - 72.0
        assertEquals(side, placement.matrix[0], 0.01)
        assertEquals(side, placement.matrix[3], 0.01)
        assertEquals(36.0, placement.matrix[4], 0.01)
        assertEquals((792.0 - side) / 2, placement.matrix[5], 0.01)
    }

    @Test
    fun aLandscapePictureGetsALandscapePage() {
        val placement = ImageLayout.place(2000, 1000, 1, PageSize.A4, Margin.SMALL)
        assertEquals(842f, placement.pageWidth, 0.01f)
        assertEquals(595f, placement.pageHeight, 0.01f)
    }

    private fun jpeg(marker: Int, components: Int, precision: Int = 8, width: Int = 640, height: Int = 480): ByteArray {
        val app0 = byteArrayOf(0xFF.toByte(), 0xE0.toByte(), 0, 16) + ByteArray(14)
        val frame = byteArrayOf(
            0xFF.toByte(), marker.toByte(), 0, (8 + 3 * components).toByte(), precision.toByte(),
            (height shr 8).toByte(), height.toByte(), (width shr 8).toByte(), width.toByte(), components.toByte(),
        ) + ByteArray(3 * components)
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + frame
    }

    @Test
    fun readsTheFrameHeader() {
        val info = Jpeg.probe(jpeg(0xC0, 3))
        assertNotNull(info)
        assertEquals(640, info!!.width)
        assertEquals(480, info.height)
        assertEquals(3, info.components)
        assertTrue(info.embeddable)
        assertTrue(Jpeg.probe(jpeg(0xC2, 3))!!.embeddable)
        assertTrue(Jpeg.probe(jpeg(0xC0, 1))!!.embeddable)
    }

    @Test
    fun refusesJpegsThatNeedConverting() {
        assertFalse(Jpeg.probe(jpeg(0xC0, 4))!!.embeddable)
        assertFalse(Jpeg.probe(jpeg(0xC0, 3, precision = 12))!!.embeddable)
        assertFalse(Jpeg.probe(jpeg(0xC3, 3))!!.embeddable)
        assertFalse(Jpeg.probe(jpeg(0xC9, 3))!!.embeddable)
    }

    @Test
    fun ignoresDamagedOrForeignBytes() {
        assertNull(Jpeg.probe(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0, 0, 0, 0)))
        assertNull(Jpeg.probe(byteArrayOf(0xFF.toByte(), 0xD8.toByte())))
        val whole = jpeg(0xC0, 3)
        assertNull(Jpeg.probe(whole, 14))
        // A tables segment before the frame must be skipped, not mistaken for it.
        val tables = byteArrayOf(0xFF.toByte(), 0xC4.toByte(), 0, 6, 0, 0, 0, 0)
        val withTables = whole.copyOfRange(0, 2) + tables + whole.copyOfRange(2, whole.size)
        assertEquals(640, Jpeg.probe(withTables)!!.width)
    }
}
