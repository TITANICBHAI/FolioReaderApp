package com.tbtechs.folioreader.office

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Writes a smaller copy of a PowerPoint (or other Office) file: its pictures are offered to a re-encoder,
 * and every part is packed again as tightly as zip allows. Parts keep their names and their kind, so the
 * slides don't change in any other way.
 */
object PackageShrink {
    /** Pictures smaller than this aren't worth the loss. */
    private const val SMALLEST_WORTH_REDOING = 24 * 1024
    private const val LARGEST_PICTURE = 64 * 1024 * 1024
    private const val MOST_ENTRIES = 30_000
    private const val SAMPLE = 6

    /** Far more than any real presentation unpacks to; a file that does is built to fill the phone. */
    private const val MOST_UNPACKED = 3L shl 30

    class Report(val picturesSeen: Int, val picturesShrunk: Int)

    fun isPicture(name: String): Boolean {
        val lower = name.lowercase()
        return "/media/" in lower && (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png"))
    }

    /**
     * Copies [source] to [output]. [picture] is given each larger picture and returns smaller bytes of the
     * same type, or null to keep it. [step] is called before each part and may throw to stop.
     */
    fun shrink(
        source: File,
        output: OutputStream,
        step: (done: Int, total: Int) -> Unit = { _, _ -> },
        picture: (name: String, data: ByteArray) -> ByteArray?,
    ): Report {
        var seen = 0
        var shrunk = 0
        var unpacked = 0L
        ZipFile(source).use { zip ->
            val entries = zip.entries().toList()
            if (entries.size > MOST_ENTRIES) throw IOException("This file has too many parts.")
            val out = ZipOutputStream(output)
            out.setLevel(Deflater.BEST_COMPRESSION)
            entries.forEachIndexed { index, entry ->
                step(index, entries.size)
                out.putNextEntry(ZipEntry(entry.name).apply { if (entry.time >= 0) time = entry.time })
                if (!entry.isDirectory) {
                    zip.getInputStream(entry).use { input ->
                        unpacked += if (isPicture(entry.name) && entry.size in SMALLEST_WORTH_REDOING.toLong()..LARGEST_PICTURE.toLong()) {
                            seen++
                            val data = read(input, LARGEST_PICTURE)
                            val smaller = picture(entry.name, data)?.takeIf { it.size < data.size }
                            if (smaller != null) shrunk++
                            out.write(smaller ?: data)
                            data.size.toLong()
                        } else {
                            copy(input, out, MOST_UNPACKED - unpacked)
                        }
                    }
                }
                out.closeEntry()
                if (unpacked > MOST_UNPACKED) throw IOException("This file unpacks to far too much.")
            }
            out.finish()
        }
        return Report(seen, shrunk)
    }

    /**
     * About how many bytes [shrink] would make of [source], from trying a few of its pictures on [picture].
     * [step] may throw to stop.
     */
    fun estimate(source: File, step: () -> Unit = {}, picture: (name: String, data: ByteArray) -> ByteArray?): Long {
        ZipFile(source).use { zip ->
            val pictures = zip.entries().toList()
                .filter { isPicture(it.name) && it.size in SMALLEST_WORTH_REDOING.toLong()..LARGEST_PICTURE.toLong() }
                .sortedByDescending { it.size }
            val all = pictures.sumOf { it.size }
            var tried = 0L
            var saved = 0L
            val count = minOf(SAMPLE, pictures.size)
            for (i in 0 until count) {
                step()
                val entry = pictures[i * pictures.size / count]
                val data = zip.getInputStream(entry).use { read(it, LARGEST_PICTURE) }
                tried += data.size
                val smaller = picture(entry.name, data)
                if (smaller != null && smaller.size < data.size) saved += data.size - smaller.size
            }
            if (tried == 0L) return source.length()
            return (source.length() - (saved.toDouble() / tried * all).toLong()).coerceAtLeast(1024)
        }
    }

    private fun read(input: InputStream, most: Int): ByteArray {
        val data = input.readBytes()
        // The size in the zip's list is only a claim.
        if (data.size > most) throw IOException("A picture in this file is larger than it says.")
        return data
    }

    private fun copy(input: InputStream, output: OutputStream, most: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val count = input.read(buffer)
            if (count < 0) return total
            total += count
            if (total > most) throw IOException("This file unpacks to far too much.")
            output.write(buffer, 0, count)
        }
    }

    /**
     * [remade] (a new JPEG) with the camera's notes of [original] put back, so that a photo that is stored
     * on its side is still shown upright.
     */
    fun keepExif(original: ByteArray, remade: ByteArray): ByteArray {
        val exif = exifBlock(original) ?: return remade
        if (remade.size < 2 || remade[0] != 0xFF.toByte() || remade[1] != 0xD8.toByte()) return remade
        val result = ByteArray(remade.size + exif.size)
        remade.copyInto(result, 0, 0, 2)
        exif.copyInto(result, 2)
        remade.copyInto(result, 2 + exif.size, 2)
        return result
    }

    /** The whole APP1 "Exif" block of a JPEG, marker included. */
    private fun exifBlock(data: ByteArray): ByteArray? {
        if (data.size < 4 || data[0] != 0xFF.toByte() || data[1] != 0xD8.toByte()) return null
        var at = 2
        while (at + 4 <= data.size && data[at] == 0xFF.toByte()) {
            val marker = data[at + 1].toInt() and 0xFF
            // The picture itself starts at DA; nothing after it is a header.
            if (marker == 0xDA) return null
            val length = (data[at + 2].toInt() and 0xFF) shl 8 or (data[at + 3].toInt() and 0xFF)
            val end = at + 2 + length
            if (length < 2 || end > data.size) return null
            if (marker == 0xE1 && length >= 8 && String(data, at + 4, 4, Charsets.US_ASCII) == "Exif") {
                return data.copyOfRange(at, end)
            }
            at = end
        }
        return null
    }
}
