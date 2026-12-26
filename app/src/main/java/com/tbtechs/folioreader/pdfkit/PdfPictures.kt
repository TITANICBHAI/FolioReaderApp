package com.tbtechs.folioreader.pdfkit

/*
 * Takes the pictures out of a document, as they are stored: a JPEG stays the very same JPEG, and others are
 * turned into plain dots.
 */

/** How see-through each dot of a picture is: either a byte a dot, or a JPEG still to be read. */
class TakenMask(val width: Int, val height: Int, val dots: ByteArray?, val jpeg: ByteArray?)

sealed class TakenPicture {
    abstract val width: Int
    abstract val height: Int

    /** The file's own JPEG data. */
    class Jpeg(val data: ByteArray, override val width: Int, override val height: Int, val mask: TakenMask?) :
        TakenPicture()

    /** Rows from the top, each dot as 0xAARRGGBB. */
    class Dots(val argb: IntArray, override val width: Int, override val height: Int, val seeThrough: Boolean) :
        TakenPicture()
}

private const val MOST_DOTS = 24_000_000L
private const val MOST_BYTES = 96 * 1024 * 1024

/** The object numbers of the pictures [page] draws, in the order it first draws them. */
fun PdfReader.picturesOn(page: PdfPage): List<Int> {
    val sizes = PdfImageSizes(this)
    sizes.add(page)
    return sizes.drawn.keys.toList()
}

/** The picture kept as object [number], or null if it is of a kind that can't be taken out here. */
fun PdfReader.picture(number: Int): TakenPicture? {
    val stream = fetch(number) as? PdfStream ?: return null
    val dictionary = stream.dictionary
    // A stencil has no colours of its own.
    if ((resolve(dictionary["ImageMask"]) as? PdfBoolean)?.value == true) return null
    val width = intOf(dictionary["Width"]) ?: return null
    val height = intOf(dictionary["Height"]) ?: return null
    if (width <= 0 || height <= 0 || width.toLong() * height > MOST_DOTS) return null
    val filters = filtersOf(dictionary) ?: return null
    val colours = coloursOf(dictionary["ColorSpace"])
    val mask = maskOf(dictionary)

    if (filters.lastOrNull()?.isJpeg == true) {
        // Four inks can't be shown by the phone's decoder.
        if (colours != null && colours.components == 4) return null
        val data = PdfFilters.decode(stream.data.bytes(), filters.dropLast(1), MOST_BYTES) ?: return null
        return TakenPicture.Jpeg(data, width, height, mask)
    }

    val inks = colours ?: return null
    val bits = intOf(dictionary["BitsPerComponent"]) ?: return null
    val samples = samplesOf(stream, width, height, inks.components, bits) ?: return null
    val argb = IntArray(width * height)
    val range = rangeOf(dictionary["Decode"], inks, bits)
    val values = IntArray(inks.components)
    for (at in argb.indices) {
        for (c in values.indices) {
            values[c] = range[c][samples[at * values.size + c].toInt() and 0xFF]
        }
        argb[at] = inks.rgb(values) or (0xFF shl 24)
    }
    val dots = mask?.dots
    if (dots != null) {
        for (y in 0 until height) {
            val row = (y.toLong() * mask.height / height).toInt() * mask.width
            for (x in 0 until width) {
                val alpha = dots[row + (x.toLong() * mask.width / width).toInt()].toInt() and 0xFF
                argb[y * width + x] = (argb[y * width + x] and 0xFFFFFF) or (alpha shl 24)
            }
        }
    }
    return TakenPicture.Dots(argb, width, height, dots != null)
}

/** How the numbers of a picture become colours. [palette] is set for pictures that pick from a list. */
private class Colours(val components: Int, val palette: IntArray?) {
    fun rgb(values: IntArray): Int = when {
        palette != null -> palette.getOrElse(values[0]) { 0 }
        components == 1 -> values[0] * 0x010101
        components == 3 -> (values[0] shl 16) or (values[1] shl 8) or values[2]
        else -> {
            val light = 255 - values[3]
            val red = (255 - values[0]) * light / 255
            val green = (255 - values[1]) * light / 255
            val blue = (255 - values[2]) * light / 255
            (red shl 16) or (green shl 8) or blue
        }
    }
}

private fun PdfReader.coloursOf(value: PdfObject?, nested: Boolean = false): Colours? =
    when (val space = resolve(value)) {
        is PdfName -> when (space.name) {
            "DeviceGray" -> Colours(1, null)
            "DeviceRGB" -> Colours(3, null)
            "DeviceCMYK" -> Colours(4, null)
            else -> null
        }
        is PdfArray -> when (nameOf(space.items.getOrNull(0))) {
            "CalGray" -> Colours(1, null)
            "CalRGB" -> Colours(3, null)
            "ICCBased" -> dictionaryOfStream(space.items.getOrNull(1))
                ?.let { intOf(it["N"]) }
                ?.takeIf { it == 1 || it == 3 || it == 4 }
                ?.let { Colours(it, null) }
            "Indexed" -> if (nested) null else paletteOf(space)
            else -> null
        }
        else -> null
    }

