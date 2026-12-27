package com.tbtechs.folioreader.tools

import java.io.ByteArrayOutputStream
import java.util.zip.Deflater

/**
 * Writers for the picture formats Android can't write by itself. Pixels are ARGB, row by row from the top,
 * with colours not multiplied by their transparency, as [android.graphics.Bitmap.getPixels] gives them.
 */
object PictureFormats {
    private class Little(size: Int = 1024) : ByteArrayOutputStream(size) {
        fun u16(value: Int) {
            write(value)
            write(value ushr 8)
        }

        fun u32(value: Int) {
            u16(value)
            u16(value ushr 16)
        }
    }

    /** A 24-bit BMP. It has no transparency: whatever should show through must be painted on beforehand. */
    fun bmp(pixels: IntArray, width: Int, height: Int): ByteArray {
        require(pixels.size >= width * height)
        val row = (width * 3 + 3) and 3.inv()
        val data = row * height
        val out = Little(54 + data)
        out.write('B'.code)
        out.write('M'.code)
        out.u32(54 + data)
        out.u32(0)
        out.u32(54)
        out.u32(40)
        out.u32(width)
        out.u32(height)
        out.u16(1)
        out.u16(24)
        out.u32(0)
        out.u32(data)
        out.u32(2835)
        out.u32(2835)
        out.u32(0)
        out.u32(0)
        val line = ByteArray(row)
        // Rows are stored from the bottom up.
        for (y in height - 1 downTo 0) {
            for (x in 0 until width) {
                val colour = pixels[y * width + x]
                line[x * 3] = colour.toByte()
                line[x * 3 + 1] = (colour ushr 8).toByte()
                line[x * 3 + 2] = (colour ushr 16).toByte()
            }
            out.write(line, 0, row)
        }
        return out.toByteArray()
    }

