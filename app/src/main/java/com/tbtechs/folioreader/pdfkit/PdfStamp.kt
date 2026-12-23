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

/**
 * Draws [operators] over [page]; they work in shown-page coordinates. [kind] and [resource] name the font or
 * picture they use, such as "Font" and a reference to it.
 */
private fun PdfReader.drawOver(page: PdfPage, kind: String, resource: PdfReference, operators: (String) -> String) {
    // The page may share these with other pages, so it gets its own copy to add to.
    val resources = PdfDictionary(LinkedHashMap(page.resources.entries))
    val group = PdfDictionary(LinkedHashMap(dictionaryOf(resources[kind])?.entries ?: emptyMap()))
    var index = 1
    while (group["Folio$index"] != null) index++
    val name = "Folio$index"
    group[name] = resource
    resources[kind] = group
    page.dictionary["Resources"] = resources

    fun plain(text: String) = add(
        PdfStream(PdfDictionary(), PdfData.Memory(text.toByteArray(Charsets.ISO_8859_1))),
    )

    val contents = page.dictionary["Contents"]
    val before = when (val found = resolve(contents)) {
        is PdfArray -> found.items.toList()
        is PdfStream -> listOf(contents!!)
        else -> emptyList()
    }
    // What the page draws itself is fenced off, so that it can't move or recolour what is added.
    val after = "Q\nq\n${matrix(page.shownMatrix())} cm\n${operators(name)}\nQ\n"
    val all = ArrayList<PdfObject>()
    all.add(plain("q\n"))
    all.addAll(before)
    all.add(plain("\n$after"))
    page.dictionary["Contents"] = PdfArray(all)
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
        drawOver(page, "Font", font) { name ->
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
fun PdfReader.stampPicture(indices: IntArray, picture: PdfReference, place: (PdfPage) -> Placement) {
    val all = pages()
    for (index in indices) {
        val page = all.getOrNull(index) ?: continue
        drawOver(page, "XObject", picture) { name -> "${matrix(place(page).matrix())} cm\n/$name Do" }
    }
}
