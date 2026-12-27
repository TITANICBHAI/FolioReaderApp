package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.data.formatSize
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
    TARGET("Size", 1920, 75, "Folio picks the best quality that fits under the size you type."),
    CUSTOM("Custom", 1920, 75, "Choose the picture quality and size yourself."),
}

data class SlidesChoice(
    val pictures: SlidePictures = SlidePictures.BALANCED,
    val quality: Int = SlidePictures.BALANCED.quality,
    /** The longest side a picture may keep, in pixels. */
    val side: Int = SlidePictures.BALANCED.side,
    /** The size to get under, as typed. */
    val target: String = "",
    val inMegabytes: Boolean = true,
) {
    val targetBytes: Long? get() = bytesOf(target, inMegabytes)

    val ready: Boolean get() = pictures != SlidePictures.TARGET || targetBytes != null

    val usedQuality: Int get() = if (pictures == SlidePictures.CUSTOM) quality else pictures.quality
    val usedSide: Int get() = if (pictures == SlidePictures.CUSTOM) side else pictures.side

    companion object {
        val QUALITIES = 20..95
        val SIDES = 640..4000

        /** What "Size" chooses from, as quality and longest side, gentlest first. */
        val LADDER = listOf(
            90 to 3200, 85 to 2560, 80 to 2200, 75 to 1920, 65 to 1600, 60 to 1280, 50 to 1024, 40 to 800,
            30 to 640, 20 to 480,
        )
    }
}

private const val SLIDES_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
private const val WORD_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

/** The two kinds of Office file that are made smaller the same way. */
enum class OfficeFile(
    val extension: String,
    val kind: DocKind,
    private val plainType: String,
    val wrongFile: String,
    val oldFormat: String,
    /** What a lost page or slide is called. */
    val part: String,
) {
    SLIDES(
        "pptx", DocKind.SLIDES, SLIDES_TYPE,
        "Choose a PowerPoint file (.pptx or .ppsx).",
        "Files ending in .ppt can't be made smaller here. Save it as .pptx first.",
        "slide",
    ),
    WORD(
        "docx", DocKind.WORD, WORD_TYPE,
        "Choose a Word file (.docx).",
        "Files ending in .doc can't be made smaller here. Save it as .docx first.",
        "page",
    );

    /** The kind of a file by its ending, so that the smaller copy stays what it was. */
    fun typeOf(name: String): String = when (name.substringAfterLast('.').lowercase()) {
        "ppsx" -> "application/vnd.openxmlformats-officedocument.presentationml.slideshow"
        "pptm" -> "application/vnd.ms-powerpoint.presentation.macroEnabled.12"
        "potx" -> "application/vnd.openxmlformats-officedocument.presentationml.template"
        "docm" -> "application/vnd.ms-word.document.macroEnabled.12"
        "dotx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.template"
        else -> plainType
    }
}

/** Makes PowerPoint files smaller by re-encoding their pictures. */
class SlidesCompressModel(application: Application) : OfficeCompressModel(application, OfficeFile.SLIDES)

/** Makes Word files smaller the same way. */
class WordCompressModel(application: Application) : OfficeCompressModel(application, OfficeFile.WORD)

