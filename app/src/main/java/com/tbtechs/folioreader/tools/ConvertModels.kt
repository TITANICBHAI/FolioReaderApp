package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.doc.TextDocument
import com.tbtechs.folioreader.engine.PdfEdit
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import com.tbtechs.folioreader.pdfkit.PdfReader
import com.tbtechs.folioreader.pdfkit.TakenMask
import com.tbtechs.folioreader.pdfkit.TakenPicture
import com.tbtechs.folioreader.pdfkit.pages
import com.tbtechs.folioreader.pdfkit.picture
import com.tbtechs.folioreader.pdfkit.picturesOn
import com.tbtechs.folioreader.reader.drawPdf
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val NO_COPYING = "Its owner doesn’t allow copying from this PDF."

/** Saves a copy of a password protected PDF that opens without one. */
class UnlockModel(application: Application) : OneFileModel(application) {
    override fun inspect(uri: Uri, password: String?): Picked {
        val found = super.inspect(uri, password)
        if (found !is Picked.Ready) return found
        return when {
            !found.encrypted -> Picked.Refused("This PDF has no password, so there is nothing to remove.")
            // Only someone who knows the password gets to take it off.
            found.password == null -> Picked.Refused(
                "This PDF already opens without a password. Its owner only limits printing or copying, " +
                    "and Folio leaves those limits alone.",
            )
            else -> found
        }
    }

    fun unlockFile(fileName: String) {
        start { chosen, progress ->
            withWorkFolder("unlock") { folder ->
                val plain = File(folder, "result.pdf")
                DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    android.os.ParcelFileDescriptor.open(
                        plain,
                        android.os.ParcelFileDescriptor.MODE_READ_WRITE or
                            android.os.ParcelFileDescriptor.MODE_CREATE or
                            android.os.ParcelFileDescriptor.MODE_TRUNCATE,
                    ).use { PdfTools.savePlain(file, it) }
                }
                progress.stopIfCancelled()
                Work.Done(publish(plain, fileName), "The new copy has no password or restrictions.")
            }
        }
    }
}

enum class PictureFormat(val label: String, val extension: String, val type: String) {
    JPG("JPG", "jpg", "image/jpeg"),
    PNG("PNG", "png", "image/png"),
}

data class PictureChoice(
    val format: PictureFormat = PictureFormat.JPG,
    val dpi: Int = 150,
    val quality: Int = 85,
    /** As typed; see [PageRanges]. */
    val pages: String = "",
    /** Save the pictures placed on the pages rather than the pages themselves. */
    val inside: Boolean = false,
) {
    companion object {
        val RESOLUTIONS = listOf(72, 150, 300)
        val QUALITIES = 10..100
    }
}

