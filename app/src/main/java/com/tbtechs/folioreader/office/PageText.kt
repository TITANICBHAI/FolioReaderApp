package com.tbtechs.folioreader.office

import com.tbtechs.folioreader.doc.TextPage
import kotlin.math.abs

/**
 * Turns the letters of a PDF page, which only have positions, back into lines, paragraphs and text boxes.
 * Everything is measured in points from the top left of the page. A PDF does not say where a paragraph
 * starts, so this is read from how the lines sit, and it can be wrong for unusual layouts.
 */

/** One run of text on one line, with nothing far apart in it. */
class TextLine(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    /** The type size, estimated from the height of the letters. */
    val size: Float,
    /** The line ends in the middle of a word that goes on in the next line. */
    val splitsWord: Boolean,
)

/** A paragraph of running text, as a word processor would hold it. */
class TextPara(
    val text: String,
    val size: Float,
    /** How far its first line starts from the left edge of the text on the page. */
    val indent: Float,
    val spaceBefore: Float,
    val centred: Boolean,
    /** Where the pieces after each tab start, from the left edge of the text on the page. */
    val tabs: List<Float>,
    val rightToLeft: Boolean,
)

/** A block of lines that stays where it was, as on a slide. */
class TextBox(
    val lines: List<String>,
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val size: Float,
    /** The distance from the top of one line to the top of the next. */
    val pitch: Float,
    val rightToLeft: Boolean,
)

/** A letter box is a little taller than the type size. */
private const val BOX_TO_SIZE = 1.15f

fun textLines(page: TextPage): List<TextLine> {
    val lines = ArrayList<TextLine>()
    val text = StringBuilder()
    val heights = ArrayList<Float>()
    var left = 0f
    var top = 0f
    var right = 0f
    var bottom = 0f

    fun finish(splitsWord: Boolean = false) {
        val words = text.toString().trim()
        if (words.isNotEmpty() && heights.isNotEmpty()) {
            heights.sort()
            val size = (heights[heights.size / 2] / BOX_TO_SIZE).coerceIn(4f, 200f)
            lines.add(TextLine(words, left, top, right, bottom, size, splitsWord))
        }
        text.setLength(0)
        heights.clear()
    }

    val all = page.text
    for (i in all.indices) {
        val c = all[i]
        when {
            c == '\n' || c == '\r' -> finish()
            // PDFium's marks for a word split with a hyphen at the end of a line.
            c == '\u0002' || c == '\uFFFE' -> if (text.isNotEmpty() && text.last().isLetter()) finish(splitsWord = true)
            c == ' ' || c == '\t' || c == '\u00A0' -> if (text.isNotEmpty() && text.last() != ' ') text.append(' ')
            c < ' ' || c == '\uFFFF' -> Unit
            else -> {
                val l = page.left(i)
                val t = page.top(i)
                val r = page.right(i)
                val b = page.bottom(i)
                if (r <= l || b <= t) {
                    // No box, as for the second half of a pair or a letter PDFium can't place.
                    if (text.isNotEmpty()) text.append(c)
                    continue
                }
                if (heights.isNotEmpty()) {
                    val height = maxOf(b - t, bottom - top)
                    val apart = maxOf(l - right, left - r)
                    val overlap = minOf(b, bottom) - maxOf(t, top)
                    // A jump to another line, or a gap as wide as between columns or table cells.
                    if (overlap <= 0f || apart > maxOf(1.5f * height, 12f)) finish()
                }
                if (heights.isEmpty()) {
                    left = l
                    top = t
                    right = r
                    bottom = b
                } else {
                    left = minOf(left, l)
                    top = minOf(top, t)
                    right = maxOf(right, r)
                    bottom = maxOf(bottom, b)
                }
                heights.add(b - t)
                text.append(c)
            }
        }
    }
    finish()
    return lines
}

/** Whether the first letter that has a direction is read from right to left. */
fun startsRightToLeft(text: String): Boolean {
    for (c in text) {
        when (Character.getDirectionality(c)) {
            Character.DIRECTIONALITY_LEFT_TO_RIGHT -> return false
            Character.DIRECTIONALITY_RIGHT_TO_LEFT, Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC -> return true
        }
    }
    return false
}

private fun sameSize(a: Float, b: Float) = abs(a - b) <= 0.15f * maxOf(a, b)