/** Makes an Office file smaller by re-encoding its pictures. */
open class OfficeCompressModel(application: Application, private val office: OfficeFile) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(SlidesChoice())
    val choice: StateFlow<SlidesChoice> get() = choiceState

    /** A copy of the chosen file, kept so that each estimate doesn't read it in again. */
    private var copy: File? = null
    private var copyOf: Picked.Ready? = null

    val estimate: StateFlow<Estimate> = estimating(choiceState) { chosen, wanted, check ->
        val source = localCopy(chosen)
        fun predict(quality: Int, side: Int) =
            PackageShrink.estimate(source, check) { _, data -> smaller(data, side, quality) }
        when {
            !wanted.ready -> Estimate.None
            wanted.pictures == SlidePictures.TARGET -> {
                val target = wanted.targetBytes!!
                val ladder = SlidesChoice.LADDER
                val predicted = HashMap<Int, Long>()
                val rung = PictureSizing.gentlestWithin(ladder.size, target) { at ->
                    predicted.getOrPut(at) { predict(ladder[at].first, ladder[at].second) }
                }
                val size = predicted.getOrPut(rung) { predict(ladder[rung].first, ladder[rung].second) }
                val notes = if (size > target) {
                    listOf("It may not get under that: ${formatSize(size)} looks like the smallest.")
                } else {
                    emptyList()
                }
                Estimate.Size(size, true, 0, 0, notes)
            }
            else -> Estimate.Size(predict(wanted.usedQuality, wanted.usedSide), true, 0, 0, emptyList())
        }
    }

    private fun localCopy(chosen: Picked.Ready): File {
        val kept = copy
        if (copyOf === chosen && kept != null && kept.exists()) return kept
        val folder = File(context.cacheDir, "estimate").apply { mkdirs() }
        val file = File(folder, "${office.name.lowercase()}.${office.extension}")
        copyOf = null
        context.contentResolver.openInputStream(chosen.uri)!!.use { input -> file.outputStream().use { input.copyTo(it) } }
        copy = file
        copyOf = chosen
        return file
    }

    private fun dropCopy() {
        copy?.delete()
        copy = null
        copyOf = null
    }

    override fun onCleared() {
        dropCopy()
    }

    fun change(update: (SlidesChoice) -> SlidesChoice) {
        choiceState.update(update)
    }

    override fun forget() {
        choiceState.value = SlidesChoice()
        dropCopy()
    }

    override fun inspect(uri: Uri, password: String?): Picked {
        val (name, size) = describeFile(context, uri)
        return when (val result = DocumentOpener.open(context, uri, name)) {
            is OpenResult.Success -> result.document.use { document ->
                if (document is SlidesDocument && !document.isPackage) {
                    Picked.Refused(if (office == OfficeFile.SLIDES) office.oldFormat else office.wrongFile)
                } else if (document.kind == office.kind) {
                    Picked.Ready(uri, name, size, document.pageCount, null, false)
                } else {
                    Picked.Refused(office.wrongFile)
                }
            }
            is OpenResult.PasswordRequired -> Picked.Refused(office.wrongFile)
            // Old Word files can't be opened at all; say what to do about it for this tool.
            is OpenResult.Failure -> Picked.Refused(
                if (office == OfficeFile.WORD && name.endsWith(".doc", ignoreCase = true)) office.oldFormat else result.message,
            )
        }
    }

    fun compress(name: String) {
        val wanted = choice.value
        if (!wanted.ready) return
        start { chosen, progress ->
            val target = if (wanted.pictures == SlidePictures.TARGET) wanted.targetBytes else null
            if (target != null && chosen.size in 1..target) {
                return@start Work.Unchanged("This file is already under that size, so nothing was saved.")
            }
            withWorkFolder(office.name.lowercase()) { folder ->
                val source = File(folder, "source.${office.extension}")
                context.contentResolver.openInputStream(chosen.uri)!!.use { input ->
                    source.outputStream().use { input.copyTo(it) }
                }
                val result = File(folder, "result.${office.extension}")
                fun shrink(quality: Int, side: Int) = result.outputStream().buffered().use { out ->
                    PackageShrink.shrink(
                        source, out,
                        step = { done, total ->
                            progress.stopIfCancelled()
                            progress.report(done, total)
                        },
                    ) { _, data -> smaller(data, side, quality) }
                }
                if (target == null) {
                    shrink(wanted.usedQuality, wanted.usedSide)
                } else {
                    // Start where the estimate says, then go harsher for as long as the real file is too big.
                    val ladder = SlidesChoice.LADDER
                    var rung = PictureSizing.gentlestWithin(ladder.size, target) { at ->
                        PackageShrink.estimate(source, progress::stopIfCancelled) { _, data ->
                            smaller(data, ladder[at].second, ladder[at].first)
                        }
                    }
                    shrink(ladder[rung].first, ladder[rung].second)
                    while (result.length() > target && rung < ladder.lastIndex) {
                        rung++
                        shrink(ladder[rung].first, ladder[rung].second)
                    }
                }
                // Open the copy the way the reader would, to be sure nothing was lost.
                val count = when (val opened = DocumentOpener.open(context, Uri.fromFile(result), chosen.name)) {
                    is OpenResult.Success -> opened.document.use { it.pageCount }
                    else -> -1
                }
                val before = source.length()
                val after = result.length()
                when {
                    count != chosen.pages -> Work.Failed(
                        "The smaller copy didn't keep every ${office.part}, so it wasn't kept.",
                    )
                    target != null && after > target -> Work.Unchanged(
                        "This file can’t be made that small. The smallest it gets is ${formatSize(after)}, " +
                            "so nothing was saved.",
                    )
                    target == null && after > before * 0.97 -> Work.Unchanged(
                        "This file is already compact: there is nothing worth taking out at this strength.",
                    )
                    else -> {
                        progress.stopIfCancelled()
                        Work.Done(publish(result, name, office.typeOf(chosen.name)), savingNote(before, after))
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
        const val MOST_PIXELS = 24_000_000L
    }
}
