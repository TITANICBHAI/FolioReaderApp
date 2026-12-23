package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import com.tbtechs.folioreader.reader.drawPdf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlin.math.sqrt

private const val NO_COPYING = "Its owner doesn’t allow copying from this PDF."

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

    override fun refusal(file: PdfFile): String? = if (file.canCopy) null else NO_COPYING

    fun save(name: String) {
        val wanted = choiceState.value
        start { chosen, progress ->
            val pages = PageRanges.parse(wanted.pages, chosen.pages)
                ?: return@start Work.Failed("Those page numbers can't be read.")
            val folder = if (pages.size > 1) folderName(name) else null
            val saved = ArrayList<SavedPdf>()
            var reduced = false
            try {
                DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    for ((index, page) in pages.withIndex()) {
                        progress.stopIfCancelled()
                        progress.report(index, pages.size)
                        var width = file.width(page) * wanted.dpi / 72f
                        var height = file.height(page) * wanted.dpi / 72f
                        val pixels = width * height
                        if (pixels > MAX_PIXELS) {
                            val scale = sqrt(MAX_PIXELS / pixels)
                            width *= scale
                            height *= scale
                            reduced = true
                        }
                        val bitmap = Bitmap.createBitmap(
                            width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1),
                            Bitmap.Config.ARGB_8888,
                        )
                        try {
                            bitmap.eraseColor(Color.WHITE)
                            PdfException.check(file.render(page, bitmap, 0, 0, bitmap.width, bitmap.height))
                            val fileName = if (folder == null) name else "$name page ${page + 1}"
                            saved.add(
                                write(fileName, wanted.format.type, folder) { out ->
                                    val format = when (wanted.format) {
                                        PictureFormat.JPG -> Bitmap.CompressFormat.JPEG
                                        PictureFormat.PNG -> Bitmap.CompressFormat.PNG
                                    }
                                    if (!bitmap.compress(format, wanted.quality, out)) {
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

    private companion object {
        const val MAX_PIXELS = 20_000_000f
    }
}

/** Saves the words of a PDF as a text file. */
class PdfTextModel(application: Application) : OneFileModel(application) {
    override fun refusal(file: PdfFile): String? = if (file.canCopy) null else NO_COPYING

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

    private companion object {
        const val ALREADY_PDF = "This file is already a PDF."
    }
}