    /** A TIFF packed with Deflate, which loses nothing; transparency is kept when there is any. */
    fun tiff(pixels: IntArray, width: Int, height: Int): ByteArray {
        require(pixels.size >= width * height)
        val alpha = (0 until width * height).any { pixels[it] ushr 24 != 255 }
        val samples = if (alpha) 4 else 3

        val packed = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION)
        val buffer = ByteArray(32 * 1024)
        fun drain() {
            while (true) {
                val count = deflater.deflate(buffer)
                if (count == 0) break
                packed.write(buffer, 0, count)
            }
        }
        val line = ByteArray(width * samples)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val colour = pixels[y * width + x]
                line[x * samples] = (colour ushr 16).toByte()
                line[x * samples + 1] = (colour ushr 8).toByte()
                line[x * samples + 2] = colour.toByte()
                if (alpha) line[x * samples + 3] = (colour ushr 24).toByte()
            }
            deflater.setInput(line)
            while (!deflater.needsInput()) drain()
        }
        deflater.finish()
        while (!deflater.finished()) drain()
        deflater.end()
        val strip = packed.toByteArray()

        // Header, the picture data, the values too long for an entry, then the directory.
        val bitsAt = 8 + strip.size + (strip.size and 1)
        val resolutionAt = bitsAt + samples * 2
        val directoryAt = resolutionAt + 8
        val out = Little(directoryAt + 200)
        out.write('I'.code)
        out.write('I'.code)
        out.u16(42)
        out.u32(directoryAt)
        out.write(strip)
        if (strip.size and 1 == 1) out.write(0)
        repeat(samples) { out.u16(8) }
        out.u32(96)
        out.u32(1)

        val short = 3
        val long = 4
        val rational = 5
        out.u16(if (alpha) 13 else 12)
        fun entry(tag: Int, type: Int, count: Int, value: Int) {
            out.u16(tag)
            out.u16(type)
            out.u32(count)
            out.u32(value)
        }
        entry(256, long, 1, width)
        entry(257, long, 1, height)
        entry(258, short, samples, bitsAt)
        entry(259, short, 1, 8)
        entry(262, short, 1, 2)
        entry(273, long, 1, 8)
        entry(277, short, 1, samples)
        entry(278, long, 1, height)
        entry(279, long, 1, strip.size)
        entry(282, rational, 1, resolutionAt)
        entry(283, rational, 1, resolutionAt)
        entry(296, short, 1, 2)
        if (alpha) entry(338, short, 1, 2)
        out.u32(0)
        return out.toByteArray()
    }

    /** An icon holding one picture, given as PNG data, at most 256 pixels on a side. */
    fun ico(png: ByteArray, width: Int, height: Int): ByteArray {
        require(width in 1..256 && height in 1..256)
        val out = Little(22 + png.size)
        out.u16(0)
        out.u16(1)
        out.u16(1)
        out.write(width and 0xFF) // 0 stands for 256
        out.write(height and 0xFF)
        out.write(0)
        out.write(0)
        out.u16(1)
        out.u16(32)
        out.u32(png.size)
        out.u32(22)
        out.write(png)
        return out.toByteArray()
    }

    /**
     * A GIF, which holds at most 256 colours. A picture with no more than that is kept exactly; one with more
     * gets the 256 that suit it best, with the difference spread over neighbouring pixels.
     */
    fun gif(pixels: IntArray, width: Int, height: Int): ByteArray {
        require(width in 1..65535 && height in 1..65535 && pixels.size >= width * height)
        val count = width * height
        val clear = (0 until count).any { pixels[it] ushr 24 < 128 }
        val room = if (clear) 255 else 256

        var exact: HashMap<Int, Int>? = HashMap()
        for (i in 0 until count) {
            val map = exact ?: break
            val colour = pixels[i]
            if (colour ushr 24 < 128) continue
            val rgb = colour and 0xFFFFFF
            if (rgb !in map) {
                if (map.size == room) exact = null else map[rgb] = map.size
            }
        }

        val indexed = ByteArray(count)
        val palette: IntArray
        val known = exact
        if (known != null) {
            palette = IntArray(known.size)
            for ((rgb, at) in known) palette[at] = rgb
            for (i in 0 until count) {
                val colour = pixels[i]
                indexed[i] = if (colour ushr 24 < 128) palette.size.toByte() else known.getValue(colour and 0xFFFFFF).toByte()
            }
        } else {
            palette = medianCut(pixels, count, room)
            dither(pixels, width, height, palette, indexed)
        }

        val out = Little(count / 2 + 1024)
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        out.u16(width)
        out.u16(height)
        out.write(0xF7) // a table of 256 colours follows
        out.write(0)
        out.write(0)
        for (i in 0 until 256) {
            val rgb = if (i < palette.size) palette[i] else 0
            out.write(rgb ushr 16)
            out.write(rgb ushr 8)
            out.write(rgb)
        }
        if (clear) {
            // One index stands for "nothing here".
            out.write(byteArrayOf(0x21, 0xF9.toByte(), 4, 1, 0, 0, palette.size.toByte(), 0))
        }
        out.write(0x2C)
        out.u16(0)
        out.u16(0)
        out.u16(width)
        out.u16(height)
        out.write(0)
        lzw(indexed, out)
        out.write(0x3B)
        return out.toByteArray()
    }

    private fun bucket(red: Int, green: Int, blue: Int) = (red shr 3 shl 10) or (green shr 3 shl 5) or (blue shr 3)

    /** Up to [most] colours that stand for those of the picture, by cutting the colour cube at its busiest parts. */
    private fun medianCut(pixels: IntArray, count: Int, most: Int): IntArray {
        val seen = IntArray(32768)
        val red = LongArray(32768)
        val green = LongArray(32768)
        val blue = LongArray(32768)
        for (i in 0 until count) {
            val colour = pixels[i]
            if (colour ushr 24 < 128) continue
            val r = colour ushr 16 and 255
            val g = colour ushr 8 and 255
            val b = colour and 255
            val at = bucket(r, g, b)
            seen[at]++
            red[at] += r.toLong()
            green[at] += g.toLong()
            blue[at] += b.toLong()
        }

        class Box(val cells: IntArray) {
            val pixels = cells.sumOf { seen[it].toLong() }
            val shift: Int
            val spread: Int

            init {
                var bestShift = 0
                var bestSpread = 0
                for (candidate in intArrayOf(10, 5, 0)) {
                    var low = 31
                    var high = 0
                    for (cell in cells) {
                        val value = cell shr candidate and 31
                        if (value < low) low = value
                        if (value > high) high = value
                    }
                    if (high - low > bestSpread) {
                        bestSpread = high - low
                        bestShift = candidate
                    }
                }
                shift = bestShift
                spread = bestSpread
            }
        }

        val used = (0 until 32768).filter { seen[it] > 0 }.toIntArray()
        if (used.isEmpty()) return intArrayOf(0)
        val boxes = arrayListOf(Box(used))
        while (boxes.size < most) {
            val box = boxes.filter { it.cells.size > 1 }.maxByOrNull { it.pixels * it.spread } ?: break
            val sorted = box.cells.sortedBy { it shr box.shift and 31 }.toIntArray()
            var half = box.pixels / 2
            var cut = 0
            while (cut < sorted.size - 1 && half > 0) half -= seen[sorted[cut++]]
            cut = cut.coerceIn(1, sorted.size - 1)
            boxes.remove(box)
            boxes.add(Box(sorted.copyOfRange(0, cut)))
            boxes.add(Box(sorted.copyOfRange(cut, sorted.size)))
        }
        return IntArray(boxes.size) { index ->
            val box = boxes[index]
            var r = 0L
            var g = 0L
            var b = 0L
            for (cell in box.cells) {
                r += red[cell]
                g += green[cell]
                b += blue[cell]
            }
            val n = box.pixels
            (((r + n / 2) / n).toInt() shl 16) or (((g + n / 2) / n).toInt() shl 8) or ((b + n / 2) / n).toInt()
        }
    }

    /** Floyd–Steinberg: each pixel's miss is handed on to the ones not yet written. */
    private fun dither(pixels: IntArray, width: Int, height: Int, palette: IntArray, out: ByteArray) {
        val nearest = IntArray(32768) { -1 }
        fun closest(r: Int, g: Int, b: Int): Int {
            val at = bucket(r, g, b)
            if (nearest[at] >= 0) return nearest[at]
            var best = 0
            var distance = Int.MAX_VALUE
            for (i in palette.indices) {
                val dr = r - (palette[i] ushr 16 and 255)
                val dg = g - (palette[i] ushr 8 and 255)
                val db = b - (palette[i] and 255)
                val d = 2 * dr * dr + 4 * dg * dg + 3 * db * db
                if (d < distance) {
                    distance = d
                    best = i
                }
            }
            nearest[at] = best
            return best
        }

        // Sixteenths of a colour step, for this row and the next, with a spare cell at each end.
        var here = IntArray((width + 2) * 3)
        var below = IntArray((width + 2) * 3)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val colour = pixels[y * width + x]
                if (colour ushr 24 < 128) {
                    out[y * width + x] = palette.size.toByte()
                    continue
                }
                val at = (x + 1) * 3
                val r = ((colour ushr 16 and 255) + here[at] / 16).coerceIn(0, 255)
                val g = ((colour ushr 8 and 255) + here[at + 1] / 16).coerceIn(0, 255)
                val b = ((colour and 255) + here[at + 2] / 16).coerceIn(0, 255)
                val index = closest(r, g, b)
                out[y * width + x] = index.toByte()
                val chosen = palette[index]
                val miss = intArrayOf(r - (chosen ushr 16 and 255), g - (chosen ushr 8 and 255), b - (chosen and 255))
                for (channel in 0..2) {
                    here[at + 3 + channel] += miss[channel] * 7
                    below[at - 3 + channel] += miss[channel] * 3
                    below[at + channel] += miss[channel] * 5
                    below[at + 3 + channel] += miss[channel]
                }
            }
            val spent = here
            here = below
            below = spent
            below.fill(0)
        }
    }

    /** The packing GIF uses, written in blocks of at most 255 bytes. */
    private fun lzw(data: ByteArray, out: ByteArrayOutputStream) {
        val clearCode = 256
        val endCode = 257
        val keys = IntArray(9001) { -1 }
        val values = IntArray(9001)
        val block = ByteArray(255)
        var filled = 0
        var pending = 0
        var bits = 0
        var size = 9
        var next = 258

        fun flush() {
            if (filled == 0) return
            out.write(filled)
            out.write(block, 0, filled)
            filled = 0
        }
        fun emit(code: Int) {
            pending = pending or (code shl bits)
            bits += size
            while (bits >= 8) {
                block[filled++] = pending.toByte()
                if (filled == 255) flush()
                pending = pending ushr 8
                bits -= 8
            }
        }

        out.write(8)
        emit(clearCode)
        var prefix = data[0].toInt() and 255
        for (i in 1 until data.size) {
            val byte = data[i].toInt() and 255
            val key = (prefix shl 8) or byte
            var slot = key % keys.size
            while (keys[slot] != -1 && keys[slot] != key) slot = (slot + 1) % keys.size
            if (keys[slot] == key) {
                prefix = values[slot]
                continue
            }
            emit(prefix)
            prefix = byte
            if (next < 4096) {
                if (next > (1 shl size) - 1) size++
                keys[slot] = key
                values[slot] = next++
            } else {
                emit(clearCode)
                keys.fill(-1)
                next = 258
                size = 9
            }
        }
        emit(prefix)
        if (next < 4096 && next > (1 shl size) - 1) size++
        emit(endCode)
        if (bits > 0) block[filled++] = pending.toByte()
        flush()
        out.write(0)
    }
}
