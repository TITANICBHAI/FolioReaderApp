package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.doc.DocumentOpener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class NewFormat(val label: String) {
    SAME("As before"), JPG("JPG"), PNG("PNG"), WEBP("WebP"), HEIC("HEIC"), AVIF("AVIF"),
    GIF("GIF"), BMP("BMP"), TIFF("TIFF"), ICO("Icon (ICO)");

    /** Whether the quality setting changes anything. */
    val hasQuality: Boolean get() = this == SAME || this == JPG || this == WEBP || this == HEIC || this == AVIF

    /** Set for a format that only some phones can write. */
    val needsEncoder: ModernPictures.Kind?
        get() = when (this) {
            HEIC -> ModernPictures.Kind.HEIC
            AVIF -> ModernPictures.Kind.AVIF
            else -> null
        }

    /** Whether a file in this format can be grown to a smallest size. */
    val canBeGrown: Boolean get() = this == SAME || this == JPG || this == PNG
}

enum class NewSize(val label: String) { SAME("Keep"), PERCENT("Percent"), PIXELS("Pixels") }

data class ResizeChoice(
    val format: NewFormat = NewFormat.SAME,
    val quality: Int = 85,
    val size: NewSize = NewSize.SAME,
    val percent: Int = 50,
    /** Pixels as typed; one may be left empty. */
    val width: String = "",
    val height: String = "",
    /** With this on only one side is typed, and the other follows each picture's own shape. */
    val keepShape: Boolean = true,
    /** File size limits in kilobytes as typed; empty means no limit. */
    val atMost: String = "",
    val atLeast: String = "",
) {
    val problem: String?
        get() {
            val most = atMost.toIntOrNull() ?: 0
            val least = atLeast.toIntOrNull() ?: 0
            return when {
                size == NewSize.PIXELS && (width.toIntOrNull() ?: 0) <= 0 && (height.toIntOrNull() ?: 0) <= 0 ->
                    "Type a width or a height."
                size == NewSize.PIXELS && maxOf(width.toIntOrNull() ?: 0, height.toIntOrNull() ?: 0) > MOST_PIXELS_SIDE ->
                    "A side can be at most $MOST_PIXELS_SIDE pixels."
                atMost.isNotEmpty() && most <= 0 -> "Type a largest size above 0."
                most > 0 && least > most -> "The smallest size is above the largest."
                least > MOST_KB -> "A file can be grown to at most $MOST_KB KB."
                least > 0 && !format.canBeGrown -> "Only JPG and PNG files can be grown to a size."
                else -> null
            }
        }

    /** A new width as typed; with the shape kept, the height stops being one the person chose. */
    fun withWidth(typed: String) = copy(width = typed, height = if (keepShape) "" else height)

    fun withHeight(typed: String) = copy(height = typed, width = if (keepShape) "" else width)

    fun withShapeKept(keep: Boolean) = copy(keepShape = keep, height = if (keep && width.isNotEmpty()) "" else height)

    /** What the two boxes show for a [w] by [h] picture: the typed side, and the other worked out from it. */
    fun boxes(w: Int, h: Int): Pair<String, String> {
        val typedWidth = width.toIntOrNull() ?: 0
        val typedHeight = height.toIntOrNull() ?: 0
        if (!keepShape || w <= 0 || h <= 0 || (typedWidth <= 0) == (typedHeight <= 0)) return width to height
        val (fullWidth, fullHeight) = PictureSizing.size(w, h, typedWidth, typedHeight)
        return (if (typedWidth > 0) width else "$fullWidth") to (if (typedHeight > 0) height else "$fullHeight")
    }

    companion object {
        const val MOST_PIXELS_SIDE = 12_000
        const val MOST_KB = 20_000
        val QUALITIES = 10..100
        val PERCENTS = 10..300
    }
}

/** What saving would give, worked out before anything is saved. */
sealed interface Estimate {
    data object None : Estimate

