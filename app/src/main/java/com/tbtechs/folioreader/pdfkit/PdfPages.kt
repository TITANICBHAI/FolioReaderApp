package com.tbtechs.folioreader.pdfkit

import kotlin.math.max
import kotlin.math.min

/** One page, with what it inherits from the page tree already worked out. */
class PdfPage(
    val dictionary: PdfDictionary,
    val resources: PdfDictionary,
    /** The part of the page that is shown: left, bottom, right, top, in points, before any turn. */
    val box: DoubleArray,
    /** Quarter turns clockwise at which the page is shown. */
    val turns: Int,
) {
    val width: Double get() = box[2] - box[0]
    val height: Double get() = box[3] - box[1]
}

private val INHERITED = listOf("Resources", "MediaBox", "CropBox", "Rotate")
private const val MAX_PAGES = 100_000

/** The pages in reading order. */
fun PdfReader.pages(): List<PdfPage> {
    val catalog = dictionaryOf(trailer["Root"]) ?: throw PdfFormatException("There is no catalog")
    val out = ArrayList<PdfPage>()
    val seen = HashSet<Int>()

    fun rectangle(value: PdfObject?): DoubleArray? {
        val items = itemsOf(value) ?: return null
        if (items.size != 4) return null
        val v = DoubleArray(4) { numberOf(items[it]) ?: 0.0 }
        return doubleArrayOf(min(v[0], v[2]), min(v[1], v[3]), max(v[0], v[2]), max(v[1], v[3]))
    }

    fun visit(node: PdfObject?, inherited: Map<String, PdfObject>, depth: Int) {
        if (depth > 64 || out.size >= MAX_PAGES) return
        if (node is PdfReference && !seen.add(node.number)) return
        val dictionary = dictionaryOf(node) ?: return
        val mine = HashMap(inherited)
        for (key in INHERITED) dictionary[key]?.let { mine[key] = it }
        val kids = itemsOf(dictionary["Kids"])
        if (kids != null) {
            for (kid in kids) visit(kid, mine, depth + 1)
            return
        }
        val media = rectangle(mine["MediaBox"]) ?: doubleArrayOf(0.0, 0.0, 612.0, 792.0)
        val crop = rectangle(mine["CropBox"]) ?: media
        val shown = doubleArrayOf(
            max(media[0], crop[0]), max(media[1], crop[1]), min(media[2], crop[2]), min(media[3], crop[3]),
        )
        val box = if (shown[2] > shown[0] && shown[3] > shown[1]) shown else media
        val turns = (((intOf(mine["Rotate"]) ?: 0) / 90) % 4 + 4) % 4
        out.add(PdfPage(dictionary, dictionaryOf(mine["Resources"]) ?: PdfDictionary(), box, turns))
    }

    visit(catalog["Pages"], emptyMap(), 0)
    return out
}
