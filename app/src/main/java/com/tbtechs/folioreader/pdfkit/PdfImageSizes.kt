package com.tbtechs.folioreader.pdfkit

import java.io.ByteArrayOutputStream
import kotlin.math.hypot
import kotlin.math.max

/**
 * Follows what pages draw to learn how large each picture appears, so a picture can be given only as many
 * dots as it needs at that size.
 */
internal class PdfImageSizes(private val reader: PdfReader) {
    /** Object number of a picture to the largest width and height, in points, that it is drawn at. */
    val drawn = LinkedHashMap<Int, FloatArray>()

    private var formsFollowed = 0

    fun add(page: PdfPage) {
        val content = contentOf(page.dictionary["Contents"]) ?: return
        try {
            walk(content, page.resources, doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0), 0)
        } catch (e: PdfFormatException) {
            // Content that can't be followed only means these pictures are judged by the page's size.
        }
    }

    private fun contentOf(value: PdfObject?): ByteArray? {
        return when (val found = reader.resolve(value)) {
            is PdfStream -> reader.decoded(found)
            is PdfArray -> {
                val out = ByteArrayOutputStream()
                for (item in found.items) {
                    val part = reader.resolve(item) as? PdfStream ?: continue
                    out.write(reader.decoded(part) ?: return null)
                    out.write('\n'.code)
                }
                out.toByteArray()
            }
            else -> null
        }
    }

    private fun walk(content: ByteArray, resources: PdfDictionary, base: DoubleArray, depth: Int) {
        val parser = PdfParser(ArrayInput(content), references = false)
        var matrix = base
        val saved = ArrayList<DoubleArray>()
        val operands = ArrayList<PdfObject>()
        while (true) {
            parser.skipSpace()
            val next = parser.peek()
            if (next < 0) return
            val startsValue = next == '/'.code || next == '('.code || next == '<'.code || next == '['.code ||
                (next >= '0'.code && next <= '9'.code) || next == '+'.code || next == '-'.code || next == '.'.code
            if (startsValue) {
                operands.add(parser.parseObject())
                if (operands.size > 32) operands.removeAt(0)
            } else if (PdfParser.isRegular(next)) {
                when (parser.readWord()) {
                    "q" -> if (saved.size < 512) saved.add(matrix)
                    "Q" -> if (saved.isNotEmpty()) matrix = saved.removeAt(saved.lastIndex)
                    "cm" -> if (operands.size >= 6) {
                        val from = operands.size - 6
                        val step = DoubleArray(6) { (operands[from + it] as? PdfNumber)?.asDouble ?: 0.0 }
                        matrix = multiply(step, matrix)
                    }
                    "Do" -> (operands.lastOrNull() as? PdfName)?.let { draw(it.name, resources, matrix, depth) }
                    "ID" -> parser.skipImageData()
                }
                operands.clear()
            } else {
                parser.position++
            }
        }
    }

    private fun draw(name: String, resources: PdfDictionary, matrix: DoubleArray, depth: Int) {
        val objects = reader.dictionaryOf(resources["XObject"]) ?: return
        val reference = objects[name] as? PdfReference ?: return
        val stream = reader.fetch(reference.number) as? PdfStream ?: return
        when (reader.nameOf(stream.dictionary["Subtype"])) {
            "Image" -> {
                val size = drawn[reference.number] ?: FloatArray(2).also { drawn[reference.number] = it }
                size[0] = max(size[0], hypot(matrix[0], matrix[1]).toFloat())
                size[1] = max(size[1], hypot(matrix[2], matrix[3]).toFloat())
            }
            "Form" -> {
                if (depth >= 8 || formsFollowed >= MAX_FORMS) return
                formsFollowed++
                val items = reader.itemsOf(stream.dictionary["Matrix"])
                val own = if (items != null && items.size == 6) {
                    DoubleArray(6) { reader.numberOf(items[it]) ?: 0.0 }
                } else {
                    doubleArrayOf(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)
                }
                val content = reader.decoded(stream) ?: return
                val inner = reader.dictionaryOf(stream.dictionary["Resources"]) ?: resources
                walk(content, inner, multiply(own, matrix), depth + 1)
            }
        }
    }

    /** The transformation that applies [first] and then [then], both as PDF writes them. */
    private fun multiply(first: DoubleArray, then: DoubleArray) = doubleArrayOf(
        first[0] * then[0] + first[1] * then[2],
        first[0] * then[1] + first[1] * then[3],
        first[2] * then[0] + first[3] * then[2],
        first[2] * then[1] + first[3] * then[3],
        first[4] * then[0] + first[5] * then[2] + then[4],
        first[4] * then[1] + first[5] * then[3] + then[5],
    )

    private companion object {
        const val MAX_FORMS = 20_000
    }
}
