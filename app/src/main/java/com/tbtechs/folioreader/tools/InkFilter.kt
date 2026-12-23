package com.tbtechs.folioreader.tools

/** Tells ink from paper in a photo of a signature. Pixels are 0xAARRGGBB. */
object InkFilter {
    private fun light(pixel: Int): Int =
        ((pixel shr 16 and 0xFF) * 299 + (pixel shr 8 and 0xFF) * 587 + (pixel and 0xFF) * 114) / 1000

    /**
     * Makes the paper of [pixels] see-through. How light the paper is comes from the photo itself, so a
     * grey or shaded sheet works too.
     */
    fun clearPaper(pixels: IntArray) {
        if (pixels.isEmpty()) return
        val counts = IntArray(256)
        for (pixel in pixels) counts[light(pixel)]++
        // Most of the picture is paper: the level that four pixels in five are darker than or equal to.
        var paper = 0
        var seen = 0
        while (paper < 255) {
            seen += counts[paper]
            if (seen >= pixels.size * 4L / 5) break
            paper++
        }
        val clear = paper - 30
        val solid = paper - 90
        for (i in pixels.indices) {
            val level = light(pixels[i])
            val alpha = when {
                level >= clear -> 0
                level <= solid -> 255
                else -> (clear - level) * 255 / (clear - solid)
            }
            pixels[i] = (alpha shl 24) or (pixels[i] and 0xFFFFFF)
        }
    }
}
