package com.tbtechs.folioreader.pdfkit

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/*
 * Draws on top of pages that already exist: page numbers as text, and anything else (a watermark, a
 * signature) as a picture with see-through parts, so that every language and every shape works.
 *
 * Positions are given on the page as it is shown: from its bottom left corner, in points, whatever turn the
 * file asks for.
 */

val PdfPage.shownWidth: Double get() = if (turns % 2 == 0) width else height

val PdfPage.shownHeight: Double get() = if (turns % 2 == 0) height else width

/** Takes a place on the shown page to the page's own coordinates (the six numbers of a PDF matrix). */
fun PdfPage.shownMatrix(): DoubleArray {
    val (left, bottom) = box[0] to box[1]
    return when (turns) {
        1 -> doubleArrayOf(0.0, 1.0, -1.0, 0.0, left + width, bottom)
        2 -> doubleArrayOf(-1.0, 0.0, 0.0, -1.0, left + width, bottom + height)
        3 -> doubleArrayOf(0.0, -1.0, 1.0, 0.0, left, bottom + height)
        else -> doubleArrayOf(1.0, 0.0, 0.0, 1.0, left, bottom)
    }
}

/** A number as a PDF writes it: never in the 1.0E-4 form. */
internal fun pdfReal(value: Double): String {
    if (!value.isFinite() || abs(value) < 0.00005) return "0"
    val scaled = Math.round(value * 10_000)
    val whole = scaled / 10_000
    val part = abs(scaled % 10_000)
    val sign = if (scaled < 0 && whole == 0L) "-" else ""
    return if (part == 0L) "$sign$whole" else "$sign$whole.${part.toString().padStart(4, '0').trimEnd('0')}"
}

private fun matrix(values: DoubleArray) = values.joinToString(" ") { pdfReal(it) }

private fun PdfReader.plainStream(text: String, dictionary: PdfDictionary = PdfDictionary()) =
    add(PdfStream(dictionary, PdfData.Memory(text.toByteArray(Charsets.ISO_8859_1))))

private fun PdfReader.contentsOf(page: PdfPage): List<PdfObject> {
    val contents = page.dictionary["Contents"]
    return when (val found = resolve(contents)) {
        is PdfArray -> found.items.toList()
        is PdfStream -> listOf(contents!!)
        else -> emptyList()
    }
}

/**
 * Draws [operators] over [page]; they work in shown-page coordinates. [group] and [resource] name the font or
 * picture they use, such as "Font" and a reference to it. What is drawn goes in a part of its own, marked with
 * [stamp], so that it can be taken off again.
 */
private fun PdfReader.drawOver(
    page: PdfPage,
    stamp: StampKind,
    group: String,
    resource: PdfReference,
    operators: (String) -> String,
) {
    // The page may share these with other pages, so it gets its own copy to add to.
    val resources = PdfDictionary(LinkedHashMap(page.resources.entries))
    val names = PdfDictionary(LinkedHashMap(dictionaryOf(resources[group])?.entries ?: emptyMap()))
    var index = 1
    while (names["Folio$index"] != null) index++
    val name = "Folio$index"
    names[name] = resource
    resources[group] = names
    page.dictionary["Resources"] = resources

    // What the page draws itself is fenced off, so that it can't move or recolour what is added.
    val mark = PdfDictionary()
    mark[STAMP_KEY] = PdfName(stamp.mark)
    val all = ArrayList<PdfObject>()
    all.add(plainStream("q\n"))
    all.addAll(contentsOf(page))
    all.add(plainStream("\nQ\n"))
    all.add(plainStream("q\n${matrix(page.shownMatrix())} cm\n${operators(name)}\nQ\n", mark))
    page.dictionary["Contents"] = PdfArray(all)
}

// ------------------------------------------------------------------ taking them off again

/** The things Folio draws on top of pages. */
enum class StampKind(val mark: String) {
    NUMBERS("Numbers"),
    WATERMARK("Watermark"),
    SIGNATURE("Signature"),

    /** A watermark or a signature from a version of Folio that didn't write down which it was. */
    PICTURE("Picture"),
}

private const val STAMP_KEY = "FolioStamp"
private const val LONGEST_STAMP = 1024
private const val REAL = """-?\d+(?:\.\d+)?"""

/**
 * Exactly what [drawOver] writes, and what its first version wrote, which began by closing the fence itself.
 * Group 1 is that closing, group 2 the font of a number, group 3 the name of a picture.
 */
