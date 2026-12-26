package com.tbtechs.folioreader

import com.tbtechs.folioreader.tools.PictureFormats
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Writes pictures in each format to build/picture-test. CI then opens them with another program (see
 * .github/scripts/check-pictures.py, which draws the same patterns) and compares every pixel.
 */
class PictureFormatsTest {
    private val folder = File("build/picture-test").apply { mkdirs() }

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    /** Blocks of a few flat colours: 37 by 23, so that rows need padding and nothing lines up by luck. */
    private fun flat(x: Int, y: Int): Int {
        val colours = intArrayOf(0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFFCC2200.toInt(), 0xFF0066DD.toInt(), 0xFF22AA44.toInt())
        return colours[(x / 5 + y / 3) % colours.size]
    }

    /** Far more than 256 colours. */
    private fun smooth(x: Int, y: Int) = argb(255, x % 256, y % 256, (x + y) / 3 % 256)

    /** Noise, which fills the packing tables several times over. */
    private fun noise(x: Int, y: Int) = argb(255, (x * 7919 + y * 104729) % 251, (x * 31 + y * 17) % 256, (x xor y) and 255)

    /** See-through on the left third. */
    private fun holed(x: Int, y: Int) = if (x < 12) 0 else flat(x, y)

    private fun pixels(width: Int, height: Int, at: (Int, Int) -> Int) = IntArray(width * height) { at(it % width, it / width) }

    private fun write(name: String, data: ByteArray) {
        File(folder, name).writeBytes(data)
        assertTrue(data.size > 20)
    }

    @Test
    fun everyFormatIsWritten() {
        val flat = pixels(37, 23, ::flat)
        val smooth = pixels(300, 280, ::smooth)
        val noise = pixels(211, 197, ::noise)
        val holed = pixels(37, 23, ::holed)

        write("flat.bmp", PictureFormats.bmp(flat, 37, 23))
        write("smooth.bmp", PictureFormats.bmp(smooth, 300, 280))
        write("flat.tif", PictureFormats.tiff(flat, 37, 23))
        write("smooth.tif", PictureFormats.tiff(smooth, 300, 280))
        write("holed.tif", PictureFormats.tiff(holed, 37, 23))
        write("flat.gif", PictureFormats.gif(flat, 37, 23))
        write("smooth.gif", PictureFormats.gif(smooth, 300, 280))
        write("noise.gif", PictureFormats.gif(noise, 211, 197))
        write("holed.gif", PictureFormats.gif(holed, 37, 23))
        write("dot.gif", PictureFormats.gif(intArrayOf(argb(255, 9, 8, 7)), 1, 1))
    }
}
