package com.tbtechs.folioreader.pdfkit

import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile

internal abstract class ByteInput {
    abstract val length: Long

    /** The byte at [position], or -1 outside the input. */
    abstract fun at(position: Long): Int

    abstract fun slice(offset: Long, length: Int): PdfData
}

internal class ArrayInput(private val bytes: ByteArray) : ByteInput() {
    override val length: Long get() = bytes.size.toLong()

    override fun at(position: Long): Int =
        if (position < 0 || position >= bytes.size) -1 else bytes[position.toInt()].toInt() and 0xFF

    override fun slice(offset: Long, length: Int): PdfData =
        PdfData.Memory(bytes.copyOfRange(offset.toInt(), offset.toInt() + length))
}

internal class FileInput(private val file: RandomAccessFile) : ByteInput() {
    override val length: Long = file.length()
    private val block = ByteArray(64 * 1024)
    private var start = -1L
    private var size = 0

    override fun at(position: Long): Int {
        if (position < 0 || position >= length) return -1
        if (start < 0 || position < start || position >= start + size) load(position)
        return block[(position - start).toInt()].toInt() and 0xFF
    }

    private fun load(position: Long) {
        start = position - position % block.size
        size = minOf(block.size.toLong(), length - start).toInt()
        file.seek(start)
        file.readFully(block, 0, size)
    }

    override fun slice(offset: Long, length: Int): PdfData = PdfData.Slice(file, offset, length)
}

/**
 * Reads PDF syntax. With [references] off, as inside page content, "1 0 R" is not read as a reference.
 */
internal class PdfParser(private val input: ByteInput, private val references: Boolean = true) {
    var position = 0L

    fun peek(): Int = input.at(position)

    private fun read(): Int {
        val value = input.at(position)
        if (value >= 0) position++
        return value
    }

    fun skipSpace() {
        while (true) {
            val next = peek()
            if (isSpace(next)) {
                position++
            } else if (next == '%'.code) {
                while (true) {
                    val skipped = read()
                    if (skipped < 0 || skipped == 10 || skipped == 13) break
                }
            } else {
                return
            }
        }
    }

    /** The run of ordinary characters that starts here, possibly empty. */
    fun readWord(): String {
        val out = StringBuilder()
        while (isRegular(peek())) {
            out.append(read().toChar())
            if (out.length > MAX_WORD) throw PdfFormatException("A word is too long")
        }
        return out.toString()
    }

    /** Steps over [word] if it comes next. */
    fun take(word: String): Boolean {
        val before = position
        skipSpace()
        for (letter in word) {
            if (read() != letter.code) {
                position = before
                return false
            }
        }
        return true
    }

    fun readLong(): Long {
        skipSpace()
        return readWord().toLongOrNull() ?: throw PdfFormatException("A number was expected at $position")
    }

    fun parseObject(depth: Int = 0): PdfObject {
        if (depth > MAX_DEPTH) throw PdfFormatException("Objects are nested too deeply")
        skipSpace()
        val next = peek()
        return when {
            next == '/'.code -> PdfName(readName())
            next == '('.code -> PdfString(readLiteral())
            next == '<'.code ->
                if (input.at(position + 1) == '<'.code) readDictionary(depth) else PdfString(readHex(), hex = true)
            next == '['.code -> readArray(depth)
            isRegular(next) -> readValue()
            else -> throw PdfFormatException("Unexpected byte $next at $position")
        }
    }

    private fun readValue(): PdfObject {
        val word = readWord()
        return when {
            word == "true" -> PdfBoolean(true)
            word == "false" -> PdfBoolean(false)
            word == "null" -> PdfNull
            isNumber(word) -> reference(word) ?: PdfNumber(word)
            else -> throw PdfFormatException("Unexpected word $word")
        }
    }

    /** [first] may start "12 0 R"; if it does not, nothing is consumed. */
    private fun reference(first: String): PdfReference? {
        if (!references) return null
        val number = first.toIntOrNull() ?: return null
        val before = position
        skipSpace()
        val generation = readWord()
        if (generation.isNotEmpty() && generation.all { it in '0'..'9' }) {
            skipSpace()
            if (readWord() == "R") return PdfReference(number)
        }
        position = before
        return null
    }

    private fun readName(): String {
        position++
        val out = StringBuilder()
        while (isRegular(peek())) {
            var value = read()
            if (value == '#'.code) {
                val high = hexValue(input.at(position))
                val low = hexValue(input.at(position + 1))
                if (high >= 0 && low >= 0) {
                    value = high * 16 + low
                    position += 2
                }
            }
            out.append(value.toChar())
            if (out.length > MAX_WORD) throw PdfFormatException("A name is too long")
        }
        return out.toString()
    }