private val STAMP = Regex(
    """\s*(Q\s+)?q\s+(?:$REAL\s+){6}cm\s+""" +
        """(?:(?:$REAL\s+){3}rg\s+BT\s+/(Folio\d+)\s+\d+\s+Tf\s+$REAL\s+$REAL\s+Td\s+\([^()\\]*\)\s+Tj\s+ET""" +
        """|(?:$REAL\s+){6}cm\s+/(Folio\d+)\s+Do)\s+Q\s*""",
)

private class Stamp(val at: Int, val kind: StampKind, val closesFence: Boolean, val group: String, val name: String)

private fun PdfReader.stampsOn(contents: List<PdfObject>): List<Stamp> = contents.mapIndexedNotNull { at, part ->
    val stream = resolve(part) as? PdfStream ?: return@mapIndexedNotNull null
    if (stream.data.length > LONGEST_STAMP) return@mapIndexedNotNull null
    val text = decoded(stream, LONGEST_STAMP)?.toString(Charsets.ISO_8859_1) ?: return@mapIndexedNotNull null
    val match = STAMP.matchEntire(text) ?: return@mapIndexedNotNull null
    val (fence, font, picture) = match.destructured
    val kind = when {
        font.isNotEmpty() -> StampKind.NUMBERS
        else -> {
            val mark = nameOf(stream.dictionary[STAMP_KEY])
            StampKind.entries.firstOrNull { it.mark == mark } ?: StampKind.PICTURE
        }
    }
    val group = if (font.isNotEmpty()) "Font" else "XObject"
    Stamp(at, kind, fence.isNotEmpty(), group, font.ifEmpty { picture })
}

/** For each kind of thing Folio has drawn on this file, the number of pages that carry it. */
fun PdfReader.folioStamps(): Map<StampKind, Int> {
    val counts = HashMap<StampKind, Int>()
    for (page in pages()) {
        for (kind in stampsOn(contentsOf(page)).map { it.kind }.toSet()) counts.merge(kind, 1, Int::plus)
    }
    return StampKind.entries.filter { it in counts }.associateWith { counts.getValue(it) }
}

/** Takes the named kinds off every page, and says how many pages changed. */
fun PdfReader.removeStamps(kinds: Set<StampKind>): Int {
    var changed = 0
    for (page in pages()) {
        val contents = contentsOf(page)
        val going = stampsOn(contents).filter { it.kind in kinds }
        if (going.isEmpty()) continue
        changed++
        val resources = PdfDictionary(LinkedHashMap(page.resources.entries))
        val kept = ArrayList<PdfObject>(contents)
        // From the back, so that the places of the earlier ones stay right.
        for (stamp in going.asReversed()) {
            if (stamp.closesFence) kept[stamp.at] = plainStream("\nQ\n") else kept.removeAt(stamp.at)
            val names = PdfDictionary(LinkedHashMap(dictionaryOf(resources[stamp.group])?.entries ?: emptyMap()))
            names.remove(stamp.name)
            resources[stamp.group] = names
        }
        page.dictionary["Resources"] = resources
        page.dictionary["Contents"] = PdfArray(kept)
    }
    return changed
}

// ------------------------------------------------------------------ page numbers

enum class NumberPlace(val top: Boolean, val side: Int) {
    TOP_LEFT(true, -1),
    TOP_CENTRE(true, 0),
    TOP_RIGHT(true, 1),
    BOTTOM_LEFT(false, -1),
    BOTTOM_CENTRE(false, 0),
    BOTTOM_RIGHT(false, 1),
}

enum class NumberFormat {
    PLAIN, OF_TOTAL, PAGE, PAGE_OF_TOTAL;

    fun text(number: Int, last: Int): String = when (this) {
        PLAIN -> "$number"
        OF_TOTAL -> "$number / $last"
        PAGE -> "Page $number"
        PAGE_OF_TOTAL -> "Page $number of $last"
    }
}

data class NumberStyle(
    val place: NumberPlace = NumberPlace.BOTTOM_CENTRE,
    val format: NumberFormat = NumberFormat.PLAIN,
    /** The number the first numbered page gets. */
    val start: Int = 1,
    /** Height of the letters in points. */
    val size: Int = 11,
    /** As 0xRRGGBB. */
    val colour: Int = 0,
    /** Distance from the edges of the page in points. */
    val margin: Int = 28,
)

