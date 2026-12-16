package com.tbtechs.folioreader.tools

import kotlin.math.min

enum class PageSize(val label: String, val width: Float, val height: Float) {
    PICTURE("Like the picture", 0f, 0f),
    A4("A4", 595f, 842f),
    LETTER("Letter", 612f, 792f),
}

enum class Margin(val label: String, val points: Float) {
    NONE("None", 0f),
    SMALL("Small", 18f),
    LARGE("Large", 36f),
}

/** How much a picture is reduced before it goes into the PDF. */
enum class Quality(val label: String, val maxSide: Int, val jpeg: Int) {
    HIGH("High", 3600, 90),
    STANDARD("Standard", 2480, 85),
    SMALL("Small", 1600, 75),
}

/** Where a picture goes on its page. [matrix] maps the unit square to page points (a b c d e f). */
class Placement(val pageWidth: Float, val pageHeight: Float, val matrix: DoubleArray)

/** The facts about a JPEG that decide whether it can go into a PDF as it is. */
class JpegInfo(val width: Int, val height: Int, val components: Int, val precision: Int, val marker: Int) {
    /** Baseline, extended sequential or progressive, 8 bits, grey or YCbCr/RGB: every PDF reader copes. */
    val embeddable: Boolean
        get() = (marker == 0xC0 || marker == 0xC1 || marker == 0xC2) && precision == 8 &&
            (components == 1 || components == 3) && width > 0 && height > 0
}

object ImageLayout {
    /** A page that matches its picture is as long as an A4 page on the long side. */
    const val PICTURE_LONG_SIDE = 842f

    /**
     * Places a picture of [width] × [height] stored pixels whose EXIF orientation is [orientation]
     * (1 to 8) on a page, upright, centred and as large as the margins allow.
     */
    fun place(width: Int, height: Int, orientation: Int, page: PageSize, margin: Margin): Placement {
        val turned = orientation in 5..8
        val w = maxOf(1, if (turned) height else width).toDouble()
        val h = maxOf(1, if (turned) width else height).toDouble()
        val pageWidth: Double
        val pageHeight: Double
        val drawWidth: Double
        val drawHeight: Double
        if (page == PageSize.PICTURE) {
            val scale = PICTURE_LONG_SIDE / maxOf(w, h)
            pageWidth = w * scale
            pageHeight = h * scale
            drawWidth = pageWidth
            drawHeight = pageHeight
        } else {
            val landscape = w > h
            pageWidth = (if (landscape) page.height else page.width).toDouble()
            pageHeight = (if (landscape) page.width else page.height).toDouble()
            val boxWidth = pageWidth - 2 * margin.points
            val boxHeight = pageHeight - 2 * margin.points
            val scale = min(boxWidth / w, boxHeight / h)
            drawWidth = w * scale
            drawHeight = h * scale
        }
        val x = (pageWidth - drawWidth) / 2
        val y = (pageHeight - drawHeight) / 2
        return Placement(pageWidth.toFloat(), pageHeight.toFloat(), matrix(orientation, x, y, drawWidth, drawHeight))
    }

    /**
     * The matrix for a picture that is stored sideways or mirrored. [w] × [h] is the upright
     * picture's rectangle with its lower left corner at [x], [y]. A PDF image is a unit square
     * whose top left pixel sits at (0, 1).
     */
    fun matrix(orientation: Int, x: Double, y: Double, w: Double, h: Double): DoubleArray = when (orientation) {
        2 -> doubleArrayOf(-w, 0.0, 0.0, h, x + w, y)
        3 -> doubleArrayOf(-w, 0.0, 0.0, -h, x + w, y + h)
        4 -> doubleArrayOf(w, 0.0, 0.0, -h, x, y + h)
        5 -> doubleArrayOf(0.0, -h, -w, 0.0, x + w, y + h)
        6 -> doubleArrayOf(0.0, -h, w, 0.0, x, y + h)
        7 -> doubleArrayOf(0.0, h, w, 0.0, x, y)
        8 -> doubleArrayOf(0.0, h, -w, 0.0, x + w, y)
        else -> doubleArrayOf(w, 0.0, 0.0, h, x, y)
    }

    /** Where the stored picture's corner (u, v), each 0 or 1 with v counted downwards, ends up on the page. */
    fun apply(matrix: DoubleArray, u: Double, v: Double): Pair<Double, Double> {
        val a = u
        val b = 1.0 - v
        return Pair(matrix[0] * a + matrix[2] * b + matrix[4], matrix[1] * a + matrix[3] * b + matrix[5])
    }
}

object Jpeg {
    /** Reads the frame header out of the first bytes of a JPEG; null if there is none. */
    fun probe(head: ByteArray, length: Int = head.size): JpegInfo? {
        val end = min(length, head.size)
        if (end < 4 || head[0] != 0xFF.toByte() || head[1] != 0xD8.toByte()) return null
        var i = 2
        while (i + 4 <= end) {
            if (head[i] != 0xFF.toByte()) {
                i++
                continue
            }
            val marker = head[i + 1].toInt() and 0xFF
            when {
                marker == 0xFF -> i++
                // Markers with no length: stuffed bytes, restarts, SOI and TEM.
                marker == 0x00 || marker == 0x01 || marker in 0xD0..0xD8 -> i += 2
                marker == 0xD9 || marker == 0xDA -> return null
                else -> {
                    val size = ((head[i + 2].toInt() and 0xFF) shl 8) or (head[i + 3].toInt() and 0xFF)
                    if (size < 2) return null
                    val isFrame = marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC
                    if (isFrame) {
                        if (i + 10 > end) return null
                        val precision = head[i + 4].toInt() and 0xFF
                        val height = ((head[i + 5].toInt() and 0xFF) shl 8) or (head[i + 6].toInt() and 0xFF)
                        val width = ((head[i + 7].toInt() and 0xFF) shl 8) or (head[i + 8].toInt() and 0xFF)
                        return JpegInfo(width, height, head[i + 9].toInt() and 0xFF, precision, marker)
                    }
                    i += 2 + size
                }
            }
        }
        return null
    }
}
