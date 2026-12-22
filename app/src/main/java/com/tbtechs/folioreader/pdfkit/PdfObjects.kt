package com.tbtechs.folioreader.pdfkit

import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/*
 * A small reader and writer for the inside of a PDF file, used to shrink, stamp and protect documents
 * without loading a second PDF library. It expects the plain, well formed files that PDFium writes (see
 * PdfTools.savePlain); every other input goes through PDFium first.
 */

/** The file is not a PDF this package can rewrite. */
class PdfFormatException(message: String) : IOException(message)

sealed class PdfObject

object PdfNull : PdfObject()

data class PdfBoolean(val value: Boolean) : PdfObject()

/** A number, kept as written so that rewriting never changes its precision. */
data class PdfNumber(val text: String) : PdfObject() {
    constructor(value: Long) : this(value.toString())

    val asDouble: Double get() = text.toDoubleOrNull() ?: 0.0
    val asLong: Long get() = text.toLongOrNull() ?: asDouble.toLong()
    val asInt: Int get() = asLong.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
}

class PdfString(val bytes: ByteArray, val hex: Boolean = false) : PdfObject()

/** A name without its slash; each character stands for one byte. */
data class PdfName(val name: String) : PdfObject()

class PdfArray(val items: MutableList<PdfObject> = ArrayList()) : PdfObject()

class PdfDictionary(val entries: LinkedHashMap<String, PdfObject> = LinkedHashMap()) : PdfObject() {
    operator fun get(key: String): PdfObject? = entries[key]

    operator fun set(key: String, value: PdfObject) {
        entries[key] = value
    }

    fun remove(key: String) {
        entries.remove(key)
    }
}

/** Points at another object. Generation numbers are dropped: the writer numbers everything afresh. */
data class PdfReference(val number: Int) : PdfObject()

class PdfStream(val dictionary: PdfDictionary, var data: PdfData) : PdfObject()

/** The bytes of a stream, as stored (still filtered). Large ones stay in their file until needed. */
sealed class PdfData {
    abstract val length: Int

    abstract fun bytes(): ByteArray

    open fun writeTo(out: OutputStream) {
        out.write(bytes())
    }

    class Memory(private val content: ByteArray) : PdfData() {
        override val length: Int get() = content.size

        override fun bytes(): ByteArray = content
    }

    class Slice(private val file: RandomAccessFile, private val offset: Long, override val length: Int) : PdfData() {
        override fun bytes(): ByteArray {
            val out = ByteArray(length)
            file.seek(offset)
            file.readFully(out)
            return out
        }

        override fun writeTo(out: OutputStream) {
            val buffer = ByteArray(minOf(length, 64 * 1024).coerceAtLeast(1))
            file.seek(offset)
            var left = length
            while (left > 0) {
                val count = minOf(left, buffer.size)
                file.readFully(buffer, 0, count)
                out.write(buffer, 0, count)
                left -= count
            }
        }
    }
}