/** The width of [text] in Helvetica, for the few letters page numbers are made of. */
internal fun helveticaWidth(text: String, size: Double): Double = text.sumOf { letter ->
    when (letter) {
        ' ', '/', 'f' -> 278
        'P' -> 667
        '-' -> 333
        else -> 556 // every digit, and a, g, e and o
    }.toInt()
} * size / 1000.0

/** Writes a number on each of the pages named by [indices], counting up in the order given. */
fun PdfReader.numberPages(indices: IntArray, style: NumberStyle) {
    val all = pages()
    val dictionary = PdfDictionary()
    dictionary["Type"] = PdfName("Font")
    dictionary["Subtype"] = PdfName("Type1")
    dictionary["BaseFont"] = PdfName("Helvetica")
    dictionary["Encoding"] = PdfName("WinAnsiEncoding")
    val font = add(dictionary)

    val last = style.start + indices.size - 1
    val red = (style.colour shr 16 and 0xFF) / 255.0
    val green = (style.colour shr 8 and 0xFF) / 255.0
    val blue = (style.colour and 0xFF) / 255.0
    indices.forEachIndexed { position, index ->
        val page = all.getOrNull(index) ?: return@forEachIndexed
        val text = style.format.text(style.start + position, last)
        val width = helveticaWidth(text, style.size.toDouble())
        val x = when (style.place.side) {
            -1 -> style.margin.toDouble()
            0 -> (page.shownWidth - width) / 2
            else -> page.shownWidth - style.margin - width
        }
        // The base line; digits stand about 0.72 of the size above it.
        val y = if (style.place.top) page.shownHeight - style.margin - style.size * 0.72 else style.margin.toDouble()
        drawOver(page, StampKind.NUMBERS, "Font", font) { name ->
            "${pdfReal(red)} ${pdfReal(green)} ${pdfReal(blue)} rg\n" +
                "BT /$name ${style.size} Tf ${pdfReal(x)} ${pdfReal(y)} Td ($text) Tj ET"
        }
    }
}

// ------------------------------------------------------------------ pictures on top

/** Adds a picture of [width] by [height] pixels: [rgb] has three bytes a pixel, [alpha] one. */
fun PdfReader.addPicture(width: Int, height: Int, rgb: ByteArray, alpha: ByteArray): PdfReference {
    require(width > 0 && height > 0 && rgb.size == width * height * 3 && alpha.size == width * height) {
        "The picture's size and its bytes don't agree"
    }

    fun image(data: ByteArray, space: String, mask: PdfReference?): PdfReference {
        val dictionary = PdfDictionary()
        dictionary["Type"] = PdfName("XObject")
        dictionary["Subtype"] = PdfName("Image")
        dictionary["Width"] = PdfNumber(width.toLong())
        dictionary["Height"] = PdfNumber(height.toLong())
        dictionary["ColorSpace"] = PdfName(space)
        dictionary["BitsPerComponent"] = PdfNumber(8L)
        dictionary["Filter"] = PdfName("FlateDecode")
        if (mask != null) dictionary["SMask"] = mask
        return add(PdfStream(dictionary, PdfData.Memory(PdfFilters.deflate(data))))
    }

    return image(rgb, "DeviceRGB", image(alpha, "DeviceGray", null))
}

/** Where a picture goes on a shown page: its centre, its size and how far it leans, anticlockwise. */
class Placement(
    val centreX: Double,
    val centreY: Double,
    val width: Double,
    val height: Double,
    val degrees: Double = 0.0,
) {
    /** Takes the unit square a picture is drawn in to its place. */
    fun matrix(): DoubleArray {
        val turn = Math.toRadians(degrees)
        val c = cos(turn)
        val s = sin(turn)
        return doubleArrayOf(
            width * c, width * s, -height * s, height * c,
            centreX - (width * c - height * s) / 2, centreY - (width * s + height * c) / 2,
        )
    }
}

/** Draws [picture] on each of the pages named by [indices], where [place] says for that page. */
fun PdfReader.stampPicture(
    indices: IntArray,
    picture: PdfReference,
    stamp: StampKind,
    place: (PdfPage) -> Placement,
) {
    val all = pages()
    for (index in indices) {
        val page = all.getOrNull(index) ?: continue
        drawOver(page, stamp, "XObject", picture) { name -> "${matrix(place(page).matrix())} cm\n/$name Do" }
    }
}