/** Saves pages of a PDF as pictures. */
class PagePicturesModel(application: Application) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(PictureChoice())
    val choice: StateFlow<PictureChoice> get() = choiceState

    fun change(update: (PictureChoice) -> PictureChoice) {
        choiceState.update(update)
    }

    /** Draws and packs a few of the chosen pages to say how large all the pictures will be. */
    val estimate: StateFlow<Estimate> = estimating(choiceState) { chosen, wanted, check ->
        val pages = PageRanges.parse(wanted.pages, chosen.pages) ?: return@estimating Estimate.None
        if (wanted.inside) return@estimating insideEstimate(chosen, pages, check)
        val tried = PictureSizing.sample(pages.size, 3)
        var bytes = 0L
        DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
            for (at in tried) {
                check()
                val (bitmap, _) = renderPage(file, pages[at], wanted.dpi)
                try {
                    val out = java.io.ByteArrayOutputStream()
                    bitmap.compress(compressFormat(wanted.format), wanted.quality, out)
                    bytes += out.size()
                } finally {
                    bitmap.recycle()
                }
            }
        }
        val all = bytes / tried.size * pages.size
        val notes = if (pages.size > 1) listOf(countOf(pages.size, "picture")) else emptyList()
        Estimate.Size(all, pages.size > tried.size, 0, 0, notes)
    }

    private fun insideEstimate(chosen: Picked.Ready, pages: IntArray, check: () -> Unit): Estimate =
        withWorkFolder("pictures-look") { folder ->
            DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                PdfEdit.read(file, folder) {
                    val numbers = picturesOnPages(pages, check)
                    var bytes = 0L
                    var tried = 0
                    for (at in PictureSizing.sample(numbers.size, 3)) {
                        check()
                        val made = picture(numbers[at])?.let { packed(it) } ?: continue
                        bytes += made.second.size
                        tried++
                    }
                    if (tried == 0) {
                        Estimate.Impossible(NO_PICTURES)
                    } else {
                        Estimate.Size(
                            bytes / tried * numbers.size, numbers.size > tried, 0, 0,
                            listOf(countOf(numbers.size, "picture") + " found."),
                        )
                    }
                }
            }
        }

    /** Saves the pictures placed on [pages], each as it is stored where that is possible. */
    private fun takeOut(chosen: Picked.Ready, pages: IntArray, name: String, progress: Progress): Work {
        val saved = ArrayList<SavedPdf>()
        var skipped = 0
        var folder: String? = null
        try {
            withWorkFolder("pictures-out") { work ->
                DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    PdfEdit.read(file, work) {
                        val numbers = picturesOnPages(pages) { progress.stopIfCancelled() }
                        folder = if (numbers.size > 1) folderName(name) else null
                        for ((index, number) in numbers.withIndex()) {
                            progress.stopIfCancelled()
                            progress.report(index, numbers.size)
                            val made = try {
                                picture(number)?.let { packed(it) }
                            } catch (e: OutOfMemoryError) {
                                null
                            }
                            if (made == null) {
                                skipped++
                                continue
                            }
                            val fileName = if (folder == null) name else "$name picture ${saved.size + 1}"
                            saved.add(write(fileName, made.first, folder) { it.write(made.second) })
                        }
                    }
                }
            }
            progress.stopIfCancelled()
        } catch (e: Throwable) {
            saved.forEach { context.contentResolver.delete(it.uri, null, null) }
            throw e
        }
        if (saved.isEmpty()) return Work.Failed(NO_PICTURES)
        val note = if (skipped > 0) {
            countOf(skipped, "picture") + " of a kind Folio can’t take out " +
                (if (skipped == 1) "was" else "were") + " left behind."
        } else {
            null
        }
        val into = folder
        return if (into == null) {
            Work.Done(saved.single(), note)
        } else {
            Work.SavedMany(saved.size, "${PendingPdf.FOLDER}/$into", note)
        }
    }

    private fun compressFormat(format: PictureFormat) = when (format) {
        PictureFormat.JPG -> Bitmap.CompressFormat.JPEG
        PictureFormat.PNG -> Bitmap.CompressFormat.PNG
    }

    override fun refusal(file: PdfFile): String? = if (file.canCopy) null else NO_COPYING

    fun save(name: String) {
        val wanted = choiceState.value
        start { chosen, progress ->
            val pages = PageRanges.parse(wanted.pages, chosen.pages)
                ?: return@start Work.Failed("Those page numbers can't be read.")
            if (wanted.inside) return@start takeOut(chosen, pages, name, progress)
            val folder = if (pages.size > 1) folderName(name) else null
            val saved = ArrayList<SavedPdf>()
            var reduced = false
            try {
                DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    for ((index, page) in pages.withIndex()) {
                        progress.stopIfCancelled()
                        progress.report(index, pages.size)
                        val (bitmap, smaller) = renderPage(file, page, wanted.dpi)
                        if (smaller) reduced = true
                        try {
                            val fileName = if (folder == null) name else "$name page ${page + 1}"
                            saved.add(
                                write(fileName, wanted.format.type, folder) { out ->
                                    if (!bitmap.compress(compressFormat(wanted.format), wanted.quality, out)) {
                                        throw IOException("The picture can't be written.")
                                    }
                                },
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
                progress.stopIfCancelled()
            } catch (e: Throwable) {
                // Half a set of pages is no use to anyone.
                saved.forEach { context.contentResolver.delete(it.uri, null, null) }
                throw e
            }
            val note = if (reduced) "Very large pages were saved a little smaller than asked." else null
            if (folder == null) {
                Work.Done(saved.single(), note)
            } else {
                Work.SavedMany(saved.size, "${PendingPdf.FOLDER}/$folder", note)
            }
        }
    }
}

private const val NO_PICTURES =
    "There are no pictures inside these pages that can be taken out. Whole pages can still be saved as pictures."

/** Object numbers of the pictures on [pages], each once however often it is drawn. */
private fun PdfReader.picturesOnPages(pages: IntArray, check: () -> Unit): List<Int> {
    val all = pages()
    val found = LinkedHashSet<Int>()
    for (index in pages) {
        check()
        all.getOrNull(index)?.let { found.addAll(picturesOn(it)) }
    }
    return found.toList()
}

/** The picture ready to be saved: its file type and its bytes; null if it can't be taken out. */
private fun packed(picture: TakenPicture): Pair<String, ByteArray>? {
    val bitmap = when (picture) {
        is TakenPicture.Jpeg -> {
            if (picture.mask == null) return "image/jpeg" to picture.data
            masked(picture.data, picture.mask) ?: return "image/jpeg" to picture.data
        }
        is TakenPicture.Dots ->
            Bitmap.createBitmap(picture.argb, picture.width, picture.height, Bitmap.Config.ARGB_8888)
                .apply { setHasAlpha(picture.seeThrough) }
    }
    try {
        val out = java.io.ByteArrayOutputStream()
        if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) return null
        return "image/png" to out.toByteArray()
    } finally {
        bitmap.recycle()
    }
}

/** A JPEG with its see-through parts put back. */
private fun masked(jpeg: ByteArray, mask: TakenMask): Bitmap? {
    val options = BitmapFactory.Options().apply { inMutable = true }
    val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
    val grey = mask.jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size) ?: return null }
    val width = bitmap.width
    val height = bitmap.height
    bitmap.setHasAlpha(true)
    val row = IntArray(width)
    for (y in 0 until height) {
        bitmap.getPixels(row, 0, width, 0, y, width, 1)
        val from = (y.toLong() * mask.height / height).toInt()
        for (x in 0 until width) {
            val at = (x.toLong() * mask.width / width).toInt()
            val alpha = when {
                grey != null -> grey.getPixel(minOf(at, grey.width - 1), minOf(from, grey.height - 1)) and 0xFF
                else -> mask.dots!![from * mask.width + at].toInt() and 0xFF
            }
            row[x] = (row[x] and 0xFFFFFF) or (alpha shl 24)
        }
        bitmap.setPixels(row, 0, width, 0, y, width, 1)
    }
    grey?.recycle()
    return bitmap
}

