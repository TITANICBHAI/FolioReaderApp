package com.tbtechs.folioreader.pdfkit

import java.io.OutputStream
import java.io.RandomAccessFile
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A picture stored again as a colour JPEG. */
class Recoded(val jpeg: ByteArray, val width: Int, val height: Int)

/**
 * Turns a picture into a JPEG no larger than the size asked for. The platform's codecs sit behind this so that
 * the rest of the package is plain code. Both return null when a picture can't be handled.
 */
interface ImageCodec {
    fun fromJpeg(jpeg: ByteArray, maxWidth: Int, maxHeight: Int, quality: Int): Recoded?

    /** [samples] holds rows from the top, [components] bytes a dot: 1 for grey, 3 for red, green and blue. */
    fun fromSamples(
        samples: ByteArray, width: Int, height: Int, components: Int,
        maxWidth: Int, maxHeight: Int, quality: Int,
    ): Recoded?
}

/** JPEG quality from 1 to 100, and the dots per inch that pictures are kept at. */
class CompressSettings(val quality: Int, val dpi: Int) {
    companion object {
        val LIGHT = CompressSettings(85, 220)
        val BALANCED = CompressSettings(70, 150)
        val STRONG = CompressSettings(50, 100)
    }
}

/** How many pictures the document has and how many of them were made smaller. */
class CompressReport(val pictures: Int, val changed: Int)

/**
 * Makes a document smaller: pictures are stored again at the resolution and quality asked for, anything left
 * uncompressed is compressed, and unused objects are dropped. Text and drawings are not touched.
 * With [spill], new data is parked in that file instead of in memory.
 */