    private fun readLiteral(): ByteArray {
        position++
        val out = ByteArrayOutputStream()
        var nesting = 0
        while (true) {
            var value = read()
            if (value < 0) throw PdfFormatException("A string never ends")
            if (value == '('.code) {
                nesting++
            } else if (value == ')'.code) {
                if (nesting == 0) return out.toByteArray()
                nesting--
            } else if (value == 13) {
                if (peek() == 10) position++
                value = 10
            } else if (value == '\\'.code) {
                value = readEscape()
                if (value < 0) continue
            }
            out.write(value)
        }
    }

    /** The byte an escape stands for, or -1 for a line that is only continued. */
    private fun readEscape(): Int {
        val value = read()
        return when (value) {
            'n'.code -> 10
            'r'.code -> 13
            't'.code -> 9
            'b'.code -> 8
            'f'.code -> 12
            13 -> {
                if (peek() == 10) position++
                -1
            }
            10 -> -1
            in '0'.code..'7'.code -> {
                var octal = value - '0'.code
                var digits = 1
                while (digits < 3 && peek() >= '0'.code && peek() <= '7'.code) {
                    octal = octal * 8 + (read() - '0'.code)
                    digits++
                }
                octal and 0xFF
            }
            else -> value
        }
    }

    private fun readHex(): ByteArray {
        position++
        val out = ByteArrayOutputStream()
        var high = -1
        while (true) {
            val next = read()
            if (next < 0) throw PdfFormatException("A string never ends")
            if (next == '>'.code) break
            val digit = hexValue(next)
            if (digit < 0) continue
            if (high < 0) {
                high = digit
            } else {
                out.write(high * 16 + digit)
                high = -1
            }
        }
        if (high >= 0) out.write(high * 16)
        return out.toByteArray()
    }

    private fun readDictionary(depth: Int): PdfDictionary {
        position += 2
        val out = PdfDictionary()
        while (true) {
            skipSpace()
            if (peek() == '>'.code && input.at(position + 1) == '>'.code) {
                position += 2
                return out
            }
            if (peek() != '/'.code) throw PdfFormatException("A dictionary key was expected at $position")
            val key = readName()
            out[key] = parseObject(depth + 1)
        }
    }

    private fun readArray(depth: Int): PdfArray {
        position++
        val out = PdfArray()
        while (true) {
            skipSpace()
            if (peek() == ']'.code) {
                position++
                return out
            }
            out.items.add(parseObject(depth + 1))
        }
    }

    /**
     * Reads object [expected], written "N G obj ... endobj", at [offset]. [lengthOf] turns a stream's /Length,
     * which may point elsewhere, into a number.
     */
    fun parseIndirect(offset: Long, expected: Int, lengthOf: (PdfObject?) -> Long?): PdfObject {
        position = offset
        val number = readLong()
        readLong()
        if (number != expected.toLong() || !take("obj")) {
            throw PdfFormatException("Object $expected is not where the table says")
        }
        val value = parseObject()
        if (value !is PdfDictionary || !take("stream")) return value
        if (peek() == 13) position++
        if (peek() == 10) position++
        val start = position
        val declared = lengthOf(value["Length"])
        var length = -1L
        if (declared != null && declared >= 0 && start + declared <= input.length) {
            position = start + declared
            if (take("endstream")) length = declared
        }
        if (length < 0) length = findEndOfStream(start)
        if (length > Int.MAX_VALUE) throw PdfFormatException("A stream is too large")
        return PdfStream(value, input.slice(start, length.toInt()))
    }

    private fun findEndOfStream(start: Long): Long {
        val word = "endstream"
        var at = start
        while (at < input.length) {
            if (word.indices.all { input.at(at + it) == word[it].code }) {
                var end = at
                if (end > start && input.at(end - 1) == 10) end--
                if (end > start && input.at(end - 1) == 13) end--
                return end - start
            }
            at++
        }
        throw PdfFormatException("A stream never ends")
    }

    /** Inside page content: steps over the data of an inline picture, up to and including its closing EI. */
    fun skipImageData() {
        var at = position + 1
        while (at + 1 < input.length) {
            if (input.at(at) == 'E'.code && input.at(at + 1) == 'I'.code && isSpace(input.at(at - 1)) &&
                !isRegular(input.at(at + 2))
            ) {
                position = at + 2
                return
            }
            at++
        }
        position = input.length
    }

    companion object {
        private const val MAX_DEPTH = 100
        private const val MAX_WORD = 8192

        fun isSpace(value: Int): Boolean =
            value == 0 || value == 9 || value == 10 || value == 12 || value == 13 || value == 32

        private fun isDelimiter(value: Int): Boolean = value >= 0 && value.toChar() in "()<>[]{}/%"

        fun isRegular(value: Int): Boolean = value >= 0 && !isSpace(value) && !isDelimiter(value)

        private fun isNumber(word: String): Boolean =
            word.all { it in "+-.0123456789" } && word.any { it in '0'..'9' }

        private fun hexValue(value: Int): Int = if (value < 0) -1 else Character.digit(value.toChar(), 16)
    }
}
