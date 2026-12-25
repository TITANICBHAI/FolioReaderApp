package com.tbtechs.folioreader.pdfkit

import java.io.RandomAccessFile

/**
 * The objects of one PDF file, read when first asked for and kept from then on, so that a change made to one
 * of them is what [PdfWriter] later writes. The file must not be encrypted.
 */
class PdfReader private constructor(private val input: ByteInput) {
    /** Where an object is: at [offset] in the file, or inside the object stream [container]. */
    private class Entry(val offset: Long, val container: Int = 0)

    private class ObjectStream(val data: ByteArray, val first: Int, val offsets: Map<Int, Int>)

    private val entries = HashMap<Int, Entry>()
    private val cache = HashMap<Int, PdfObject>()
    private val loading = HashSet<Int>()
    private val objectStreams = HashMap<Int, ObjectStream>()
    private var nextNumber = 1

    /** What the file's trailers say, the newest first; holds /Root, /Info and /ID. */
    val trailer = PdfDictionary()

    /** The object with this number, or [PdfNull] if the file has none. */
    fun fetch(number: Int): PdfObject {
        cache[number]?.let { return it }
        val entry = entries[number] ?: return PdfNull
        if (!loading.add(number)) return PdfNull
        try {
            val value = if (entry.container == 0) {
                PdfParser(input).parseIndirect(entry.offset, number) { (resolve(it) as? PdfNumber)?.asLong }
            } else {
                fromStream(entry.container, number)
            }
            cache[number] = value
            return value
        } finally {
            loading.remove(number)
        }
    }

    /** [value] itself, or what it points at. */
    fun resolve(value: PdfObject?): PdfObject {
        var current = value ?: PdfNull
        var hops = 0
        while (current is PdfReference && hops < 32) {
            current = fetch(current.number)
            hops++
        }
        return if (current is PdfReference) PdfNull else current
    }

    fun dictionaryOf(value: PdfObject?): PdfDictionary? = when (val found = resolve(value)) {
        is PdfDictionary -> found
        is PdfStream -> found.dictionary
        else -> null
    }

    fun itemsOf(value: PdfObject?): List<PdfObject>? = (resolve(value) as? PdfArray)?.items

    fun nameOf(value: PdfObject?): String? = (resolve(value) as? PdfName)?.name

    fun numberOf(value: PdfObject?): Double? = (resolve(value) as? PdfNumber)?.asDouble

    fun intOf(value: PdfObject?): Int? = (resolve(value) as? PdfNumber)?.asInt

    /** Adds a new object and returns the reference to it. */
    fun add(value: PdfObject): PdfReference {
        val number = nextNumber++
        cache[number] = value
        return PdfReference(number)
    }

    /** The numbers of every object that the document really uses, found from its trailer. */
    fun reachable(): List<Int> {
        val seen = LinkedHashSet<Int>()
        val queue = ArrayDeque<PdfObject>()
        trailer["Root"]?.let { queue.add(it) }
        trailer["Info"]?.let { queue.add(it) }
        while (queue.isNotEmpty()) {
            when (val item = queue.removeFirst()) {
                is PdfReference -> if (item.number !in seen) {
                    val target = fetch(item.number)
                    if (target !is PdfNull) {
                        seen.add(item.number)
                        queue.add(target)
                    }
                }
                is PdfArray -> queue.addAll(item.items)
                is PdfDictionary -> queue.addAll(item.entries.values)
                // A stream's length is written afresh, so what it used to point at is not needed.
                is PdfStream -> for ((key, value) in item.dictionary.entries) if (key != "Length") queue.add(value)
                else -> Unit
            }
        }
        return seen.toList()
    }

    /** The filters of a stream, in the order they have to be undone; null if they can't be understood. */
    fun filtersOf(dictionary: PdfDictionary): List<PdfFilterStep>? {
        val filter = resolve(dictionary["Filter"])
        val parms = resolve(dictionary["DecodeParms"])
        return when (filter) {
            is PdfNull -> emptyList()
            is PdfName -> listOf(step(filter.name, dictionaryOf(parms)))
            is PdfArray -> filter.items.mapIndexed { index, item ->
                val name = nameOf(item) ?: return null
                step(name, dictionaryOf((parms as? PdfArray)?.items?.getOrNull(index)))
            }
            else -> null
        }
    }

    private fun step(name: String, parms: PdfDictionary?) = PdfFilterStep(
        name,
        predictor = intOf(parms?.get("Predictor")) ?: 1,
        colors = intOf(parms?.get("Colors")) ?: 1,
        bits = intOf(parms?.get("BitsPerComponent")) ?: 8,
        columns = intOf(parms?.get("Columns")) ?: 1,
        colorTransform = intOf(parms?.get("ColorTransform")) ?: -1,
    )

    /** A stream's content with its filters undone, or null if that can't be done here. */
    fun decoded(stream: PdfStream, limit: Int = MAX_DECODED): ByteArray? {
        val filters = filtersOf(stream.dictionary) ?: return null
        return PdfFilters.decode(stream.data.bytes(), filters, limit)
    }

