package com.tbtechs.folioreader.doc

import android.graphics.Color
import android.graphics.Typeface
import android.text.TextPaint
import com.tbtechs.folioreader.doc.canvas.CanvasDocument
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import com.tbtechs.folioreader.doc.canvas.UNITS
import com.tbtechs.folioreader.doc.canvas.buildLayout
import java.io.File

private const val PAGE_WIDTH = 595f
private const val PAGE_HEIGHT = 842f
private const val MARGIN = 48f
private const val TEXT_SIZE = 11f
private const val MAX_BYTES = 4 * 1024 * 1024
private const val MAX_PARAGRAPH = 4000

/** Plain text laid out on A4 pages. */
class TextDocument private constructor(
    private val paragraphs: List<String>,
    private val pages: List<List<Slice>>,
    private val truncated: Boolean,
    private val encoding: String,
) : CanvasDocument() {
    private class Slice(val paragraph: Int, val firstLine: Int, val endLine: Int, val y: Float)

    override val kind = DocKind.TEXT
    override val pageCount = pages.size
    override fun pageWidth(page: Int) = PAGE_WIDTH
    override fun pageHeight(page: Int) = PAGE_HEIGHT

    override val notice: String?
        get() = if (truncated) "This file is very large; only the first ${MAX_BYTES / (1024 * 1024)} MB are shown." else null

    override fun properties() = listOf("Text encoding" to encoding)

    override fun buildPage(page: Int): CanvasPage {
        val canvasPage = CanvasPage(PAGE_WIDTH, PAGE_HEIGHT)
        val paint = textPaint()
        val width = ((PAGE_WIDTH - 2 * MARGIN) * UNITS).toInt()
        for (slice in pages[page]) {
            val layout = buildLayout(paragraphs[slice.paragraph], paint, width)
            canvasPage.addText(layout, MARGIN * UNITS, slice.y, firstLine = slice.firstLine, endLine = slice.endLine)
        }
        return canvasPage
    }

    companion object {
        fun open(file: File): TextDocument {
            val truncated = file.length() > MAX_BYTES
            val bytes = file.inputStream().use { input ->
                val buffer = ByteArray(minOf(file.length(), MAX_BYTES.toLong()).toInt())
                var read = 0
                while (read < buffer.size) {
                    val n = input.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                buffer.copyOf(read)
            }
            val (text, encoding) = TextDecoder.decode(bytes, truncated)
            val paragraphs = splitParagraphs(text)
            return TextDocument(paragraphs, paginate(paragraphs), truncated, encoding)
        }

        private fun textPaint() = TextPaint(TextPaint.ANTI_ALIAS_FLAG or TextPaint.SUBPIXEL_TEXT_FLAG).apply {
            textSize = TEXT_SIZE * UNITS
            color = Color.rgb(32, 33, 36)
            typeface = Typeface.SANS_SERIF
        }

        private fun splitParagraphs(text: String): List<String> {
            val result = ArrayList<String>()
            for (line in text.replace("\r\n", "\n").replace('\r', '\n').replace("\u0000", "").split('\n')) {
                var rest = line.replace("\t", "    ")
                while (rest.length > MAX_PARAGRAPH) {
                    var cut = rest.lastIndexOf(' ', MAX_PARAGRAPH)
                    if (cut < MAX_PARAGRAPH / 2) cut = MAX_PARAGRAPH
                    if (Character.isHighSurrogate(rest[cut - 1])) cut--
                    result.add(rest.substring(0, cut))
                    rest = rest.substring(cut)
                }
                result.add(rest)
            }
            return result
        }

        private fun paginate(paragraphs: List<String>): List<List<Slice>> {
            val pages = ArrayList<List<Slice>>()
            var page = ArrayList<Slice>()
            val paint = textPaint()
            val width = ((PAGE_WIDTH - 2 * MARGIN) * UNITS).toInt()
            val top = MARGIN * UNITS
            val bottom = (PAGE_HEIGHT - MARGIN) * UNITS
            var y = top
            for ((index, paragraph) in paragraphs.withIndex()) {
                val layout = buildLayout(paragraph, paint, width)
                var line = 0
                while (line < layout.lineCount) {
                    var end = line
                    while (end < layout.lineCount && y + layout.getLineBottom(end) - layout.getLineTop(line) <= bottom) end++
                    if (end == line) {
                        if (page.isNotEmpty()) {
                            pages.add(page)
                            page = ArrayList()
                            y = top
                            continue
                        }
                        end = line + 1
                    }
                    page.add(Slice(index, line, end, y))
                    y += layout.getLineBottom(end - 1) - layout.getLineTop(line)
                    line = end
                }
            }
            if (page.isNotEmpty() || pages.isEmpty()) pages.add(page)
            return pages
        }
    }
}