private const val MAX_PAGE_PIXELS = 20_000_000f

/** A page drawn at [dpi] dots per inch, and whether it had to be made smaller to fit in memory. */
internal fun renderPage(file: PdfFile, page: Int, dpi: Int): Pair<Bitmap, Boolean> {
    var width = file.width(page) * dpi / 72f
    var height = file.height(page) * dpi / 72f
    var reduced = false
    val pixels = width * height
    if (pixels > MAX_PAGE_PIXELS) {
        val scale = sqrt(MAX_PAGE_PIXELS / pixels)
        width *= scale
        height *= scale
        reduced = true
    }
    val bitmap = Bitmap.createBitmap(
        width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888,
    )
    bitmap.eraseColor(Color.WHITE)
    PdfException.check(file.render(page, bitmap, 0, 0, bitmap.width, bitmap.height))
    return bitmap to reduced
}

/** Saves the words of a PDF as a text file. */
class PdfTextModel(application: Application) : OneFileModel(application) {
    override fun refusal(file: PdfFile): String? = if (file.canCopy) null else NO_COPYING

    val estimate: StateFlow<Estimate> = estimating(flowOf(Unit)) { chosen, _, check ->
        val tried = PictureSizing.sample(chosen.pages, 20)
        var bytes = 0L
        DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
            for (page in tried) {
                check()
                val words = plainText(file.textPage(page)?.text.orEmpty())
                if (words.isNotEmpty()) bytes += words.toByteArray(Charsets.UTF_8).size + 2
            }
        }
        if (bytes == 0L) {
            Estimate.Impossible("No text found. These pages are probably pictures.")
        } else {
            Estimate.Size(bytes * chosen.pages / tried.size, chosen.pages > tried.size, 0, 0, emptyList())
        }
    }

    fun extract(fileName: String) {
        start { chosen, progress ->
            val text = StringBuilder()
            var empty = 0
            DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                for (page in 0 until file.pageCount) {
                    progress.stopIfCancelled()
                    progress.report(page, file.pageCount)
                    val words = plainText(file.textPage(page)?.text.orEmpty())
                    if (words.isEmpty()) {
                        empty++
                    } else {
                        if (text.isNotEmpty()) text.append("\n\n")
                        text.append(words)
                    }
                }
            }
            if (text.isEmpty()) {
                Work.Unchanged(
                    "This PDF holds no text that can be taken out. Its pages are probably scans or photos, " +
                        "and Folio can't read words from pictures.",
                )
            } else {
                text.append('\n')
                val saved = write(fileName, TEXT_TYPE) { it.write(text.toString().toByteArray(Charsets.UTF_8)) }
                val note = if (empty == 0) null else
                    "${countOf(empty, "page")} had no text, probably because they are pictures."
                Work.Done(saved, note)
            }
        }
    }
}

