package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.office.DocxWriter
import com.tbtechs.folioreader.office.PptxWriter
import com.tbtechs.folioreader.office.TextLine
import com.tbtechs.folioreader.office.paragraphs
import com.tbtechs.folioreader.office.textBoxes
import com.tbtechs.folioreader.office.textLines
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.ByteArrayOutputStream
import java.io.OutputStream

data class OfficeChoice(
    /** Text that can be changed, instead of pictures of the pages. */
    val editable: Boolean = false,
    /** How finely pages are drawn when they go in as pictures. */
    val dpi: Int = 150,
) {
    companion object {
        val DETAILS = listOf(100 to "Small file", 150 to "Good", 220 to "Sharp")
    }
}

enum class OfficeKind(val type: String) { WORD(DOCX_TYPE), SLIDES(PPTX_TYPE) }

/** Makes a Word or PowerPoint file from a PDF, one page or slide for each page. */
abstract class PdfToOfficeModel(application: Application, private val kind: OfficeKind) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(OfficeChoice())
    val choice: StateFlow<OfficeChoice> get() = choiceState

    fun change(update: (OfficeChoice) -> OfficeChoice) {
        choiceState.update(update)
    }

    override fun refusal(file: PdfFile): String? = if (file.canCopy) null else NO_COPYING

    /** Makes the file from a few of the pages, keeping nothing, to say how large the whole one will be. */
    val estimate: StateFlow<Estimate> = estimating(choiceState) { chosen, wanted, check ->
        val tried = PictureSizing.sample(chosen.pages, if (wanted.editable) 20 else 3)
        val counter = CountingStream()
        DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
            build(file, counter, tried, wanted) { check() }
        }
        Estimate.Size(counter.count * chosen.pages / tried.size, chosen.pages > tried.size, 0, 0, emptyList())
    }

    fun convert(fileName: String) {
        val wanted = choiceState.value
        start { chosen, progress ->
            var asPictures = 0
            val saved = DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                val pages = IntArray(file.pageCount) { it }
                write(fileName, kind.type) { out ->
                    asPictures = build(file, out, pages, wanted) { done ->
                        progress.stopIfCancelled()
                        progress.report(done, pages.size)
                    }
                }
            }
            val note = if (!wanted.editable || asPictures == 0) {
                null
            } else {
                "${countOf(asPictures, "page")} had no text, so went in as " +
                    if (asPictures == 1) "a picture." else "pictures."
            }
            Work.Done(saved, note)
        }
    }

    /**
     * Writes [pages] of [file] to [output], calling [next] before each one. Returns how many of them were
     * to be text but held none, and so were put in as pictures.
     */
    private fun build(
        file: PdfFile, output: OutputStream, pages: IntArray, wanted: OfficeChoice, next: (done: Int) -> Unit,
    ): Int {
        val word = if (kind == OfficeKind.WORD) DocxWriter(output) else null
        val slides = if (word == null) PptxWriter(output, file.width(0), file.height(0)) else null
        var withoutText = 0
        for ((done, page) in pages.withIndex()) {
            next(done)
            val width = file.width(page)
            val height = file.height(page)
            val lines: List<TextLine> = if (wanted.editable) file.textPage(page)?.let(::textLines).orEmpty() else emptyList()
            if (lines.isNotEmpty()) {
                word?.textPage(paragraphs(lines, width), width, height, lines.minOf { it.left }, lines.minOf { it.top })
                slides?.textSlide(textBoxes(lines), width, height)
            } else {
                if (wanted.editable) withoutText++
                val jpeg = jpegOf(file, page, wanted.dpi)
                word?.picturePage(jpeg, true, width, height)
                slides?.pictureSlide(jpeg, true, width, height)
            }
        }
        word?.finish()
        slides?.finish()
        return withoutText
    }

    private fun jpegOf(file: PdfFile, page: Int, dpi: Int): ByteArray {
        val (bitmap, _) = renderPage(file, page, dpi)
        try {
            val out = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            return out.toByteArray()
        } finally {
            bitmap.recycle()
        }
    }
}

class PdfToWordModel(application: Application) : PdfToOfficeModel(application, OfficeKind.WORD)

class PdfToSlidesModel(application: Application) : PdfToOfficeModel(application, OfficeKind.SLIDES)
