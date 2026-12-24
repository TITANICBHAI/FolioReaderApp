package com.tbtechs.folioreader.doc.docx

import android.graphics.Color
import android.graphics.Paint
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.OutlineItem
import com.tbtechs.folioreader.doc.UnsupportedFileException
import com.tbtechs.folioreader.doc.canvas.CanvasDocument
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import com.tbtechs.folioreader.doc.canvas.UNITS
import com.tbtechs.folioreader.doc.pptx.Pictures
import com.tbtechs.folioreader.office.OpcPackage
import com.tbtechs.folioreader.office.docx.Block
import com.tbtechs.folioreader.office.docx.DocxReader
import com.tbtechs.folioreader.office.docx.WordFile
import java.io.IOException
import kotlin.math.max

private const val MAX_PICTURE_HEIGHT = 650f * UNITS

/** A Word document laid out into pages. */
class WordDocument private constructor(
    private val pkg: OpcPackage,
    private val pictures: Pictures,
    private val file: WordFile,
    private val pages: List<WordPage>,
    private val bookmarks: Map<String, Pair<Int, Float>>,
    private val headings: List<OutlineItem>,
    override val notice: String?,
) : CanvasDocument() {
    override val kind = DocKind.WORD
    override val pageCount: Int get() = pages.size
    override fun pageWidth(page: Int): Float = pages[page].section.setup.width
    override fun pageHeight(page: Int): Float = pages[page].section.setup.height

    override fun outline(): List<OutlineItem> = headings

    override fun properties(): List<Pair<String, String>> = file.properties

    override fun buildPage(page: Int): CanvasPage {
        val laid = pages[page]
        val section = laid.section
        val setup = section.setup
        val canvasPage = CanvasPage(setup.width * UNITS, setup.height * UNITS)
        val setting = Setting(pictures, laid.number, pages.size, bookmarks::get, MAX_PICTURE_HEIGHT)
        val left = setup.left * UNITS
        val textWidth = max((setup.width - setup.left - setup.right) * UNITS, 72f * UNITS)

        fun stack(blocks: List<Block>) = Stack(flow(blocks, textWidth, setting))
        val first = laid.firstOfSection
        stack(if (first) section.firstHeader ?: section.header else section.header)
            .paint(canvasPage, left, setup.headerDistance * UNITS)

        for (item in laid.items) item.band.paint(canvasPage, item.x, item.y)

        if (laid.notes.isNotEmpty()) {
            var y = laid.notesTop
            val line = y + 6f * UNITS
            canvasPage.add { canvas ->
                val paint = Paint()
                paint.color = Color.rgb(0x80, 0x80, 0x80)
                paint.strokeWidth = 0.75f * UNITS
                canvas.drawLine(left, line, left + textWidth / 3f, line, paint)
            }
            y += 12f * UNITS
            for (note in laid.notes) {
                note.paint(canvasPage, left, y)
                y += note.height
            }
        }

        val footer = stack(if (first) section.firstFooter ?: section.footer else section.footer)
        footer.paint(canvasPage, left, (setup.height - setup.footerDistance) * UNITS - footer.height)
        return canvasPage
    }

    @Synchronized
    override fun close() {
        super.close()
        pictures.clear()
        pkg.close()
    }

    companion object {
        /**
         * Opens the document in [pkg], which the result then owns: it is closed with the document, or
         * at once if the document can't be opened.
         */
        fun open(pkg: OpcPackage): WordDocument {
            var opened = false
            try {
                val file = DocxReader.read(pkg)
                val pictures = Pictures(pkg)
                // Filled in after the pages are made; links look bookmarks up when a page is drawn.
                val bookmarks = HashMap<String, Pair<Int, Float>>()
                val paginator = Paginator(Setting(pictures, 1, 1, bookmarks::get, MAX_PICTURE_HEIGHT))
                for (section in file.sections) paginator.add(section)
                val pages = paginator.pages

                val headings = ArrayList<OutlineItem>()
                for ((index, page) in pages.withIndex()) {
                    val height = page.section.setup.height * UNITS
                    for (item in page.items) {
                        val offset = (item.y / height).coerceIn(0f, 1f)
                        for (name in item.band.bookmarks) bookmarks.putIfAbsent(name, index to offset)
                        item.band.heading?.let { (title, level) ->
                            if (headings.size < 2000) headings.add(OutlineItem(title, level, index, offset))
                        }
                    }
                }

                val missing = ArrayList(file.missing)
                if (paginator.cutShort) missing.add("a last part that is left out because the document is so long")
                val notice = if (missing.isEmpty()) null else {
                    val list = if (missing.size == 1) missing[0] else missing.dropLast(1).joinToString(", ") + " and " + missing.last()
                    "This document has $list that can't be shown."
                }
                opened = true
                return WordDocument(pkg, pictures, file, pages, bookmarks, headings, notice)
            } catch (e: IOException) {
                throw UnsupportedFileException(e.message ?: "This document is damaged and can't be opened.")
            } finally {
                if (!opened) pkg.close()
            }
        }
    }
}