    data object Working : Estimate

    /**
     * [bytes] for all pictures together. It is exact unless [approximate], which means only the first few
     * were tried. [width] and [height] are given when there is one picture.
     */
    data class Size(
        val bytes: Long,
        val approximate: Boolean,
        val width: Int,
        val height: Int,
        val notes: List<String>,
    ) : Estimate

    data class Impossible(val message: String) : Estimate
}

/** What was asked for can't be done with this picture; the message says why. */
private class NotPossible(message: String) : IOException(message)

/** Changes the format, the pixel size and the file size of pictures. */
class ResizeModel(application: Application) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()
    private var job: Job? = null
    private var nextId = 1L

    private val itemState = MutableStateFlow<List<Picture>>(emptyList())
    private val choiceState = MutableStateFlow(ResizeChoice())
    private val workState = MutableStateFlow<Work>(Work.Idle)

    private val formatState = MutableStateFlow(NewFormat.entries.filter { it.needsEncoder == null })

    /** The formats to offer. HEIC and AVIF join once this phone has shown that it can write them. */
    val formats: StateFlow<List<NewFormat>> get() = formatState

    val items: StateFlow<List<Picture>> get() = itemState
    val choice: StateFlow<ResizeChoice> get() = choiceState
    val work: StateFlow<Work> get() = workState

    private val dimensionState = MutableStateFlow<Map<Long, Pair<Int, Int>>>(emptyMap())
    private val estimateState = MutableStateFlow<Estimate>(Estimate.None)

    /** Each picture's width and height as it is shown, once it has been looked at. */
    val dimensions: StateFlow<Map<Long, Pair<Int, Int>>> get() = dimensionState
    val estimate: StateFlow<Estimate> get() = estimateState

    /** One estimate at a time, so that settings changed quickly don't pile pictures up in memory. */
    private val estimator = Dispatchers.Default.limitedParallelism(1)

    init {
        viewModelScope.launch {
            formatState.value = withContext(Dispatchers.IO) {
                NewFormat.entries.filter { format ->
                    format.needsEncoder?.let { ModernPictures.canWrite(context, it) } ?: true
                }
            }
        }
        viewModelScope.launch {
            val idle = workState.map { it !is Work.Running }.distinctUntilChanged()
            combine(itemState, choiceState, idle) { pictures, wanted, free -> Triple(pictures, wanted, free) }
                .collectLatest { (pictures, wanted, free) ->
                    if (pictures.isEmpty() || wanted.problem != null || !free) {
                        estimateState.value = Estimate.None
                        return@collectLatest
                    }
                    estimateState.value = Estimate.Working
                    delay(SETTLE_MILLIS)
                    estimateState.value = withContext(estimator) { tryOut(pictures, wanted) { ensureActive() } }
                }
        }
    }

    /** Converts the first few pictures without saving them, and works out the rest from those. */
    private fun tryOut(pictures: List<Picture>, wanted: ResizeChoice, check: () -> Unit): Estimate {
        var bytes = 0L
        var read = 0L
        var tried = 0
        var first: Made? = null
        var failure = ""
        val notes = LinkedHashSet<String>()
        for (picture in pictures.take(SAMPLE)) {
            check()
            try {
                val made = make(picture, wanted)
                bytes += made.data.size
                read += picture.size.coerceAtLeast(0)
                tried++
                notes.addAll(made.notes)
                if (first == null) first = made
            } catch (e: NotPossible) {
                failure = e.message.orEmpty()
            } catch (e: IOException) {
                failure = DocumentOpener.explain(e)
            } catch (e: RuntimeException) {
                failure = DocumentOpener.explain(e)
            } catch (e: OutOfMemoryError) {
                failure = DocumentOpener.explain(e)
            }
        }
        val one = first ?: return Estimate.Impossible(failure.ifEmpty { "These pictures can’t be converted." })
        if (pictures.size == 1) return Estimate.Size(bytes, false, one.width, one.height, notes.toList())
        if (pictures.size == tried) return Estimate.Size(bytes, false, 0, 0, notes.toList())
        // With a size limit every result is near the limit; otherwise large originals give large results.
        val total = pictures.sumOf { it.size.coerceAtLeast(0) }
        val whole = if (wanted.atMost.isEmpty() && read > 0 && total > 0) {
            (bytes.toDouble() / read * total).toLong()
        } else {
            bytes / tried * pictures.size
        }
        return Estimate.Size(whole, true, 0, 0, notes.toList())
    }

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val added = withContext(Dispatchers.IO) {
                uris.map { uri ->
                    val (name, size) = describeFile(context, uri)
                    Picture(nextId++, uri, name, size)
                }
            }
            itemState.update { it + added }
            for (picture in added) {
                val size = withContext(Dispatchers.IO) { shownSize(picture.uri) } ?: continue
                dimensionState.update { it + (picture.id to size) }
            }
        }
    }

    /** Width and height the way the picture is shown, which for a photo may be turned from how it is stored. */
    private fun shownSize(uri: Uri): Pair<Int, Int>? {
        var size: Pair<Int, Int>? = null
        return try {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                size = info.size.width to info.size.height
                decoder.setTargetSize(1, 1)
            }
            size
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    fun remove(id: Long) {
        itemState.update { list -> list.filterNot { it.id == id } }
    }

    fun change(update: (ResizeChoice) -> ResizeChoice) {
        val before = choiceState.value
        choiceState.update(update)
        // A number worked out for the old settings must not stay on screen.
        if (choiceState.value != before && itemState.value.isNotEmpty()) estimateState.value = Estimate.Working
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismissWork() {
        if (workState.value !is Work.Running) workState.value = Work.Idle
    }

    fun reset() {
        if (workState.value is Work.Running) return
        itemState.value = emptyList()
        dimensionState.value = emptyMap()
        choiceState.value = ResizeChoice()
        workState.value = Work.Idle
    }

    /** [name] is the new file's name when there is one picture, and the folder's when there are several. */
    fun convert(name: String) {
        val pictures = itemState.value
        val wanted = choiceState.value
        if (pictures.isEmpty() || wanted.problem != null || workState.value is Work.Running) return
        workState.value = Work.Running(0, pictures.size)
        job = viewModelScope.launch {
            try {
                workState.value = withContext(Dispatchers.IO) {
                    convertAll(pictures, wanted, name) { done ->
                        ensureActive()
                        workState.value = Work.Running(done, pictures.size)
                    }
                }
            } catch (e: CancellationException) {
                workState.value = Work.Idle
                throw e
            }
        }
    }

    private class Made(val data: ByteArray, val format: Format, val width: Int, val height: Int, val notes: List<String>)

    private enum class Format(val type: String, val lossy: Boolean, val opaque: Boolean, val mostPixels: Long) {
        JPG("image/jpeg", true, true, MOST_PIXELS),
        PNG("image/png", false, false, MOST_PIXELS),
        WEBP("image/webp", true, false, MOST_PIXELS),
        HEIC("image/heic", true, true, MOST_PIXELS),
        AVIF("image/avif", true, true, MOST_PIXELS),
        // These are written by the app itself, which needs more memory for each pixel.
        GIF("image/gif", false, false, MOST_OWN_PIXELS),
        BMP("image/bmp", false, true, MOST_OWN_PIXELS),
        TIFF("image/tiff", false, false, MOST_OWN_PIXELS),
        ICO("image/x-icon", false, false, MOST_OWN_PIXELS),
    }

    private fun convertAll(
        pictures: List<Picture>,
        wanted: ResizeChoice,
        name: String,
        step: (Int) -> Unit,
    ): Work {
        val folder = if (pictures.size > 1) folderName(name) else null
        val saved = ArrayList<SavedPdf>()
        val notes = LinkedHashSet<String>()
        var failed = 0
        var lastFailure = ""
        var before = 0L
        var after = 0L
        try {
            pictures.forEachIndexed { index, picture ->
                step(index)
                val made = try {
                    make(picture, wanted)
                } catch (e: NotPossible) {
                    failed++
                    lastFailure = e.message.orEmpty()
                    return@forEachIndexed
                } catch (e: IOException) {
                    failed++
                    lastFailure = DocumentOpener.explain(e)
                    return@forEachIndexed
                } catch (e: RuntimeException) {
                    failed++
                    lastFailure = DocumentOpener.explain(e)
                    return@forEachIndexed
                } catch (e: OutOfMemoryError) {
                    failed++
                    lastFailure = DocumentOpener.explain(e)
                    return@forEachIndexed
                }
                val fileName = if (folder == null) name else picture.name.substringBeforeLast('.')
                saved.add(write(made, fileName, folder))
                notes.addAll(made.notes)
                before += picture.size.coerceAtLeast(0)
                after += made.data.size
            }
            step(pictures.size)
        } catch (e: IOException) {
            removeAll(saved)
            return Work.Failed(DocumentOpener.explain(e))
        } catch (e: RuntimeException) {
            removeAll(saved)
            if (e is CancellationException) throw e
            return Work.Failed(DocumentOpener.explain(e))
        }
        if (saved.isEmpty()) return Work.Failed(lastFailure.ifEmpty { "No picture could be converted." })
        if (before > 0) notes.add("${formatSize(before)} became ${formatSize(after)}.")
        if (failed > 0) notes.add(countOf(failed, "picture") + " could not be converted.")
        val note = notes.joinToString(" ").ifEmpty { null }
        return if (folder == null) {
            Work.Done(saved.single(), note)
        } else {
            Work.SavedMany(saved.size, "${PendingPdf.FOLDER}/$folder", note)
        }
    }

    private fun removeAll(saved: List<SavedPdf>) {
        saved.forEach { context.contentResolver.delete(it.uri, null, null) }
    }

    private fun write(made: Made, fileName: String, folder: String?): SavedPdf {
        val output = PendingPdf.create(context, fileName, made.format.type, folder)
        try {
            output.openForWriting().use { descriptor ->
                android.os.ParcelFileDescriptor.AutoCloseOutputStream(descriptor.dup()).use { it.write(made.data) }
            }
            return output.commit()
        } catch (e: Throwable) {
            output.abandon()
            throw e
        }
    }

    private fun make(picture: Picture, wanted: ResizeChoice): Made {
        val notes = ArrayList<String>()
        var sourceType = ""
        var targetWidth = 0
        var targetHeight = 0
        var moving = false
        val source = ImageDecoder.createSource(context.contentResolver, picture.uri)
        // The decoder turns the picture upright by itself and can bring it to a size while reading it.
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            sourceType = info.mimeType
            moving = info.isAnimated
            val width = info.size.width
            val height = info.size.height
            val (w, h) = when (wanted.size) {
                NewSize.SAME -> width to height
                NewSize.PERCENT -> (width * wanted.percent / 100).coerceAtLeast(1) to
                    (height * wanted.percent / 100).coerceAtLeast(1)
                NewSize.PIXELS -> PictureSizing.size(
                    width, height, wanted.width.toIntOrNull() ?: 0, wanted.height.toIntOrNull() ?: 0,
                )
            }
            targetWidth = w
            targetHeight = h
            val format = formatFor(wanted, info.mimeType)
            if (w.toLong() * h > format.mostPixels) {
                val scale = sqrt(format.mostPixels.toDouble() / (w.toLong() * h))
                targetWidth = (w * scale).toInt()
                targetHeight = (h * scale).toInt()
                notes.add("Very large pictures were made smaller to fit in memory.")
            }
            if (format == Format.ICO && max(targetWidth, targetHeight) > ICON_SIDE) {
                val scale = ICON_SIDE.toDouble() / max(targetWidth, targetHeight)
                targetWidth = (targetWidth * scale).roundToInt().coerceAtLeast(1)
                targetHeight = (targetHeight * scale).roundToInt().coerceAtLeast(1)
                notes.add("An icon can be at most $ICON_SIDE pixels on a side.")
            }
            if (format.needsEvenSides && (targetWidth % 2 != 0 || targetHeight % 2 != 0)) {
                targetWidth = even(targetWidth)
                targetHeight = even(targetHeight)
                notes.add("HEIC and AVIF need even numbers of pixels, so an odd side lost one pixel.")
            }
            // Read it just large enough to cover the new shape; any spare edge is cut off afterwards.
            val cover = max(targetWidth.toDouble() / width, targetHeight.toDouble() / height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(
                (width * cover).roundToInt().coerceAtLeast(1), (height * cover).roundToInt().coerceAtLeast(1),
            )
        }
        val format = formatFor(wanted, sourceType)
        if (moving) notes.add("Only the first frame of an animation is kept.")
        if (wanted.format == NewFormat.SAME && format == Format.JPG && sourceType in HEIC_TYPES + AVIF_TYPE) {
            val name = if (sourceType == AVIF_TYPE) "AVIF" else "HEIC"
            notes.add("This phone can’t write $name pictures, so they were saved as JPG.")
        }
        var bitmap = fitted(decoded, targetWidth, targetHeight, format)
        try {
            val most = (wanted.atMost.toIntOrNull() ?: 0) * 1024
            val least = (wanted.atLeast.toIntOrNull() ?: 0) * 1024
            var data = encode(bitmap, format, wanted.quality)
            var tries = 0
            val lowest = minOf(LOWEST_QUALITY, wanted.quality)
            while (most > 0 && data.size > most) {
                val within = if (format.lossy) {
                    PictureSizing.bestWithin(most, lowest, wanted.quality) { encode(bitmap, format, it) }
                } else {
                    null
                }
                if (within != null) {
                    data = within
                    break
                }
                // Even the lowest quality is too big, so there have to be fewer pixels.
                if (wanted.size == NewSize.PIXELS || tries++ >= 10 || minOf(bitmap.width, bitmap.height) <= 16) {
                    throw NotPossible("A picture can’t be made as small as ${wanted.atMost} KB at that size.")
                }
                val smallest = encode(bitmap, format, if (format.lossy) lowest else wanted.quality)
                val scale = (sqrt(most.toDouble() / smallest.size) * 0.95).coerceIn(0.2, 0.9)
                var nextWidth = (bitmap.width * scale).toInt().coerceAtLeast(1)
                var nextHeight = (bitmap.height * scale).toInt().coerceAtLeast(1)
                if (format.needsEvenSides) {
                    nextWidth = even(nextWidth)
                    nextHeight = even(nextHeight)
                }
                val next = Bitmap.createScaledBitmap(bitmap, nextWidth, nextHeight, true)
                bitmap.recycle()
                bitmap = next
                data = encode(bitmap, format, wanted.quality)
                notes.add("Pictures were given fewer pixels to get under ${wanted.atMost} KB.")
            }
            if (least > 0 && data.size < least && (format == Format.JPG || format == Format.PNG)) {
                if (format.lossy) {
                    val finer = encode(bitmap, format, 100)
                    if (finer.size > data.size && (most == 0 || finer.size <= most)) data = finer
                }
                data = when (format) {
                    Format.JPG -> PictureSizing.padJpeg(data, least)
                    Format.PNG -> PictureSizing.padPng(data, least)
                    else -> data
                }
            }
            if (least > 0 && data.size < least) notes.add("Only JPG and PNG files can be grown to a size.")
            return Made(data, format, bitmap.width, bitmap.height, notes)
        } finally {
            bitmap.recycle()
        }
    }

    /** HEIC and AVIF keep colour for pairs of pixels. An odd side makes a file that newer Android won't open. */
    private val Format.needsEvenSides: Boolean get() = this == Format.HEIC || this == Format.AVIF

    private fun even(side: Int) = maxOf(2, side - side % 2)

    private fun formatFor(wanted: ResizeChoice, sourceType: String): Format = when (wanted.format) {
        NewFormat.JPG -> Format.JPG
        NewFormat.PNG -> Format.PNG
        NewFormat.WEBP -> Format.WEBP
        NewFormat.HEIC -> Format.HEIC
        NewFormat.AVIF -> Format.AVIF
        NewFormat.GIF -> Format.GIF
        NewFormat.BMP -> Format.BMP
        NewFormat.TIFF -> Format.TIFF
        NewFormat.ICO -> Format.ICO
        NewFormat.SAME -> when (sourceType) {
            "image/png" -> Format.PNG
            "image/webp" -> Format.WEBP
            in HEIC_TYPES ->
                if (ModernPictures.canWrite(context, ModernPictures.Kind.HEIC)) Format.HEIC else Format.JPG
            AVIF_TYPE ->
                if (ModernPictures.canWrite(context, ModernPictures.Kind.AVIF)) Format.AVIF else Format.JPG
            "image/gif" -> Format.GIF
            "image/bmp", "image/x-ms-bmp" -> Format.BMP
            "image/x-icon", "image/vnd.microsoft.icon" -> Format.ICO
            else -> Format.JPG
        }
    }

    /** [decoded] cut and scaled to exactly [width] by [height], on white where the format has no transparency. */
    private fun fitted(decoded: Bitmap, width: Int, height: Int, format: Format): Bitmap {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val whiten = format.opaque && decoded.hasAlpha()
        if (decoded.width == w && decoded.height == h && !whiten) return decoded
        val part = PictureSizing.middle(decoded.width, decoded.height, w, h)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        if (format.opaque) {
            canvas.drawColor(Color.WHITE)
            result.setHasAlpha(false)
        }
        canvas.drawBitmap(
            decoded,
            Rect(part.left, part.top, part.left + part.width, part.top + part.height),
            Rect(0, 0, w, h),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        decoded.recycle()
        return result
    }

    private fun encode(bitmap: Bitmap, format: Format, quality: Int): ByteArray {
        val kind = when (format) {
            Format.GIF -> return PictureFormats.gif(pixelsOf(bitmap), bitmap.width, bitmap.height)
            Format.BMP -> return PictureFormats.bmp(pixelsOf(bitmap), bitmap.width, bitmap.height)
            Format.TIFF -> return PictureFormats.tiff(pixelsOf(bitmap), bitmap.width, bitmap.height)
            Format.ICO -> return PictureFormats.ico(encode(bitmap, Format.PNG, quality), bitmap.width, bitmap.height)
            Format.HEIC -> return ModernPictures.write(context, ModernPictures.Kind.HEIC, bitmap, quality)
            Format.AVIF -> return ModernPictures.write(context, ModernPictures.Kind.AVIF, bitmap, quality)
            Format.JPG -> Bitmap.CompressFormat.JPEG
            Format.PNG -> Bitmap.CompressFormat.PNG
            Format.WEBP -> if (Build.VERSION.SDK_INT >= 30) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }
        }
        val out = ByteArrayOutputStream()
        if (!bitmap.compress(kind, quality, out)) throw IOException("The picture can't be written.")
        return out.toByteArray()
    }

    private fun pixelsOf(bitmap: Bitmap): IntArray {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels
    }

    private companion object {
        const val MOST_PIXELS = 24_000_000L
        const val MOST_OWN_PIXELS = 12_000_000L
        const val ICON_SIDE = 256
        const val SAMPLE = 3
        const val SETTLE_MILLIS = 400L
        const val LOWEST_QUALITY = 20
        const val AVIF_TYPE = "image/avif"
        val HEIC_TYPES = listOf("image/heic", "image/heif")
    }
}