/** Makes a PDF from a file Folio can draw itself: slides or plain text. */
class ToPdfModel(application: Application) : OneFileModel(application) {
    override fun inspect(uri: Uri, password: String?): Picked {
        val (name, size) = describeFile(context, uri)
        return when (val result = DocumentOpener.open(context, uri, name)) {
            is OpenResult.Success -> result.document.use { document: Document ->
                if (document.kind == DocKind.PDF) {
                    Picked.Refused(ALREADY_PDF)
                } else {
                    Picked.Ready(uri, name, size, document.pageCount, null, false)
                }
            }
            is OpenResult.PasswordRequired -> Picked.Refused(ALREADY_PDF)
            is OpenResult.Failure -> Picked.Refused(result.message)
        }
    }

    /** Draws a few pages to say about how large the PDF will be. */
    val estimate: StateFlow<Estimate> = estimating(flowOf(Unit)) { chosen, _, check ->
        when (val result = DocumentOpener.open(context, chosen.uri, chosen.name)) {
            is OpenResult.Success -> result.document.use { document ->
                val tried = PictureSizing.sample(document.pageCount, 4)
                val counter = CountingStream()
                drawPdf(document, counter, stopped = { check(); false }, pages = tried)
                val all = counter.count * document.pageCount / tried.size
                Estimate.Size(all, document.pageCount > tried.size, 0, 0, emptyList())
            }
            else -> Estimate.None
        }
    }

    private val typedState = MutableStateFlow("")

    /** Text typed or pasted into the app, to be made into a PDF. */
    val typed: StateFlow<String> get() = typedState

    fun type(text: String) {
        typedState.value = text.take(MAX_TYPED)
    }

    override fun forget() {
        typedState.value = ""
    }

    /** About how large the typed text would be as a PDF. */
    val typedEstimate: StateFlow<Estimate> = MutableStateFlow<Estimate>(Estimate.None).also { state ->
        viewModelScope.launch {
            typedState.collectLatest { text ->
                if (text.isBlank()) {
                    state.value = Estimate.None
                    return@collectLatest
                }
                delay(600)
                state.value = withContext(Dispatchers.IO) {
                    try {
                        val counter = CountingStream()
                        withTyped(text, "typed-estimate") { document ->
                            drawPdf(document, counter, stopped = { !isActive })
                            Estimate.Size(counter.count, false, 0, 0, listOf(countOf(document.pageCount, "page")))
                        }
                    } catch (e: IOException) {
                        Estimate.None
                    } catch (e: OutOfMemoryError) {
                        Estimate.None
                    }
                }
            }
        }
    }

    private fun <T> withTyped(text: String, folderName: String, use: (Document) -> T): T =
        withWorkFolder(folderName) { folder ->
            val file = File(folder, "typed.txt")
            file.writeText(text, Charsets.UTF_8)
            TextDocument.open(file).use(use)
        }

    fun convertTyped(fileName: String) {
        val text = typedState.value
        if (text.isBlank()) return
        startWork { progress ->
            withTyped(text, "typed") { document ->
                val pdf = File(context.cacheDir, "typed.pdf")
                try {
                    pdf.outputStream().use { out ->
                        drawPdf(document, out, stopped = { progress.cancelled }, progress = progress::report)
                    }
                    progress.stopIfCancelled()
                    Work.Done(publish(pdf, fileName), document.notice)
                } finally {
                    pdf.delete()
                }
            }
        }
    }

    fun convert(fileName: String) {
        start { chosen, progress ->
            when (val result = DocumentOpener.open(context, chosen.uri, chosen.name)) {
                is OpenResult.Success -> result.document.use { document ->
                    withWorkFolder("topdf") { folder ->
                        val pdf = File(folder, "result.pdf")
                        pdf.outputStream().use { out ->
                            drawPdf(document, out, stopped = { progress.cancelled }, progress = progress::report)
                        }
                        progress.stopIfCancelled()
                        Work.Done(publish(pdf, fileName), document.notice)
                    }
                }
                is OpenResult.PasswordRequired -> Work.Failed(ALREADY_PDF)
                is OpenResult.Failure -> Work.Failed(result.message)
            }
        }
    }

    companion object {
        private const val ALREADY_PDF = "This file is already a PDF."

        /** About a hundred pages; a longer text is better chosen as a file. */
        const val MAX_TYPED = 300_000
    }
}

/** Counts the bytes written to it and keeps none of them. */
internal class CountingStream : java.io.OutputStream() {
    var count = 0L
        private set

    override fun write(b: Int) {
        count++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        count += len
    }
}
