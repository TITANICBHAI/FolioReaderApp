package com.tbtechs.folioreader.tools

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import kotlin.math.roundToInt

/** The arithmetic of changing pictures, kept apart from Android so that it can be tested by itself. */
object PictureSizing {
    /** A part of a picture, in its pixels. */
    data class Part(val left: Int, val top: Int, val width: Int, val height: Int)

    /**
     * The size a [width] by [height] picture is brought to when [wantedWidth] by [wantedHeight] is asked for.
     * A side left as 0 follows from the other one.
     */
    fun size(width: Int, height: Int, wantedWidth: Int, wantedHeight: Int): Pair<Int, Int> = when {
        wantedWidth > 0 && wantedHeight > 0 -> wantedWidth to wantedHeight
        wantedWidth > 0 -> wantedWidth to (height.toDouble() * wantedWidth / width).roundToInt().coerceAtLeast(1)
        wantedHeight > 0 -> (width.toDouble() * wantedHeight / height).roundToInt().coerceAtLeast(1) to wantedHeight
        else -> width to height
    }

    /** The largest part from the middle of a picture that has the shape of [toWidth] by [toHeight]. */
    fun middle(width: Int, height: Int, toWidth: Int, toHeight: Int): Part {
        val wide = width.toLong() * toHeight
        val tall = height.toLong() * toWidth
        return if (wide > tall) {
            val kept = (tall / toHeight).toInt().coerceIn(1, width)
            Part((width - kept) / 2, 0, kept, height)
        } else {
            val kept = (wide / toWidth).toInt().coerceIn(1, height)
            Part(0, (height - kept) / 2, width, kept)
        }
    }

    /**
     * The best quality between [lowest] and [highest] at which [encode] gives at most [most] bytes, or null
     * when even [lowest] is too big.
     */
    fun bestWithin(most: Int, lowest: Int, highest: Int, encode: (quality: Int) -> ByteArray): ByteArray? {
        val top = encode(highest)
        if (top.size <= most) return top
        var low = lowest
        var high = highest - 1
        var best: ByteArray? = null
        while (low <= high) {
            val middle = (low + high) / 2
            val data = encode(middle)
            if (data.size <= most) {
                best = data
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return best
    }

    /** Up to [most] of the numbers 0 until [count], evenly spread, to try before doing all of them. */
    fun sample(count: Int, most: Int): IntArray {
        val take = minOf(count, most)
        return IntArray(take) { (it.toLong() * count / take).toInt() }
    }

    /**
     * [count] settings run from the gentlest to the harshest. Returns the first whose [predict]ed size is at
     * most [target], or the last one when none is.
     */
    fun gentlestWithin(count: Int, target: Long, predict: (Int) -> Long): Int {
        var low = 0
        var high = count - 1
        while (low < high) {
            val middle = (low + high) / 2
            if (predict(middle) <= target) high = middle else low = middle + 1
        }
        return low
    }

    /**
     * A JPEG grown to at least [atLeast] bytes with comments, which every program skips; it looks the same.
     * Returns it unchanged when it is already large enough or isn't a JPEG.
     */
    fun padJpeg(data: ByteArray, atLeast: Int): ByteArray {
        if (data.size >= atLeast || data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte()) return data
        // Comments go after the headers that have to stay at the front.
        var at = 2
        while (at + 4 <= data.size && data[at] == 0xFF.toByte() && (data[at + 1].toInt() and 0xF0) == 0xE0) {
            at += 2 + ((data[at + 2].toInt() and 0xFF) shl 8 or (data[at + 3].toInt() and 0xFF))
        }
        if (at > data.size) return data
        val out = ByteArrayOutputStream(atLeast + 8)
        out.write(data, 0, at)
        var missing = atLeast - data.size
        while (missing > 0) {
            val filling = (missing - 4).coerceIn(0, 65533)
            out.write(0xFF)
            out.write(0xFE)
            out.write((filling + 2) shr 8)
            out.write((filling + 2) and 0xFF)
            out.write(ByteArray(filling) { ' '.code.toByte() })
            missing -= filling + 4
        }
        out.write(data, at, data.size - at)
        return out.toByteArray()
    }

    /** The same for a PNG, with a block that readers are told to skip. */
    fun padPng(data: ByteArray, atLeast: Int): ByteArray {
        // The last 12 bytes of a PNG mark its end.
        if (data.size >= atLeast || data.size < 20 || data[1] != 'P'.code.toByte()) return data
        val filling = (atLeast - data.size - 12).coerceAtLeast(0)
        val block = "paDd".toByteArray(Charsets.US_ASCII) + ByteArray(filling)
        val check = CRC32().apply { update(block) }.value
        val out = ByteArrayOutputStream(atLeast + 12)
        out.write(data, 0, data.size - 12)
        for (shift in 24 downTo 0 step 8) out.write(filling ushr shift)
        out.write(block)
        for (shift in 24 downTo 0 step 8) out.write((check ushr shift).toInt())
        out.write(data, data.size - 12, 12)
        return out.toByteArray()
    }
}
