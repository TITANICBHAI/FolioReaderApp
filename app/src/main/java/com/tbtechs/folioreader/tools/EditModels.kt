package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfEdit
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import com.tbtechs.folioreader.pdfkit.NumberStyle
import com.tbtechs.folioreader.pdfkit.PdfEncryption
import com.tbtechs.folioreader.pdfkit.PdfLimits
import com.tbtechs.folioreader.pdfkit.Placement
import com.tbtechs.folioreader.pdfkit.StampKind
import com.tbtechs.folioreader.pdfkit.addPicture
import com.tbtechs.folioreader.pdfkit.folioStamps
import com.tbtechs.folioreader.pdfkit.numberPages
import com.tbtechs.folioreader.pdfkit.removeStamps
import com.tbtechs.folioreader.pdfkit.shownHeight
import com.tbtechs.folioreader.pdfkit.shownWidth
import com.tbtechs.folioreader.pdfkit.stampPicture
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.security.SecureRandom
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.hypot

private const val NO_CHANGES = "Its owner doesn’t allow this PDF to be changed."
private const val BAD_PAGES = "Those page numbers can't be read."
private const val PASSWORD_GONE = "The new file has no password."

/** A tool that writes a changed copy of one PDF. */
abstract class PdfEditModel<C>(application: Application, private val initial: C) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(initial)
    val choice: StateFlow<C> get() = choiceState

    fun change(update: (C) -> C) {
        choiceState.update(update)
    }

    override fun refusal(file: PdfFile): String? = if (file.canModify) null else NO_CHANGES

    override fun forget() {
        choiceState.value = initial
    }

    /** Opens the chosen file and passes it on, with an empty folder for temporary files. */
    protected fun <T> withSource(chosen: Picked.Ready, work: (PdfFile, File) -> T): T =
        withWorkFolder("edit") { folder ->
            DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { work(it, folder) }
        }
}

// ------------------------------------------------------------------ page numbers

data class NumberChoice(
    val style: NumberStyle = NumberStyle(),
    /** As typed; see [PageRanges]. */
    val pages: String = "",
)

class PageNumbersModel(application: Application) :
    PdfEditModel<NumberChoice>(application, NumberChoice()) {

    fun add(name: String) {
        val wanted = choice.value
        start { chosen, progress ->
            val pages = PageRanges.parse(wanted.pages, chosen.pages) ?: return@start Work.Failed(BAD_PAGES)
            // Numbers follow the order of the pages in the file, however the range was typed.
            pages.sort()
            withSource(chosen) { file, folder ->
                val result = File(folder, "result.pdf")
                PdfEdit.edit(file, folder, result) { numberPages(pages, wanted.style) }
                progress.stopIfCancelled()
                Work.Done(publish(result, name), if (chosen.encrypted) PASSWORD_GONE else null)
            }
        }
    }
}

// ------------------------------------------------------------------ watermark

enum class MarkColour(val label: String, val rgb: Int) {
    GREY("Grey", 0x606060),
    RED("Red", 0xC0261E),
    BLUE("Blue", 0x1F4FBF),
    BLACK("Black", 0x000000),
}

data class MarkChoice(
    val text: String = "",
    val colour: MarkColour = MarkColour.GREY,
    /** How solid the words are, in percent. */
    val strength: Int = 30,
    /** How wide the words are, in percent of the page. */
    val size: Int = 70,
    val slanted: Boolean = true,
    val pages: String = "",
) {
    companion object {
        val STRENGTHS = 10..100
        val SIZES = 20..100
    }
}

class WatermarkModel(application: Application) : PdfEditModel<MarkChoice>(application, MarkChoice()) {
    fun add(name: String) {
        val wanted = choice.value
        start { chosen, progress ->
            val words = wanted.text.trim()
            if (words.isEmpty()) return@start Work.Failed("Type the words first.")
            val pages = PageRanges.parse(wanted.pages, chosen.pages) ?: return@start Work.Failed(BAD_PAGES)
            val mark = drawWords(words, wanted)
            withSource(chosen) { file, folder ->
                val result = File(folder, "result.pdf")
                PdfEdit.edit(file, folder, result) {
                    val picture = addPicture(mark.width, mark.height, mark.rgb, mark.alpha)
                    stampPicture(pages, picture, StampKind.WATERMARK) { page ->
                        val across = page.shownWidth
                        val up = page.shownHeight
                        val slant = if (wanted.slanted) atan2(up, across) else 0.0
                        val room = if (wanted.slanted) hypot(across, up) * 0.8 else across
                        var width = room * wanted.size / 100.0
                        var height = width * mark.height / mark.width
                        // A short word is not blown up until it covers the whole page.
                        val tallest = minOf(across, up) * 0.25
                        if (height > tallest) {
                            width *= tallest / height
                            height = tallest
                        }
                        Placement(across / 2, up / 2, width, height, Math.toDegrees(slant))
                    }
                }
                progress.stopIfCancelled()
                Work.Done(publish(result, name), if (chosen.encrypted) PASSWORD_GONE else null)
            }
        }
    }

