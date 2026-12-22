package com.tbtechs.folioreader.pdfkit

import java.io.ByteArrayOutputStream
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater
import kotlin.math.abs

/** One filter of a stream, with the settings that go with it. */
class PdfFilterStep(
    val name: String,
    val predictor: Int = 1,
    val colors: Int = 1,
    val bits: Int = 8,
    val columns: Int = 1,
    /** Only for JPEG data; -1 when the file does not say. */
    val colorTransform: Int = -1,
) {
    val isFlate: Boolean get() = name == "FlateDecode" || name == "Fl"
    val isAscii85: Boolean get() = name == "ASCII85Decode" || name == "A85"
    val isJpeg: Boolean get() = name == "DCTDecode" || name == "DCT"
}

internal object PdfFilters {
    /** Undoes [steps], or returns null if one is not handled here or the data is broken or too big. */
    fun decode(data: ByteArray, steps: List<PdfFilterStep>, limit: Int): ByteArray? {
        var current = data
        for (step in steps) {
            current = when {
                step.isFlate -> inflate(current, limit)?.let { unpredict(it, step) }
                step.isAscii85 -> ascii85(current, limit)
                else -> null
            } ?: return null
        }
        return current
    }

    /** Text form of binary data: five characters for four bytes, "z" for four zeros, "~>" at the end. */
    fun ascii85(data: ByteArray, limit: Int): ByteArray? {
        val out = ByteArrayOutputStream(data.size)
        var group = 0L
        var count = 0

        fun put(bytes: Int) {
            for (i in 0 until bytes) out.write((group ushr (24 - 8 * i)).toInt() and 0xFF)
        }

        for (byte in data) {
            val letter = byte.toInt() and 0xFF
            if (letter == '~'.code) break
            if (PdfParser.isSpace(letter)) continue
            if (letter == 'z'.code && count == 0) {
                group = 0L
                put(4)
            } else {
                if (letter < '!'.code || letter > 'u'.code) return null
                group = group * 85 + (letter - '!'.code)
                count++
                if (count == 5) {
                    put(4)
                    group = 0L
                    count = 0
                }
            }
            if (out.size() > limit) return null
        }
        if (count == 1) return null
        if (count > 1) {
            // A short last group is filled up with the highest digit, and gives one byte fewer than it has.
            for (i in count until 5) group = group * 85 + 84
            put(count - 1)
        }
        return out.toByteArray()
    }

    /** Null when the data is broken, cut short, or would grow past [limit]. */
    fun inflate(data: ByteArray, limit: Int): ByteArray? {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            val out = ByteArrayOutputStream(minOf(data.size.toLong() * 3, limit.toLong()).toInt().coerceAtLeast(64))
            val buffer = ByteArray(32 * 1024)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count == 0 && !inflater.finished()) return null
                if (out.size().toLong() + count > limit) return null
                out.write(buffer, 0, count)
            }
            return out.toByteArray()
        } catch (e: DataFormatException) {
            return null
        } finally {
            inflater.end()
        }
    }

    fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        try {
            deflater.setInput(data)
            deflater.finish()
            val out = ByteArrayOutputStream(data.size / 2 + 64)
            val buffer = ByteArray(32 * 1024)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally {
            deflater.end()
        }
    }

    /** Reverses the row prediction that PNG (10 and up) or TIFF (2) applied before compression. */
    fun unpredict(data: ByteArray, step: PdfFilterStep): ByteArray? {
        if (step.predictor <= 1) return data
        if (step.colors !in 1..32 || step.columns !in 1..1_000_000) return null
        if (step.bits != 1 && step.bits != 2 && step.bits != 4 && step.bits != 8 && step.bits != 16) return null
        val pixel = maxOf(1, step.colors * step.bits / 8)
        val row = (step.colors * step.bits * step.columns + 7) / 8
        if (step.predictor == 2) {
            if (step.bits != 8) return null
            val out = data.copyOf()
            for (start in 0 until out.size step row) {
                for (i in start + pixel until minOf(start + row, out.size)) {
                    out[i] = (out[i] + out[i - pixel]).toByte()
                }
            }
            return out
        }
        if (step.predictor < 10) return null
        val rows = data.size / (row + 1)
        val out = ByteArray(rows * row)
        for (line in 0 until rows) {
            val type = data[line * (row + 1)].toInt()
            if (type !in 0..4) return null
            val from = line * (row + 1) + 1
            val to = line * row
            for (i in 0 until row) {
                val left = if (i >= pixel) out[to + i - pixel].toInt() and 0xFF else 0
                val up = if (line > 0) out[to + i - row].toInt() and 0xFF else 0
                val corner = if (line > 0 && i >= pixel) out[to + i - row - pixel].toInt() and 0xFF else 0
                val add = when (type) {
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> paeth(left, up, corner)
                    else -> 0
                }
                out[to + i] = (data[from + i] + add).toByte()
            }
        }
        return out
    }

    private fun paeth(left: Int, up: Int, corner: Int): Int {
        val guess = left + up - corner
        val a = abs(guess - left)
        val b = abs(guess - up)
        val c = abs(guess - corner)
        return if (a <= b && a <= c) left else if (b <= c) up else corner
    }
}