private fun PdfReader.dictionaryOfStream(value: PdfObject?): PdfDictionary? =
    (resolve(value) as? PdfStream)?.dictionary

private fun PdfReader.paletteOf(space: PdfArray): Colours? {
    val base = coloursOf(space.items.getOrNull(1), nested = true) ?: return null
    val highest = intOf(space.items.getOrNull(2)) ?: return null
    if (highest !in 0..255) return null
    val table = when (val found = resolve(space.items.getOrNull(3))) {
        is PdfString -> found.bytes
        is PdfStream -> decoded(found, MOST_BYTES)
        else -> null
    } ?: return null
    val values = IntArray(base.components)
    val palette = IntArray(highest + 1) { entry ->
        for (c in values.indices) values[c] = table.getOrNull(entry * values.size + c)?.toInt()?.and(0xFF) ?: 0
        base.rgb(values)
    }
    return Colours(1, palette)
}

/** For each component, what every stored number stands for: 0 to 255, or a place in the palette. */
private fun PdfReader.rangeOf(decode: PdfObject?, colours: Colours, bits: Int): Array<IntArray> {
    val top = (1 shl bits) - 1
    val items = itemsOf(decode)?.takeIf { it.size == colours.components * 2 }
    val full = if (colours.palette != null) top.toDouble() else 1.0
    return Array(colours.components) { c ->
        val low = items?.let { numberOf(it[c * 2]) } ?: 0.0
        val high = items?.let { numberOf(it[c * 2 + 1]) } ?: full
        val scale = if (colours.palette != null) 1.0 else 255.0
        IntArray(256) { stored ->
            Math.round((low + (high - low) * stored.coerceAtMost(top) / top) * scale).toInt().coerceIn(0, 255)
        }
    }
}

/** A picture's numbers, one byte each, row after row; null if they can't be read. */
private fun PdfReader.samplesOf(stream: PdfStream, width: Int, height: Int, components: Int, bits: Int): ByteArray? {
    if (bits != 1 && bits != 2 && bits != 4 && bits != 8) return null
    // Each row starts on a fresh byte.
    val rowBytes = (width.toLong() * components * bits + 7) / 8
    val expected = rowBytes * height
    if (expected > MOST_BYTES || width.toLong() * height * components > MOST_BYTES) return null
    // Row prediction adds one byte to every row before it is undone.
    val data = decoded(stream, (expected + height + 16).toInt()) ?: return null
    if (data.size < expected) return null
    if (bits == 8) return data
    val out = ByteArray(width * height * components)
    val perRow = width * components
    val top = (1 shl bits) - 1
    for (y in 0 until height) {
        for (i in 0 until perRow) {
            val bit = i * bits
            val byte = data[(y * rowBytes + bit / 8).toInt()].toInt()
            out[y * perRow + i] = ((byte shr (8 - bits - bit % 8)) and top).toByte()
        }
    }
    return out
}

/** The soft mask of a picture, or its plain one; null when it has neither or it can't be read. */
private fun PdfReader.maskOf(picture: PdfDictionary): TakenMask? {
    val soft = resolve(picture["SMask"]) as? PdfStream
    val hard = resolve(picture["Mask"]) as? PdfStream
    val stream = soft ?: hard ?: return null
    val dictionary = stream.dictionary
    val width = intOf(dictionary["Width"]) ?: return null
    val height = intOf(dictionary["Height"]) ?: return null
    if (width <= 0 || height <= 0 || width.toLong() * height > MOST_DOTS) return null
    val filters = filtersOf(dictionary) ?: return null
    if (filters.lastOrNull()?.isJpeg == true) {
        val data = PdfFilters.decode(stream.data.bytes(), filters.dropLast(1), MOST_BYTES) ?: return null
        return TakenMask(width, height, null, data)
    }
    val bits = if (soft == null) 1 else intOf(dictionary["BitsPerComponent"]) ?: return null
    val samples = samplesOf(stream, width, height, 1, bits) ?: return null
    val range = rangeOf(dictionary["Decode"], Colours(1, null), bits)[0]
    val dots = ByteArray(width * height) {
        val value = range[samples[it].toInt() and 0xFF]
        // In a plain mask the marked dots are the ones left out.
        (if (soft == null) 255 - value else value).toByte()
    }
    return TakenMask(width, height, dots, null)
}