    private fun fromStream(container: Int, number: Int): PdfObject {
        val holder = objectStreams[container] ?: openObjectStream(container).also { objectStreams[container] = it }
        val offset = holder.offsets[number] ?: return PdfNull
        val parser = PdfParser(ArrayInput(holder.data))
        parser.position = holder.first.toLong() + offset
        return parser.parseObject()
    }

    private fun openObjectStream(number: Int): ObjectStream {
        val stream = fetch(number) as? PdfStream ?: throw PdfFormatException("An object stream is missing")
        val data = decoded(stream) ?: throw PdfFormatException("An object stream can't be read")
        val count = intOf(stream.dictionary["N"]) ?: throw PdfFormatException("An object stream has no count")
        val first = intOf(stream.dictionary["First"]) ?: throw PdfFormatException("An object stream has no start")
        val parser = PdfParser(ArrayInput(data))
        val offsets = HashMap<Int, Int>()
        repeat(count) {
            val inside = parser.readLong()
            offsets[inside.toInt()] = parser.readLong().toInt()
        }
        return ObjectStream(data, first, offsets)
    }

    private fun load() {
        val seen = HashSet<Long>()
        var start = findStart()
        while (start >= 0 && seen.add(start)) start = readSection(start)
        if (trailer["Root"] == null) throw PdfFormatException("There is no catalog")
        if (trailer["Encrypt"] != null) throw PdfFormatException("The file is encrypted")
        nextNumber = (entries.keys.maxOrNull() ?: 0) + 1
    }

    private fun findStart(): Long {
        val word = "startxref"
        val from = maxOf(0L, input.length - 4096)
        var at = input.length - word.length
        while (at >= from) {
            if (word.indices.all { input.at(at + it) == word[it].code }) {
                val parser = PdfParser(input)
                parser.position = at + word.length
                return parser.readLong()
            }
            at--
        }
        throw PdfFormatException("This is not a PDF file, or its end is missing")
    }

    /** Reads one table of object positions and returns where the one before it is, or -1. */
    private fun readSection(offset: Long): Long {
        val parser = PdfParser(input)
        parser.position = offset
        val section = if (parser.take("xref")) readTable(parser) else readTableStream(offset)
        for ((key, value) in section.entries) if (trailer[key] == null) trailer[key] = value
        (section["XRefStm"] as? PdfNumber)?.let { readTableStream(it.asLong) }
        return (section["Prev"] as? PdfNumber)?.asLong ?: -1L
    }

    private fun readTable(parser: PdfParser): PdfDictionary {
        while (true) {
            if (parser.take("trailer")) {
                return parser.parseObject() as? PdfDictionary ?: throw PdfFormatException("The trailer is damaged")
            }
            var number = parser.readLong()
            val count = parser.readLong()
            if (count < 0 || count > MAX_OBJECTS) throw PdfFormatException("The object table is damaged")
            repeat(count.toInt()) {
                val position = parser.readLong()
                parser.readLong()
                parser.skipSpace()
                val kind = parser.readWord()
                val key = number.toInt()
                if (kind == "n" && position > 0 && key !in entries) entries[key] = Entry(position)
                number++
            }
        }
    }

    private fun readTableStream(offset: Long): PdfDictionary {
        val parser = PdfParser(input)
        parser.position = offset
        val number = parser.readLong().toInt()
        val stream = parser.parseIndirect(offset, number) { (it as? PdfNumber)?.asLong } as? PdfStream
            ?: throw PdfFormatException("The object table is damaged")
        val data = decoded(stream) ?: throw PdfFormatException("The object table can't be read")
        val widths = (stream.dictionary["W"] as? PdfArray)?.items?.map { (it as? PdfNumber)?.asInt ?: 0 }
        if (widths == null || widths.size != 3 || widths.any { it !in 0..8 } || widths.sum() == 0) {
            throw PdfFormatException("The object table is damaged")
        }
        val size = (stream.dictionary["Size"] as? PdfNumber)?.asInt ?: 0
        val index = (stream.dictionary["Index"] as? PdfArray)?.items?.map { (it as? PdfNumber)?.asInt ?: 0 }
            ?: listOf(0, size)
        var at = 0

        fun field(width: Int): Long {
            var value = 0L
            repeat(width) { value = (value shl 8) or (data[at++].toLong() and 0xFF) }
            return value
        }

        val row = widths.sum()
        for (range in index.chunked(2)) {
            if (range.size < 2) break
            for (i in 0 until range[1]) {
                if (at + row > data.size) return stream.dictionary
                val type = if (widths[0] == 0) 1L else field(widths[0])
                val second = field(widths[1])
                field(widths[2])
                val key = range[0] + i
                if (key in entries) continue
                if (type == 1L && second > 0) entries[key] = Entry(second)
                else if (type == 2L) entries[key] = Entry(0, second.toInt())
            }
        }
        return stream.dictionary
    }

    companion object {
        private const val MAX_DECODED = 64 * 1024 * 1024
        private const val MAX_OBJECTS = 4_000_000L

        /** Reads [file], which has to stay open for as long as the reader is used. */
        fun open(file: RandomAccessFile): PdfReader = PdfReader(FileInput(file)).apply { load() }

        fun read(bytes: ByteArray): PdfReader = PdfReader(ArrayInput(bytes)).apply { load() }
    }
}
