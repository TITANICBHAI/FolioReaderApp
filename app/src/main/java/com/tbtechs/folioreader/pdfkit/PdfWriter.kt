package com.tbtechs.folioreader.pdfkit

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Writes every object the document uses to a new file, numbered from 1; whatever nothing points at is left
 * behind. With [compact], small objects are packed together and compressed, as is the table that finds them.
 * With [encryption], the file is protected by a password.
 */
class PdfWriter(
    private val reader: PdfReader,
    private val compact: Boolean = true,
    private val encryption: PdfEncryption? = null,
) {
    private class CountingStream(private val out: OutputStream) : OutputStream() {
        var count = 0L
            private set

        override fun write(b: Int) {
            out.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            out.write(b, off, len)
            count += len
        }

        override fun flush() = out.flush()
    }

    private val numbers = HashMap<Int, Int>()

    /** True while writing an object whose strings have to be encrypted one by one. */
    private var sealing = false

    /** Where the /Encrypt dictionary went, or 0 when there is none. */
    private var lockNumber = 0

    /** Writes the file to [output], which is flushed but left open. */
    fun write(output: OutputStream) {
        val order = reader.reachable()
        numbers.clear()
        order.forEachIndexed { index, old -> numbers[old] = index + 1 }

        val out = CountingStream(BufferedOutputStream(output, 64 * 1024))
        out.ascii("%PDF-1.7\n")
        // A comment of high bytes tells programs that move files about that this one is not plain text.
        out.write(byteArrayOf('%'.code.toByte(), -30, -29, -49, -45, '\n'.code.toByte()))

        val offsets = HashMap<Int, Long>()
        val packed = HashMap<Int, Pair<Int, Int>>()
        val small = ArrayList<Int>()
        order.forEachIndexed { index, old ->
            val value = reader.fetch(old)
            if (compact && value !is PdfStream) {
                small.add(index)
            } else {
                offsets[index + 1] = out.count
                writeObject(out, index + 1, value)
            }
        }

        var next = order.size + 1
        lockNumber = 0
        if (encryption != null) {
            // The dictionary that says how to open the file is the one thing left readable.
            lockNumber = next++
            offsets[lockNumber] = out.count
            out.ascii("$lockNumber 0 obj\n")
            writeValue(out, encryption.dictionary)
            out.ascii("\nendobj\n")
        }
        for (group in small.chunked(PER_STREAM)) {
            val head = StringBuilder()
            val body = ByteArrayOutputStream()
            group.forEachIndexed { place, index ->
                head.append(index + 1).append(' ').append(body.size()).append(' ')
                // Strings in here are covered by the encryption of the whole group.
                writeValue(body, reader.fetch(order[index]))
                body.write('\n'.code)
                packed[index + 1] = next to place
            }
            val start = head.toString().toByteArray(Charsets.ISO_8859_1)
            val dictionary = PdfDictionary()
            dictionary["Type"] = PdfName("ObjStm")
            dictionary["N"] = PdfNumber(group.size.toLong())
            dictionary["First"] = PdfNumber(start.size.toLong())
            dictionary["Filter"] = PdfName("FlateDecode")
            offsets[next] = out.count
            writeObject(out, next, PdfStream(dictionary, PdfData.Memory(PdfFilters.deflate(start + body.toByteArray()))))
            next++
        }

        if (compact) writeTableStream(out, next, offsets, packed) else writeTable(out, next, offsets)
        out.flush()
    }

    private fun trailerEntries(into: PdfDictionary) {
        for (key in listOf("Root", "Info", "ID")) reader.trailer[key]?.let { into[key] = it }
        // An encrypted file must have an identifier.
        if (encryption != null && into["ID"] !is PdfArray) {
            val id = PdfString(encryption.randomBytes(16), hex = true)
            into["ID"] = PdfArray(mutableListOf<PdfObject>(id, id))
        }
    }

    private fun lockEntry(): String = if (lockNumber > 0) "/Encrypt $lockNumber 0 R" else ""

    private fun writeTable(out: CountingStream, size: Int, offsets: Map<Int, Long>) {
        val start = out.count
        out.ascii("xref\n0 $size\n0000000000 65535 f \n")
        for (number in 1 until size) {
            out.ascii((offsets[number] ?: 0L).toString().padStart(10, '0') + " 00000 n \n")
        }
        val trailer = PdfDictionary()
        trailer["Size"] = PdfNumber(size.toLong())
        trailerEntries(trailer)
        out.ascii("trailer\n<<")
        writeEntries(out, trailer)
        out.ascii(lockEntry() + ">>")
        out.ascii("\nstartxref\n$start\n%%EOF\n")
    }

    /** The table as a compressed stream, which is itself object [own]. */
    private fun writeTableStream(
        out: CountingStream, own: Int, offsets: MutableMap<Int, Long>, packed: Map<Int, Pair<Int, Int>>,
    ) {
        val start = out.count
        offsets[own] = start
        val table = ByteArrayOutputStream()

        fun row(type: Int, second: Long, third: Int) {
            table.write(type)
            for (shift in 24 downTo 0 step 8) table.write((second ushr shift).toInt() and 0xFF)
            table.write(third ushr 8 and 0xFF)
            table.write(third and 0xFF)
        }

        row(0, 0L, 65535)
        for (number in 1..own) {
            val inside = packed[number]
            if (inside != null) row(2, inside.first.toLong(), inside.second) else row(1, offsets[number] ?: 0L, 0)
        }

        val dictionary = PdfDictionary()
        dictionary["Type"] = PdfName("XRef")
        dictionary["Size"] = PdfNumber(own + 1L)
        dictionary["W"] = PdfArray(mutableListOf<PdfObject>(PdfNumber(1L), PdfNumber(4L), PdfNumber(2L)))
        dictionary["Filter"] = PdfName("FlateDecode")
        val data = PdfFilters.deflate(table.toByteArray())
        dictionary["Length"] = PdfNumber(data.size.toLong())
        // The trailer's references are renumbered; the table's own numbers are already the new ones.
        out.ascii("$own 0 obj\n<<")
        writeEntries(out, dictionary)
        val trailer = PdfDictionary()
        trailerEntries(trailer)
        writeEntries(out, trailer)
        out.ascii(lockEntry() + ">>\nstream\n")
        out.write(data)
        out.ascii("\nendstream\nendobj\nstartxref\n$start\n%%EOF\n")
    }

    private fun writeObject(out: OutputStream, number: Int, value: PdfObject) {
        out.ascii("$number 0 obj\n")
        sealing = encryption != null
        if (value is PdfStream) {
            val sealed = encryption?.encrypt(value.data.bytes())
            out.ascii("<<")
            writeEntries(out, value.dictionary, skip = "Length")
            out.ascii("/Length ${sealed?.size ?: value.data.length}>>\nstream\n")
            if (sealed != null) out.write(sealed) else value.data.writeTo(out)
            out.ascii("\nendstream")
        } else {
            writeValue(out, value)
        }
        sealing = false
        out.ascii("\nendobj\n")
    }

    private fun writeEntries(out: OutputStream, dictionary: PdfDictionary, skip: String? = null) {
        for ((key, value) in dictionary.entries) {
            if (key == skip) continue
            writeName(out, key)
            out.write(' '.code)
            writeValue(out, value)
        }
    }

    private fun writeValue(out: OutputStream, value: PdfObject) {
        when (value) {
            is PdfNull -> out.ascii("null")
            is PdfBoolean -> out.ascii(if (value.value) "true" else "false")
            is PdfNumber -> out.ascii(value.text)
            is PdfName -> writeName(out, value.name)
            is PdfString -> {
                val lock = encryption
                writeString(out, if (sealing && lock != null) PdfString(lock.encrypt(value.bytes), hex = true) else value)
            }
            is PdfArray -> {
                out.write('['.code)
                value.items.forEachIndexed { index, item ->
                    if (index > 0) out.write(' '.code)
                    writeValue(out, item)
                }
                out.write(']'.code)
            }
            is PdfDictionary -> {
                out.ascii("<<")
                writeEntries(out, value)
                out.ascii(">>")
            }
            is PdfReference -> {
                val number = numbers[value.number]
                out.ascii(if (number == null) "null" else "$number 0 R")
            }
            is PdfStream -> throw PdfFormatException("A stream can't sit inside another object")
        }
    }

    private fun writeName(out: OutputStream, name: String) {
        out.write('/'.code)
        for (letter in name) {
            val code = letter.code and 0xFF
            if (code < 33 || code > 126 || letter in "()<>[]{}/%#") {
                out.write('#'.code)
                out.write(HEX[code shr 4].code)
                out.write(HEX[code and 15].code)
            } else {
                out.write(code)
            }
        }
    }

    private fun writeString(out: OutputStream, value: PdfString) {
        if (value.hex) {
            out.write('<'.code)
            for (byte in value.bytes) {
                val code = byte.toInt() and 0xFF
                out.write(HEX[code shr 4].code)
                out.write(HEX[code and 15].code)
            }
            out.write('>'.code)
            return
        }
        out.write('('.code)
        for (byte in value.bytes) {
            val code = byte.toInt() and 0xFF
            if (code == 13) {
                out.ascii("\\r")
                continue
            }
            if (code == '('.code || code == ')'.code || code == '\\'.code) out.write('\\'.code)
            out.write(code)
        }
        out.write(')'.code)
    }

    private fun OutputStream.ascii(text: String) {
        write(text.toByteArray(Charsets.ISO_8859_1))
    }

    private companion object {
        const val PER_STREAM = 100
        const val HEX = "0123456789ABCDEF"
    }
}
