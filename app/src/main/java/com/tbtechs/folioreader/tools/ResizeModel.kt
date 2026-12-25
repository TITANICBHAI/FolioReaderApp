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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class NewFormat(val label: String) { SAME("As before"), JPG("JPG"), PNG("PNG"), WEBP("WebP") }

enum class NewSize(val label: String) { SAME("Keep"), PERCENT("Percent"), PIXELS("Pixels") }

data class ResizeChoice(
    val format: NewFormat = NewFormat.SAME,
    val quality: Int = 85,
    val size: NewSize = NewSize.SAME,
    val percent: Int = 50,
    /** Pixels as typed; one may be left empty. */
    val width: String = "",
    val height: String = "",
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
                least > 0 && format == NewFormat.WEBP -> "WebP files can’t be grown. Choose JPG or PNG."
                else -> null
            }
        }

    companion object {
        const val MOST_PIXELS_SIDE = 12_000
        const val MOST_KB = 20_000
        val QUALITIES = 10..100
        val PERCENTS = 10..300
    }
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

    val items: StateFlow<List<Picture>> get() = itemState
    val choice: StateFlow<ResizeChoice> get() = choiceState
    val work: StateFlow<Work> get() = workState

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
        }
    }

    fun remove(id: Long) {
        itemState.update { list -> list.filterNot { it.id == id } }
    }

    fun change(update: (ResizeChoice) -> ResizeChoice) {
        choiceState.update(update)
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

    private class Made(val data: ByteArray, val format: Format, val notes: List<String>)

    private enum class Format(val extension: String, val type: String, val lossy: Boolean) {
        JPG("jpg", "image/jpeg", true),
        PNG("png", "image/png", false),
        WEBP("webp", "image/webp", true),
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
        val source = ImageDecoder.createSource(context.contentResolver, picture.uri)
        // The decoder turns the picture upright by itself and can bring it to a size while reading it.
        val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            sourceType = info.mimeType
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
            val tooBig = w.toLong() * h > MOST_PIXELS
            if (tooBig) {
                val scale = sqrt(MOST_PIXELS.toDouble() / (w.toLong() * h))
                targetWidth = (w * scale).toInt()
                targetHeight = (h * scale).toInt()
                notes.add("Very large pictures were made smaller to fit in memory.")
            }
            // Read it just large enough to cover the new shape; any spare edge is cut off afterwards.
            val cover = max(targetWidth.toDouble() / width, targetHeight.toDouble() / height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(
                (width * cover).roundToInt().coerceAtLeast(1), (height * cover).roundToInt().coerceAtLeast(1),
            )
        }
        val format = when (wanted.format) {
            NewFormat.JPG -> Format.JPG
            NewFormat.PNG -> Format.PNG
            NewFormat.WEBP -> Format.WEBP
            NewFormat.SAME -> when (sourceType) {
                "image/png" -> Format.PNG
                "image/webp" -> Format.WEBP
                else -> Format.JPG
            }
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
                val next = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true,
                )
                bitmap.recycle()
                bitmap = next
                data = encode(bitmap, format, wanted.quality)
                notes.add("Pictures were given fewer pixels to get under ${wanted.atMost} KB.")
            }
            if (least > 0 && data.size < least) {
                if (format.lossy) {
                    val finer = encode(bitmap, format, 100)
                    if (finer.size > data.size && (most == 0 || finer.size <= most)) data = finer
                }
                data = when (format) {
                    Format.JPG -> PictureSizing.padJpeg(data, least)
                    Format.PNG -> PictureSizing.padPng(data, least)
                    Format.WEBP -> data.also { notes.add("WebP files can’t be grown to a size.") }
                }
            }
            return Made(data, format, notes)
        } finally {
            bitmap.recycle()
        }
    }

    /** [decoded] cut and scaled to exactly [width] by [height], on white where the format has no transparency. */
    private fun fitted(decoded: Bitmap, width: Int, height: Int, format: Format): Bitmap {
        val w = width.coerceAtLeast(1)
        val h = height.coerceAtLeast(1)
        val whiten = format == Format.JPG && decoded.hasAlpha()
        if (decoded.width == w && decoded.height == h && !whiten) return decoded
        val part = PictureSizing.middle(decoded.width, decoded.height, w, h)
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        if (format == Format.JPG) {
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

    private companion object {
        const val MOST_PIXELS = 24_000_000L
        const val LOWEST_QUALITY = 20
    }
}
