package com.tbtechs.folioreader.doc.canvas

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.TextPage

/** Layout units per point. Text is laid out at this scale so integer font metrics stay precise. */
const val UNITS = 10f

/**
 * One page of a non-PDF document as a list of drawing steps, plus the text runs needed for search,
 * selection and copy. [width] and [height] are the page's size in points; the drawing steps work in
 * layout units, [UNITS] to a point.
 */
class CanvasPage(val width: Float, val height: Float, var background: Int = Color.WHITE) {
    private val ops = ArrayList<(Canvas) -> Unit>()
    private val blocks = ArrayList<TextBlock>()
    val links = ArrayList<PageLink>()

    fun add(op: (Canvas) -> Unit) {
        ops.add(op)
    }

    /**
     * Draws lines [firstLine] until [endLine] of [layout] with the first one at ([x], [y]).
     * [matrix] applies a rotation or flip around the block.
     */
    fun addText(
        layout: Layout, x: Float, y: Float, matrix: Matrix? = null,
        firstLine: Int = 0, endLine: Int = layout.lineCount,
    ) {
        if (endLine <= firstLine) return
        val block = TextBlock(layout, x, y, matrix, firstLine, endLine)
        blocks.add(block)
        ops.add(block::draw)
    }

    fun draw(canvas: Canvas) {
        for (op in ops) op(canvas)
    }

    fun textPage(): TextPage {
        val text = StringBuilder()
        val boxes = FloatList()
        for (block in blocks) block.collect(text, boxes)
        // Inline pictures stand in the laid-out text as object characters, which are not words to search,
        // copy or read aloud. A space keeps every letter in step with its box.
        return TextPage(text.toString().replace('\uFFFC', ' '), boxes.toArray())
    }
}

private class TextBlock(
    val layout: Layout, val x: Float, val y: Float, val matrix: Matrix?,
    val firstLine: Int, val endLine: Int,
) {
    fun draw(canvas: Canvas) {
        canvas.save()
        matrix?.let(canvas::concat)
        canvas.translate(x, y - layout.getLineTop(firstLine))
        if (firstLine > 0 || endLine < layout.lineCount) {
            val margin = layout.width.toFloat()
            canvas.clipRect(-margin, layout.getLineTop(firstLine).toFloat(), margin * 2, layout.getLineBottom(endLine - 1).toFloat())
        }
        layout.draw(canvas)
        canvas.restore()
    }

    fun collect(text: StringBuilder, boxes: FloatList) {
        val source = layout.text
        val dy = y - layout.getLineTop(firstLine)
        val box = RectF()
        for (line in firstLine until endLine) {
            val start = layout.getLineStart(line)
            val end = layout.getLineEnd(line)
            val visibleEnd = layout.getLineVisibleEnd(line)
            val top = layout.getLineTop(line).toFloat()
            val bottom = layout.getLineBottom(line).toFloat()
            val lineEdge = if (layout.getParagraphDirection(line) == Layout.DIR_RIGHT_TO_LEFT) {
                layout.getLineLeft(line)
            } else {
                layout.getLineRight(line)
            }
            var previous = if (start < end) layout.getPrimaryHorizontal(start) else 0f
            for (i in start until end) {
                val c = source[i]
                val next = if (i + 1 < visibleEnd) layout.getPrimaryHorizontal(i + 1) else lineEdge
                if (i < visibleEnd && c != '\n') {
                    box.set(minOf(previous, next) + x, top + dy, maxOf(previous, next) + x, bottom + dy)
                    matrix?.mapRect(box)
                } else {
                    box.setEmpty()
                }
                previous = next
                text.append(c)
                boxes.add(box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS)
            }
        }
        if (text.isNotEmpty() && text.last() != '\n') {
            text.append('\n')
            boxes.add(0f, 0f, 0f, 0f)
        }
    }
}

private class FloatList {
    private var data = FloatArray(256)
    private var size = 0

    fun add(a: Float, b: Float, c: Float, d: Float) {
        if (size + 4 > data.size) data = data.copyOf(data.size * 2)
        data[size] = a
        data[size + 1] = b
        data[size + 2] = c
        data[size + 3] = d
        size += 4
    }

    fun toArray(): FloatArray = data.copyOf(size)
}

/** A single-style or spanned paragraph laid out to [width] layout units. */
fun buildLayout(
    text: CharSequence, paint: TextPaint, width: Int,
    alignment: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    justify: Boolean = false, spacingMultiplier: Float = 1f,
): StaticLayout {
    val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(1))
        .setAlignment(alignment)
        .setIncludePad(false)
        .setLineSpacing(0f, spacingMultiplier)
        // Scripts that come from fallback fonts (Hindi, Tamil, Thai) need their own line height.
        .setUseLineSpacingFromFallbacks(true)
    if (justify) builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
    return builder.build()
}
