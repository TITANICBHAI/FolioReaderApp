package com.tbtechs.folioreader.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tbtechs.folioreader.doc.exifMatrix
import com.tbtechs.folioreader.doc.exifOrientation
import com.tbtechs.folioreader.engine.ImagePdf
import com.tbtechs.folioreader.engine.PdfException
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.roundToInt

data class ImageOptions(
    val page: PageSize = PageSize.A4,
    val margin: Margin = Margin.SMALL,
    val quality: Quality = Quality.STANDARD,
)

class Picture(val id: Long, val uri: Uri, val name: String, val size: Long)

class ConversionReport(val pages: Int, val skipped: List<String>)

class TooMuchDataException : IOException("These pictures are too large to put into one PDF on this phone.")

/** Turns pictures into PDF pages, one picture in memory at a time. */
object PicturePdf {
    private const val HEAD_BYTES = 256 * 1024

    private class Prepared(val file: File, val width: Int, val height: Int, val orientation: Int)

    /**
     * Writes one page per picture into [output]. Pictures that cannot be read are skipped and
     * reported. Call off the main thread; [shouldStop] is asked between pictures.
     */
    fun convert(
        context: Context,
        pictures: List<Picture>,
        options: ImageOptions,
        /** Opens the file the PDF goes into, once it is known that there is something to write. */
        output: () -> ParcelFileDescriptor,
        budget: Long,
        shouldStop: () -> Boolean,
        onProgress: (done: Int) -> Unit,
    ): ConversionReport {
        val work = File(File(context.cacheDir, "tools"), "pictures")
        work.deleteRecursively()
        work.mkdirs()
        val source = File(work, "source")
        val converted = File(work, "converted.jpg")
        return try {
            ImagePdf().use { pdf ->
                var embedded = 0L
                val skipped = ArrayList<String>()
                pictures.forEachIndexed { index, picture ->
                    if (shouldStop()) throw CancellationException("Stopped")
                    try {
                        copyTo(context, picture.uri, source)
                        val prepared = prepare(source, converted, options.quality)
                        if (prepared == null) {
                            skipped += picture.name
                        } else {
                            embedded += prepared.file.length()
                            if (embedded > budget) throw TooMuchDataException()
                            val place = ImageLayout.place(
                                prepared.width, prepared.height, prepared.orientation, options.page, options.margin,
                            )
                            ParcelFileDescriptor.open(prepared.file, ParcelFileDescriptor.MODE_READ_ONLY).use {
                                pdf.addJpeg(it, place.pageWidth, place.pageHeight, place.matrix)
                            }
                        }
                    } catch (e: PdfException) {
                        if (e.code == PdfException.MEMORY) throw e
                        skipped += picture.name
                    } catch (e: TooMuchDataException) {
                        throw e
                    } catch (e: IOException) {
                        skipped += picture.name
                    } catch (e: SecurityException) {
                        skipped += picture.name
                    } catch (e: OutOfMemoryError) {
                        throw TooMuchDataException()
                    }
                    onProgress(index + 1)
                }
                if (pdf.pageCount == 0) throw IOException("None of these pictures could be read.")
                output().use { pdf.save(it) }
                ConversionReport(pdf.pageCount, skipped)
            }
        } finally {
            work.deleteRecursively()
        }
    }

    /**
     * About how large [convert]'s PDF would be, from preparing a few of the pictures. [check] may throw to stop.
     * Returns the size and whether it is a guess from only some of them.
     */
    fun estimate(context: Context, pictures: List<Picture>, options: ImageOptions, check: () -> Unit): Pair<Long, Boolean> {
        val work = File(File(context.cacheDir, "tools"), "estimate")
        work.mkdirs()
        val source = File(work, "source")
        val converted = File(work, "converted.jpg")
        return try {
            val tried = PictureSizing.sample(pictures.size, 3)
            var made = 0L
            var read = 0L
            var count = 0
            for (at in tried) {
                check()
                val picture = pictures[at]
                try {
                    copyTo(context, picture.uri, source)
                    val prepared = prepare(source, converted, options.quality) ?: continue
                    made += prepared.file.length()
                    read += picture.size.coerceAtLeast(0)
                    count++
                } catch (e: IOException) {
                    // It would be left out of the PDF.
                } catch (e: SecurityException) {
                    // The same.
                }
            }
            if (count == 0) throw IOException("None of these pictures could be read.")
            val total = pictures.sumOf { it.size.coerceAtLeast(0) }
            val data = if (count < pictures.size && read > 0 && total > 0) {
                (made.toDouble() / read * total).toLong()
            } else {
                made / count * pictures.size
            }
            // Each page adds a few hundred bytes around its picture.
            (data + 600L * pictures.size) to (count < pictures.size)
        } finally {
            work.deleteRecursively()
        }
    }

    private fun copyTo(context: Context, uri: Uri, target: File) {
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Can't read the picture.")
        input.use { source -> target.outputStream().use { source.copyTo(it, 64 * 1024) } }
    }

    private fun readHead(file: File): ByteArray {
        val buffer = ByteArray(HEAD_BYTES)
        var read = 0
        file.inputStream().use { input ->
            while (read < buffer.size) {
                val count = input.read(buffer, read, buffer.size - read)
                if (count <= 0) break
                read += count
            }
        }
        return buffer.copyOf(read)
    }

    /**
     * A JPEG that is small enough and in a common format goes in untouched, so its quality and
     * size stay as they were. Everything else is decoded, made upright and written again.
     */
    private fun prepare(source: File, converted: File, quality: Quality): Prepared? {
        val info = Jpeg.probe(readHead(source))
        if (info != null && info.embeddable && maxOf(info.width, info.height) <= quality.maxSide) {
            return Prepared(source, info.width, info.height, exifOrientation(source.path))
        }
        val bitmap = decodeFitting(source.path, quality.maxSide) ?: return null
        val flat = flattened(bitmap)
        try {
            converted.outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, quality.jpeg, it) }
            return Prepared(converted, bitmap.width, bitmap.height, 1)
        } finally {
            if (flat !== bitmap) flat.recycle()
            bitmap.recycle()
        }
    }

    /** JPEG has no transparency; show transparent parts as white paper. */
    private fun flattened(bitmap: Bitmap): Bitmap {
        if (!bitmap.hasAlpha()) return bitmap
        val flat = Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(flat)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(bitmap, 0f, 0f, null)
        return flat
    }

    /** The picture upright and at most [maxSide] pixels on its long side, or null if it cannot be decoded. */
    private fun decodeFitting(path: String, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Let the decoder halve the picture while it stays at least as large as needed, then scale exactly.
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val decoded = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        var result = decoded
        val longSide = maxOf(decoded.width, decoded.height)
        if (longSide > maxSide) {
            val factor = maxSide.toFloat() / longSide
            result = Bitmap.createScaledBitmap(
                decoded,
                maxOf(1, (decoded.width * factor).roundToInt()),
                maxOf(1, (decoded.height * factor).roundToInt()),
                true,
            )
            if (result !== decoded) decoded.recycle()
        }
        val matrix = exifMatrix(exifOrientation(path))
        if (matrix.isIdentity) return result
        val upright = Bitmap.createBitmap(result, 0, 0, result.width, result.height, matrix, true)
        if (upright !== result) result.recycle()
        return upright
    }
}