    private class Words(val width: Int, val height: Int, val rgb: ByteArray, val alpha: ByteArray)

    /** The words as a picture, so that any language the phone can show can be used. */
    private fun drawWords(words: String, choice: MarkChoice): Words {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = TEXT_PIXELS
        }
        val long = paint.measureText(words)
        if (long > MAX_PIXELS_WIDE) paint.textSize = TEXT_PIXELS * MAX_PIXELS_WIDE / long
        val metrics = paint.fontMetrics
        val width = ceil(paint.measureText(words)).toInt().coerceAtLeast(1) + 2 * PADDING
        val height = ceil(metrics.bottom - metrics.top).toInt().coerceAtLeast(1) + 2 * PADDING
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            Canvas(bitmap).drawText(words, PADDING.toFloat(), PADDING - metrics.top, paint)
            val row = IntArray(width)
            val alpha = ByteArray(width * height)
            for (y in 0 until height) {
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                for (x in 0 until width) {
                    alpha[y * width + x] = ((row[x] ushr 24) * choice.strength / 100).toByte()
                }
            }
            val rgb = ByteArray(width * height * 3)
            val colour = choice.colour.rgb
            for (i in alpha.indices) {
                rgb[i * 3] = (colour shr 16).toByte()
                rgb[i * 3 + 1] = (colour shr 8).toByte()
                rgb[i * 3 + 2] = colour.toByte()
            }
            return Words(width, height, rgb, alpha)
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val TEXT_PIXELS = 160f
        const val MAX_PIXELS_WIDE = 2400f
        const val PADDING = 8
    }
}

// ------------------------------------------------------------------ taking additions off

val StampKind.label: String
    get() = when (this) {
        StampKind.NUMBERS -> "Page numbers"
        StampKind.WATERMARK -> "Watermark"
        StampKind.SIGNATURE -> "Signature"
        StampKind.PICTURE -> "Watermark or signature from an earlier Folio"
    }

data class RemoveChoice(
    /** What was found in the file, with the number of pages that carry it. */
    val found: Map<StampKind, Int> = emptyMap(),
    /** The kinds to leave on. */
    val leave: Set<StampKind> = emptySet(),
) {
    val removing: Set<StampKind> get() = found.keys - leave
}

class RemoveStampsModel(application: Application) : PdfEditModel<RemoveChoice>(application, RemoveChoice()) {
    override fun inspect(uri: Uri, password: String?): Picked {
        val picked = super.inspect(uri, password)
        if (picked !is Picked.Ready) return picked
        val found = withWorkFolder("look") { folder ->
            DocumentOpener.openPdf(context, uri, picked.name, password).use { file ->
                PdfEdit.read(file, folder) { folioStamps() }
            }
        }
        if (found.isEmpty()) {
            return Picked.Refused(
                "Folio found nothing on this PDF that it can take off. It removes only the page numbers, " +
                    "watermarks and signatures that it added itself.",
            )
        }
        change { RemoveChoice(found) }
        return picked
    }

    fun remove(name: String) {
        val wanted = choice.value.removing
        start { chosen, progress ->
            if (wanted.isEmpty()) return@start Work.Failed("Choose what to take off.")
            withSource(chosen) { file, folder ->
                val result = File(folder, "result.pdf")
                PdfEdit.edit(file, folder, result) { removeStamps(wanted) }
                progress.stopIfCancelled()
                Work.Done(publish(result, name), if (chosen.encrypted) PASSWORD_GONE else null)
            }
        }
    }
}

// ------------------------------------------------------------------ password

