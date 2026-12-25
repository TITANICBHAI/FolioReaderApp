package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.doc.pptx.SlidesDocument
import com.tbtechs.folioreader.office.PackageShrink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.math.max
import kotlin.math.roundToInt

enum class SlidePictures(val label: String, val side: Int, val quality: Int, val explanation: String) {
    LIGHT("Light", 2560, 85, "Pictures stay sharp on a large screen. Smallest saving."),
    BALANCED("Medium", 1920, 75, "Good for presenting on an ordinary screen or projector."),
    STRONG("Strong", 1280, 60, "Smallest file. Pictures look soft when shown large."),
    CUSTOM("Custom", 1920, 75, "Choose the picture quality and size yourself."),
}

data class SlidesChoice(
    val pictures: SlidePictures = SlidePictures.BALANCED,
    val quality: Int = SlidePictures.BALANCED.quality,
    /** The longest side a picture may keep, in pixels. */
    val side: Int = SlidePictures.BALANCED.side,
) {
    val usedQuality: Int get() = if (pictures == SlidePictures.CUSTOM) quality else pictures.quality
    val usedSide: Int get() = if (pictures == SlidePictures.CUSTOM) side else pictures.side

    companion object {
        val QUALITIES = 20..95
        val SIDES = 640..4000
    }
}

private const val SLIDES_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

/** The kind of a slide file by its ending, so that the smaller copy stays what it was. */
internal fun slidesType(name: String): String = when (name.substringAfterLast('.').lowercase()) {
    "ppsx" -> "application/vnd.openxmlformats-officedocument.presentationml.slideshow"
    "pptm" -> "application/vnd.ms-powerpoint.presentation.macroEnabled.12"
    "potx" -> "application/vnd.openxmlformats-officedocument.presentationml.template"
    else -> SLIDES_TYPE
}

/** Makes PowerPoint files smaller by re-encoding their pictures. */
class SlidesCompressModel(application: Application) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(SlidesChoice())
    val choice: StateFlow<SlidesChoice> get() = choiceState

    fun change(update: (SlidesChoice) -> SlidesChoice) {
        choiceState.update(update)
    }

    override fun forget() {
        choiceState.value = SlidesChoice()
    }

    override fun inspect(uri: Uri, password: String?): Picked {
        val (name, size) = describeFile(context, uri)
        return when (val result = DocumentOpener.open(context, uri, name)) {
            is OpenResult.Success -> result.document.use { document ->
                if (document is SlidesDocument && !document.isPackage) {
                    Picked.Refused(OLD_FORMAT)
                } else if (document.kind == DocKind.SLIDES) {
                    Picked.Ready(uri, name, size, document.pageCount, null, false)
                } else {
                    Picked.Refused(NOT_SLIDES)
                }
            }
            is OpenResult.PasswordRequired -> Picked.Refused(NOT_SLIDES)
            is OpenResult.Failure -> Picked.Refused(result.message)
        }
    }

    fun compress(name: String) {
        val wanted = choice.value
        start { chosen, progress ->
            withWorkFolder("slides") { folder ->
                val source = File(folder, "source.pptx")
                context.contentResolver.openInputStream(chosen.uri)!!.use { input ->
                    source.outputStream().use { input.copyTo(it) }
                }
                val result = File(folder, "result.pptx")
                result.outputStream().buffered().use { out ->
                    PackageShrink.shrink(
                        source, out,
                        step = { done, total ->
                            progress.stopIfCancelled()
                            progress.report(done, total)
                        },
                    ) { _, data -> smaller(data, wanted.usedSide, wanted.usedQuality) }
                }
                // Open the copy the way the reader would, to be sure no slide was lost.
                val slides = when (val opened = DocumentOpener.open(context, Uri.fromFile(result), chosen.name)) {
                    is OpenResult.Success -> opened.document.use { it.pageCount }
                    else -> -1
                }
                val before = source.length()
                val after = result.length()
                when {
                    slides != chosen.pages -> Work.Failed("The smaller copy didn't open properly, so it wasn't kept.")
                    after > before * 0.97 -> Work.Unchanged(
                        "This file is already compact: there is nothing worth taking out at this strength.",
                    )
                    else -> {
                        progress.stopIfCancelled()
                        Work.Done(publish(result, name, slidesType(chosen.name)), savingNote(before, after))
                    }
                }
            }
        }
    }

    /** [data] re-encoded with at most [side] pixels on its longest side, or null to leave it alone. */
    private fun smaller(data: ByteArray, side: Int, quality: Int): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) return null
        val jpeg = bounds.outMimeType == "image/jpeg"
        val png = bounds.outMimeType == "image/png"
        if (!jpeg && !png) return null
        val long = max(width, height)
        // PNG loses nothing when packed again, so it only shrinks when it has pixels to spare.
        if (png && long <= side) return null

        val options = BitmapFactory.Options().apply {
            var sample = 1
            while (long / (sample * 2) >= side) sample *= 2
            // A picture too large for memory is read at a fraction of its size.
            while (width.toLong() * height / (sample.toLong() * sample) > MOST_PIXELS) sample *= 2
            inSampleSize = sample
        }
        val decoded = try {
            BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return null
        } catch (e: OutOfMemoryError) {
            return null
        }
        var bitmap = decoded
        try {
            val decodedLong = max(bitmap.width, bitmap.height)
            if (decodedLong > side) {
                val scale = side.toDouble() / decodedLong
                bitmap = Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).roundToInt().coerceAtLeast(1),
                    (decoded.height * scale).roundToInt().coerceAtLeast(1),
                    true,
                )
            }
            val out = ByteArrayOutputStream()
            val kind = if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
            if (!bitmap.compress(kind, quality, out)) return null
            val remade = out.toByteArray()
            return if (jpeg) PackageShrink.keepExif(data, remade) else remade
        } finally {
            if (bitmap !== decoded) bitmap.recycle()
            decoded.recycle()
        }
    }

    private companion object {
        const val NOT_SLIDES = "Choose a PowerPoint file (.pptx or .ppsx)."
        const val OLD_FORMAT = "Files ending in .ppt can't be made smaller here. Save it as .pptx first."
        const val MOST_PIXELS = 24_000_000L
    }
}