/** Lines that sit side by side, such as the cells of one row of a table. */
private fun rows(lines: List<TextLine>): List<List<TextLine>> {
    val rows = ArrayList<MutableList<TextLine>>()
    for (line in lines) {
        val row = rows.lastOrNull()
        val beside = row != null && row.last().let { last ->
            val overlap = minOf(line.bottom, last.bottom) - maxOf(line.top, last.top)
            overlap > 0.5f * minOf(line.bottom - line.top, last.bottom - last.top) && line.left >= last.right
        }
        if (beside) row!!.add(line) else rows.add(mutableListOf(line))
    }
    return rows
}

/** Whether [next] carries on the same block of text as [last]. */
private fun follows(last: TextLine, next: TextLine): Boolean {
    val gap = next.top - last.bottom
    return sameSize(last.size, next.size) &&
        gap < 0.8f * last.size && gap > -0.5f * last.size &&
        next.left < last.right && next.right > last.left
}

fun paragraphs(lines: List<TextLine>, pageWidth: Float): List<TextPara> {
    if (lines.isEmpty()) return emptyList()
    val edge = lines.minOf { it.left }
    val byRow = rows(lines)
    val alone = byRow.mapNotNull { it.singleOrNull() }
    val result = ArrayList<TextPara>()
    val text = StringBuilder()
    var first: TextLine? = null
    var last: TextLine? = null
    var space = 0f
    var endOfLast = -1f

    fun finish() {
        val start = first ?: return
        val end = last ?: return
        val middle = (start.left + start.right) / 2
        val centred = abs(middle - pageWidth / 2) < 0.03f * pageWidth &&
            start.left - edge > 0.08f * pageWidth &&
            abs((end.left + end.right) / 2 - pageWidth / 2) < 0.03f * pageWidth
        val rightToLeft = startsRightToLeft(text.toString())
        val indent = if (centred || rightToLeft) 0f else start.left - edge
        result.add(TextPara(text.toString(), start.size, indent, space, centred, emptyList(), rightToLeft))
        endOfLast = end.bottom
        text.setLength(0)
        first = null
        last = null
    }

    fun gapBefore(line: TextLine) = if (endOfLast < 0) 0f else (line.top - endOfLast).coerceIn(0f, 2f * line.size)

    /** Whether [line] runs to the end of its column, as a line does when the text wraps. */
    fun full(line: TextLine): Boolean {
        if (line.right - line.left < 0.3f * pageWidth) return false
        val columnEnd = alone.filter { sameSize(it.size, line.size) && abs(it.left - line.left) < 4f * line.size }
            .maxOf { it.right }
        return line.right >= columnEnd - 4f * line.size
    }

    for (row in byRow) {
        if (row.size > 1) {
            finish()
            val start = row.first()
            val words = row.joinToString("\t") { it.text }
            result.add(
                TextPara(
                    words, start.size, start.left - edge, gapBefore(start), false,
                    row.drop(1).map { it.left - edge }, startsRightToLeft(words),
                ),
            )
            endOfLast = row.maxOf { it.bottom }
            continue
        }
        val line = row.single()
        val before = last
        // The line goes on the paragraph when the one before it was full and this one is not set further in.
        val goesOn = before != null && follows(before, line) && (before.splitsWord || full(before)) &&
            line.left <= before.left + 0.5f * line.size
        if (goesOn) {
            if (!before!!.splitsWord && !text.endsWith("-")) text.append(' ')
            text.append(line.text)
            last = line
        } else {
            finish()
            space = gapBefore(line)
            first = line
            last = line
            text.append(line.text)
        }
    }
    finish()
    return result
}

fun textBoxes(lines: List<TextLine>): List<TextBox> {
    val result = ArrayList<TextBox>()
    val block = ArrayList<TextLine>()

    fun finish() {
        if (block.isEmpty()) return
        val first = block.first()
        val last = block.last()
        val size = first.size
        val pitch = if (block.size > 1) (last.top - first.top) / (block.size - 1) else last.bottom - last.top
        val words = block.map { if (it.splitsWord) it.text + "-" else it.text }
        val left = block.minOf { it.left }
        result.add(
            TextBox(
                words, left, first.top, block.maxOf { it.right } - left, block.maxOf { it.bottom } - first.top,
                size, pitch, startsRightToLeft(words.first()),
            ),
        )
        block.clear()
    }

    for (line in lines) {
        val before = block.lastOrNull()
        // Only lines that start at the same place can share a box, or they would move.
        if (before != null && !(follows(before, line) && line.top > before.top && abs(line.left - block.first().left) < 0.5f * line.size)) {
            finish()
        }
        block.add(line)
    }
    finish()
    return result
}