class PdfCompressor(
    private val reader: PdfReader,
    private val codec: ImageCodec,
    private val settings: CompressSettings,
    private val spill: RandomAccessFile? = null,
) {
    /** Writes the smaller document to [output]. Returns null, having written nothing, if [cancelled]. */
    fun compress(
        output: OutputStream,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): CompressReport? {
        val survey = survey(cancelled) ?: return null
        val used = survey.used
        val pictures = survey.pictures
        val masks = survey.masks
        val sizes = survey.sizes
        val longest = survey.longest

        var changed = 0
        for ((index, number) in pictures.withIndex()) {
            if (cancelled()) return null
            progress(index, pictures.size)
            // A mask has to stay grey and exact, so only the lossless packing below applies to it.
            if (number in masks) continue
            val stream = reader.fetch(number) as? PdfStream ?: continue
            try {
                if (recode(stream, sizes.drawn[number], longest)) changed++
            } catch (e: OutOfMemoryError) {
                // Too big to handle on this phone: it stays as it is.
            }
        }

        for (number in used) {
            if (cancelled()) return null
            (reader.fetch(number) as? PdfStream)?.let { pack(it) }
        }
        PdfWriter(reader).write(output)
        progress(pictures.size, pictures.size)
        return CompressReport(pictures.size, changed)
    }

    private class Survey(
        val used: Iterable<Int>,
        val pictures: List<Int>,
        val masks: Set<Int>,
        val sizes: PdfImageSizes,
        val longest: Double,
    )

    /** Finds the pictures and how large each is drawn. Null if [cancelled]. */
    private fun survey(cancelled: () -> Boolean): Survey? {
        val pages = reader.pages()
        val sizes = PdfImageSizes(reader)
        for (page in pages) {
            if (cancelled()) return null
            sizes.add(page)
            // Stored previews of pages and private data of the program that made the file; neither is shown.
            page.dictionary.remove("Thumb")
            page.dictionary.remove("PieceInfo")
        }
        // A picture no page was seen to draw is judged as if it filled the largest page.
        val longest = pages.maxOfOrNull { max(it.width, it.height) } ?: 842.0

        val used = reader.reachable()
        val pictures = ArrayList<Int>()
        val masks = HashSet<Int>()
        for (number in used) {
            val stream = reader.fetch(number) as? PdfStream ?: continue
            if (reader.nameOf(stream.dictionary["Subtype"]) != "Image") continue
            pictures.add(number)
            (stream.dictionary["SMask"] as? PdfReference)?.let { masks.add(it.number) }
            (stream.dictionary["Mask"] as? PdfReference)?.let { masks.add(it.number) }
        }
        return Survey(used, pictures, masks, sizes, longest)
    }

    /**
     * About how many bytes [compress] would make of a document of [plainSize] bytes, from trying a few of its
     * pictures. Null if [cancelled]. The reader is used up: it can't compress afterwards.
     */
    fun estimate(plainSize: Long, cancelled: () -> Boolean = { false }): Long? {
        val survey = survey(cancelled) ?: return null
        val candidates = survey.pictures.filter { it !in survey.masks }
            .mapNotNull { number -> (reader.fetch(number) as? PdfStream)?.let { number to it.data.length.toLong() } }
            .sortedByDescending { it.second }
        val all = candidates.sumOf { it.second }
        if (all == 0L) return plainSize
        var tried = 0L
        var saved = 0L
        // Spread over the list from the largest down, since the large ones decide the result.
        val count = minOf(SAMPLE, candidates.size)
        for (i in 0 until count) {
            if (cancelled()) return null
            val (number, before) = candidates[i * candidates.size / count]
            val stream = reader.fetch(number) as? PdfStream ?: continue
            tried += before
            try {
                if (recode(stream, survey.sizes.drawn[number], survey.longest)) saved += before - stream.data.length
            } catch (e: OutOfMemoryError) {
                // It would stay as it is.
            }
        }
        if (tried == 0L) return plainSize
        return (plainSize - (saved.toDouble() / tried * all).toLong()).coerceAtLeast(1024)
    }

    private fun recode(stream: PdfStream, drawn: FloatArray?, longest: Double): Boolean {
        val dictionary = stream.dictionary
        if ((reader.resolve(dictionary["ImageMask"]) as? PdfBoolean)?.value == true) return false
        val width = reader.intOf(dictionary["Width"]) ?: return false
        val height = reader.intOf(dictionary["Height"]) ?: return false
        if (width < MIN_SIDE || height < MIN_SIDE || width.toLong() * height > MAX_DOTS) return false
        if (reader.intOf(dictionary["BitsPerComponent"]) != 8) return false
        val components = componentsOf(dictionary["ColorSpace"]) ?: return false
        // Anything that reinterprets the stored values would be lost in a new JPEG.
        if (!hasPlainDecode(dictionary["Decode"], components)) return false
        if (reader.itemsOf(dictionary["Mask"]) != null) return false
        val soft = reader.resolve(dictionary["SMask"]) as? PdfStream
        if (soft != null && soft.dictionary["Matte"] != null) return false
        val filters = reader.filtersOf(dictionary) ?: return false

        val across = drawn?.get(0)?.toDouble()?.takeIf { it > 0 } ?: longest
        val down = drawn?.get(1)?.toDouble()?.takeIf { it > 0 } ?: longest
        val scale = min(1.0, max(across / 72.0 * settings.dpi / width, down / 72.0 * settings.dpi / height))
        val maxWidth = max(1, (width * scale).roundToInt())
        val maxHeight = max(1, (height * scale).roundToInt())

        val last = filters.lastOrNull()
        val made = if (last != null && last.isJpeg) {
            if (last.colorTransform == 0) return false
            val jpeg = PdfFilters.decode(stream.data.bytes(), filters.dropLast(1), MAX_DATA) ?: return false
            codec.fromJpeg(jpeg, maxWidth, maxHeight, settings.quality)
        } else {
            val expected = width.toLong() * height * components
            if (expected > MAX_DATA) return false
            // Row prediction adds one byte to every row before it is undone.
            val samples = reader.decoded(stream, (expected + height + 16).toInt()) ?: return false
            if (samples.size < expected) return false
            codec.fromSamples(samples, width, height, components, maxWidth, maxHeight, settings.quality)
        }
        val result = made ?: return false

        // A gain of less than a tenth is not worth any loss of quality.
        if (result.jpeg.size >= stream.data.length * 0.9) return false
        stream.data = keep(result.jpeg)
        dictionary["Filter"] = PdfName("DCTDecode")
        dictionary.remove("DecodeParms")
        dictionary.remove("Decode")
        dictionary["Width"] = PdfNumber(result.width.toLong())
        dictionary["Height"] = PdfNumber(result.height.toLong())
        dictionary["BitsPerComponent"] = PdfNumber(8L)
        if (components == 1) dictionary["ColorSpace"] = PdfName("DeviceRGB")
        return true
    }

    /** 1 or 3 for the grey and colour spaces handled here; null for any other. */
    private fun componentsOf(value: PdfObject?): Int? = when (val space = reader.resolve(value)) {
        is PdfName -> when (space.name) {
            "DeviceGray" -> 1
            "DeviceRGB" -> 3
            else -> null
        }
        is PdfArray -> when (reader.nameOf(space.items.getOrNull(0))) {
            "CalGray" -> 1
            "CalRGB" -> 3
            "ICCBased" -> reader.dictionaryOf(space.items.getOrNull(1))
                ?.let { reader.intOf(it["N"]) }
                ?.takeIf { it == 1 || it == 3 }
            else -> null
        }
        else -> null
    }

    private fun hasPlainDecode(value: PdfObject?, components: Int): Boolean {
        val items = reader.itemsOf(value) ?: return true
        if (items.size != components * 2) return false
        return items.indices.all { reader.numberOf(items[it]) == (it % 2).toDouble() }
    }

    /** Compresses what was stored plain and squeezes again what was compressed loosely. Nothing is lost. */
    private fun pack(stream: PdfStream) {
        val dictionary = stream.dictionary
        // Descriptions of the document are left readable for programs that search files without opening them.
        if (reader.nameOf(dictionary["Type"]) == "Metadata") return
        if (stream.data.length < 64 || stream.data.length > MAX_DATA) return
        val filter = reader.resolve(dictionary["Filter"])
        val plain = if (filter is PdfNull) {
            stream.data.bytes()
        } else if (filter is PdfName && filter.name == "FlateDecode" && dictionary["DecodeParms"] == null) {
            PdfFilters.inflate(stream.data.bytes(), MAX_DATA) ?: return
        } else {
            return
        }
        val packed = PdfFilters.deflate(plain)
        if (packed.size + 32 < stream.data.length) {
            stream.data = keep(packed)
            dictionary["Filter"] = PdfName("FlateDecode")
        }
    }

    private fun keep(bytes: ByteArray): PdfData {
        val file = spill ?: return PdfData.Memory(bytes)
        val at = file.length()
        file.seek(at)
        file.write(bytes)
        return PdfData.Slice(file, at, bytes.size)
    }

    private companion object {
        /** How many pictures an estimate tries. */
        const val SAMPLE = 6

        /** Smaller pictures are not worth it, and are often patterns that blur badly. */
        const val MIN_SIDE = 48
        const val MAX_DOTS = 40_000_000L
        const val MAX_DATA = 96 * 1024 * 1024
    }
}
