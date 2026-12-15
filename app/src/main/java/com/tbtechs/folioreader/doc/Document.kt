package com.tbtechs.folioreader.doc

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.RectF
import java.io.Closeable
import java.text.BreakIterator

enum class DocKind(val label: String) {
    PDF("PDF"), SLIDES("Slides"), WORD("Document"), TEXT("Text"), IMAGE("Image")
}

class PageLink(val bounds: RectF, val page: Int, val offset: Float, val uri: String?)

/** [offset] is how far down the page the entry points, 0..1, or negative when unknown. */
class OutlineItem(val title: String, val level: Int, val page: Int, val offset: Float, val uri: String? = null)

/**
 * A read-only paginated document. Page sizes are in points. Implementations are thread safe:
 * the viewer renders on one background thread while search and thumbnails use others.
 */
interface Document : Closeable {
    val kind: DocKind
    val pageCount: Int
    fun pageWidth(page: Int): Float
    fun pageHeight(page: Int): Float

    /**
     * Draws the page, scaled to [width] x [height] pixels, into [target], which shows the part of
     * that scaled page starting at ([left], [top]). Returns false if cancelled or failed.
     */
    fun render(page: Int, target: Bitmap, left: Int, top: Int, width: Int, height: Int): Boolean

    /** Asks a render running on another thread to give up. */
    fun cancelRender() {}

    /** Draws the page in points, for printing. PDFs are printed from the file itself instead. */
    fun draw(page: Int, canvas: Canvas) {}

    fun textPage(page: Int): TextPage?
    fun links(page: Int): List<PageLink> = emptyList()
    fun outline(): List<OutlineItem> = emptyList()

    val canCopy: Boolean get() = true
    val canPrint: Boolean get() = true

    /** A short warning about content that cannot be shown. */
    val notice: String? get() = null

    /** Name and value pairs for the file information dialog. */
    fun properties(): List<Pair<String, String>> = emptyList()
}

/** The text of one page, with one box (left, top, right, bottom in points) per UTF-16 unit. */
class TextPage(val text: String, private val boxes: FloatArray) {
    val length: Int get() = text.length

    fun left(i: Int) = boxes[i * 4]
    fun top(i: Int) = boxes[i * 4 + 1]
    fun right(i: Int) = boxes[i * 4 + 2]
    fun bottom(i: Int) = boxes[i * 4 + 3]
    private fun hasBox(i: Int) = right(i) > left(i) && bottom(i) > top(i)

    /** The character under (x, y), or else the nearest one within [reach] points; -1 if none. */
    fun indexAt(x: Float, y: Float, reach: Float): Int {
        var best = -1
        var bestDistance = reach * reach
        for (i in 0 until length) {
            if (!hasBox(i)) continue
            val dx = maxOf(left(i) - x, 0f, x - right(i))
            val dy = maxOf(top(i) - y, 0f, y - bottom(i))
            if (dx == 0f && dy == 0f) return i
            // Prefer characters on the same line over ones above or below.
            val distance = dx * dx + 4f * dy * dy
            if (distance < bestDistance) {
                best = i
                bestDistance = distance
            }
        }
        return best
    }

    /** The word around [index], as a half-open range. */
    fun wordAt(index: Int): IntRange {
        if (index !in 0 until length) return IntRange.EMPTY
        if (!Character.isLetterOrDigit(text[index]) && !Character.isSurrogate(text[index])) return index until index + 1
        val breaker = BreakIterator.getWordInstance()
        breaker.setText(text)
        val end = breaker.following(index).let { if (it == BreakIterator.DONE) length else it }
        val start = breaker.previous().let { if (it == BreakIterator.DONE) 0 else it }
        return start until end
    }

    /** Highlight boxes for characters [from] until [until], merged into one per line. */
    fun rects(from: Int, until: Int): List<RectF> {
        val result = ArrayList<RectF>()
        var current: RectF? = null
        for (i in from.coerceAtLeast(0) until until.coerceAtMost(length)) {
            if (!hasBox(i)) continue
            val line = current
            val middle = (top(i) + bottom(i)) / 2f
            val height = bottom(i) - top(i)
            if (line != null && middle > line.top && middle < line.bottom &&
                left(i) < line.right + height * 2 && right(i) > line.left - height * 2
            ) {
                line.union(left(i), top(i), right(i), bottom(i))
            } else {
                current = RectF(left(i), top(i), right(i), bottom(i)).also(result::add)
            }
        }
        return result
    }

    companion object {
        val EMPTY = TextPage("", FloatArray(0))
    }
}