data class ProtectChoice(
    val password: String = "",
    val again: String = "",
    val printing: Boolean = true,
    val copying: Boolean = true,
    val changing: Boolean = true,
) {
    /** What is wrong with what was typed, or null when the file can be protected. */
    val problem: String?
        get() = when {
            password.isEmpty() -> "Type a password."
            password.toByteArray(Charsets.UTF_8).size > 127 -> "That password is too long."
            again != password -> "The two passwords are not the same."
            else -> null
        }
}

class ProtectModel(application: Application) : PdfEditModel<ProtectChoice>(application, ProtectChoice()) {
    override fun refusal(file: PdfFile): String? = null

    override fun inspect(uri: Uri, password: String?): Picked {
        val found = super.inspect(uri, password)
        if (found !is Picked.Ready || !found.encrypted || found.password != null) return found
        // Limits set by someone else are not ours to replace.
        return Picked.Refused(
            "This PDF already has limits set by its owner, and Folio leaves those alone.",
        )
    }

    fun protect(name: String) {
        val wanted = choice.value
        start { chosen, progress ->
            wanted.problem?.let { return@start Work.Failed(it) }
            withSource(chosen) { file, folder ->
                val result = File(folder, "result.pdf")
                val owner = ByteArray(24).also { SecureRandom().nextBytes(it) }
                    .joinToString("") { "%02x".format(it) }
                val limits = PdfLimits(wanted.printing, wanted.copying, wanted.changing)
                val lock = PdfEncryption.create(wanted.password, owner, limits)
                // Opening the copy with the password is also the proof that the password works.
                PdfEdit.edit(file, folder, result, lock, wanted.password)
                progress.stopIfCancelled()
                Work.Done(
                    publish(result, name),
                    "Keep the password safe: without it this file can’t be opened, not even by Folio.",
                )
            }
        }
    }
}

// ------------------------------------------------------------------ split

enum class SplitMode(val label: String) {
    RANGES("By ranges"),
    EVERY("Every few pages"),
}

data class SplitChoice(
    val mode: SplitMode = SplitMode.RANGES,
    val ranges: String = "",
    val every: String = "1",
) {
    /** The pages of each new file for a PDF of [count] pages, or what is wrong with the choice. */
    fun parts(count: Int): Result<List<IntArray>> {
        val parts = when (mode) {
            SplitMode.RANGES -> PageRanges.groups(ranges, count)
                ?: return fail(if (ranges.isBlank()) "Type the pages for each new file." else BAD_PAGES)
            SplitMode.EVERY -> {
                val size = every.trim().toIntOrNull()?.takeIf { it > 0 } ?: return fail("Type a number of pages.")
                PageRanges.runs(count, size)
            }
        }
        if (parts.size == 1 && parts[0].size == count) return fail("That would only make a copy of the whole file.")
        if (parts.size > MOST_PARTS) return fail("That makes more than $MOST_PARTS files. Choose bigger parts.")
        return Result.success(parts)
    }

    private fun fail(message: String): Result<List<IntArray>> = Result.failure(IllegalArgumentException(message))

    private companion object {
        const val MOST_PARTS = 200
    }
}

class SplitModel(application: Application) : PdfEditModel<SplitChoice>(application, SplitChoice()) {
    override fun refusal(file: PdfFile): String? = if (file.canAssemble) null else NO_CHANGES

    fun split(name: String) {
        val wanted = choice.value
        start { chosen, progress ->
            val parts = wanted.parts(chosen.pages).getOrElse { return@start Work.Failed(it.message.orEmpty()) }
            val into = folderName(name)
            val saved = ArrayList<SavedPdf>()
            try {
                withSource(chosen) { file, folder ->
                    parts.forEachIndexed { index, pages ->
                        progress.stopIfCancelled()
                        progress.report(index, parts.size)
                        val part = File(folder, "part.pdf")
                        ParcelFileDescriptor.open(
                            part,
                            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or
                                ParcelFileDescriptor.MODE_TRUNCATE,
                        ).use { PdfTools.organize(file, pages, IntArray(pages.size), it, forceNew = true) }
                        val fileName = "$name ${index + 1}"
                        saved.add(write(fileName, PDF_TYPE, into) { out -> part.inputStream().use { it.copyTo(out) } })
                    }
                }
                progress.stopIfCancelled()
            } catch (e: Throwable) {
                // Half of a split file is no use to anyone.
                saved.forEach { context.contentResolver.delete(it.uri, null, null) }
                throw e
            }
            Work.SavedMany(
                saved.size, "${PendingPdf.FOLDER}/$into",
                if (chosen.encrypted) "The new files have no password." else null,
            )
        }
    }
}
