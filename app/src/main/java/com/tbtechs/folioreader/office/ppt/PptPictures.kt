package com.tbtechs.folioreader.office.ppt

import com.tbtechs.folioreader.office.PartSource
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream

/**
 * The pictures of a presentation: they are stored together in one stream, and shapes name them by
 * their place in the list of the drawing settings. Names here are "blip/1", "blip/2"...
 */
internal class PptPictures(private val file: CompoundFile, drawingGroup: Record?) : PartSource {
    /** The entries of the list; a picture is either inside its entry or at an offset of the pictures stream. */
    private val entries: List<Record> =
        drawingGroup?.child(Type.DGG_CONTAINER)?.child(Type.BLIP_STORE)?.all(Type.BLIP_ENTRY).orEmpty()

    /** Where the picture's own bytes are, and what has to come before them to make a file of them. */
    private class Found(val size: Int, val prefix: ByteArray, val read: () -> ByteArray)

    private fun find(part: String): Found? {
        val number = part.removePrefix("blip/").toIntOrNull() ?: return null
        val entry = entries.getOrNull(number - 1) ?: return null
        if (entry.length < 36) return null
        val inside = 36 + entry.u8(33)
        if (entry.length > inside + 8) {
            val record = Record.at(entry.data, entry.start + inside, entry.end) ?: return null
            val skip = headerOf(record.type, record.instance) ?: return null
            if (record.length <= skip) return null
            val size = record.length - skip
            val from = record.start + skip
            return found(record.type, size) { entry.data.copyOfRange(from, from + size) }
        }
        val at = entry.u32(28).toLong() and 0xFFFFFFFFL
        val head = file.read(PICTURES, at, 8)
        if (head.size < 8) return null
        val first = (head[0].toInt() and 0xFF) or (head[1].toInt() and 0xFF shl 8)
        val type = (head[2].toInt() and 0xFF) or (head[3].toInt() and 0xFF shl 8)
        var length = 0L
        for (i in 7 downTo 4) length = length shl 8 or (head[i].toLong() and 0xFF)
        val skip = headerOf(type, first shr 4) ?: return null
        val size = length - skip
        if (size <= 0 || size > MOST_BYTES) return null
        return found(type, size.toInt()) { file.read(PICTURES, at + 8 + skip, size.toInt()) }
    }

    /** How many bytes of a picture record come before the picture, or null for kinds that can't be shown. */
    private fun headerOf(type: Int, instance: Int): Int? = when (type) {
        // One or two 16 byte fingerprints and a tag byte. Drawings in Windows' own formats are left out.
        JPEG, JPEG_CMYK, PNG, DIB -> 17 + if (instance and 1 == 1) 16 else 0
        else -> null
    }

    private fun found(type: Int, size: Int, read: () -> ByteArray): Found =
        if (type == DIB) {
            // A bitmap without its file header: put one back so it can be decoded.
            val bytes = read()
            Found(bytes.size + FILE_HEADER, bitmapHeader(bytes)) { bytes }
        } else {
            Found(size, ByteArray(0), read)
        }

    private fun bitmapHeader(bitmap: ByteArray): ByteArray {
        fun u32(at: Int): Int {
            var value = 0
            if (at + 4 <= bitmap.size) for (i in 3 downTo 0) value = value shl 8 or (bitmap[at + i].toInt() and 0xFF)
            return value
        }
        val header = u32(0)
        val bits = if (bitmap.size > 15) bitmap[14].toInt() and 0xFF else 24
        val stated = u32(32)
        val colors = if (bits > 8) stated else if (stated == 0) 1 shl bits else stated
        // Bit fields add three masks after the plain header.
        val masks = if (header == 40 && u32(16) == 3) 12 else 0
        val pixels = FILE_HEADER + header + masks + colors * 4
        val total = FILE_HEADER + bitmap.size
        val result = ByteArray(FILE_HEADER)
        result[0] = 'B'.code.toByte()
        result[1] = 'M'.code.toByte()
        for (i in 0 until 4) {
            result[2 + i] = (total shr (8 * i)).toByte()
            result[10 + i] = (pixels shr (8 * i)).toByte()
        }
        return result
    }

    override fun sizeOf(part: String): Long = find(part)?.size?.toLong() ?: -1L

    override fun stream(part: String): InputStream? {
        val found = find(part) ?: return null
        val body = ByteArrayInputStream(found.read())
        return if (found.prefix.isEmpty()) body else SequenceInputStream(ByteArrayInputStream(found.prefix), body)
    }

    /** Whether the file has pictures of a kind that can't be drawn. */
    fun hasUnreadableKinds(): Boolean = entries.any { it.length >= 36 && it.instance in 2..4 }

    private companion object {
        const val PICTURES = "Pictures"
        const val JPEG = 0xF01D
        const val PNG = 0xF01E
        const val DIB = 0xF01F
        const val JPEG_CMYK = 0xF02A
        const val FILE_HEADER = 14
        const val MOST_BYTES = 64L * 1024 * 1024
    }
}
