package com.tbtechs.folioreader.doc.docx

import android.graphics.Paint
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import com.tbtechs.folioreader.doc.canvas.UNITS
import com.tbtechs.folioreader.office.docx.Align
import com.tbtechs.folioreader.office.docx.Block
import com.tbtechs.folioreader.office.docx.Cell
import com.tbtechs.folioreader.office.docx.Line
import com.tbtechs.folioreader.office.docx.Table
import kotlin.math.max

/** Two heights closer than this (in layout units) count as the same place. */
private const val SAME = 0.5f

/**
 * Turns a table into bands. Rows joined by a cell that spans them are set together, and the whole is
 * then cut where no line of any cell would be split, so that a tall row can run over the page.
 */
internal class TableLayout(
    private val flow: (List<Block>, Float) -> List<Band>,
    private val maxHeight: Float,
) {
    /** A line (or other band) of a cell, placed within its group of rows. */
    private class Item(val top: Float, val x: Float, val band: Band)

    private class Box(val cell: Cell, val left: Float, val right: Float, val top: Float, var bottom: Float)

    fun bands(table: Table, columnWidth: Float): List<Band> {
        val widths = columnWidths(table, columnWidth)
        val starts = FloatArray(widths.size + 1)
        for (i in widths.indices) starts[i + 1] = starts[i] + widths[i]
        val total = starts.last()
        val leftmost = table.rows.firstOrNull()?.cells?.firstOrNull()?.marginLeft ?: 0f
        val origin = when (table.align) {
            Align.CENTER -> (columnWidth - total) / 2f
            Align.END -> columnWidth - total
            else -> (table.indent - leftmost) * UNITS
        }

        val result = ArrayList<Band>()
        val header = ArrayList<Band>()
        var headerRows = true
        var first = 0
        while (first < table.rows.size) {
            var end = first + 1
            while (end < table.rows.size && table.rows[end].cells.any { it.merged }) end++
            val bands = group(table, first, end, starts, origin)
            val isHeader = headerRows && (first until end).all { table.rows[it].header }
            if (isHeader) {
                header.addAll(bands)
            } else {
                headerRows = false
                // Repeating a very tall heading would leave no room for anything else.
                if (header.isNotEmpty() && header.sumOf { it.height.toDouble() } < maxHeight / 3f) {
                    val again = ArrayList(header)
                    bands.forEach { it.repeat = again }
                }
                // The heading is never left alone at the foot of a page.
                if (header.isNotEmpty() && result.size == header.size) bands.firstOrNull()?.canBreakBefore = false
            }
            result.addAll(bands)
            first = end
        }
        return result
    }

    private fun columnWidths(table: Table, columnWidth: Float): FloatArray {
        val count = table.columns.size
        val widths = FloatArray(count) { table.columns[it] * UNITS }
        val sum = widths.sum()
        if (sum < UNITS * count) {
            widths.fill(columnWidth / count)
        } else if (sum > columnWidth * 1.06f) {
            val scale = columnWidth / sum
            for (i in widths.indices) widths[i] *= scale
        }
        return widths
    }

    private fun group(table: Table, first: Int, end: Int, starts: FloatArray, origin: Float): List<Band> {
        class Laid(val cell: Cell, val row: Int, var span: Int, val stack: Stack)

        val cells = ArrayList<Laid>()
        for (r in first until end) {
            for (cell in table.rows[r].cells) {
                if (cell.merged) {
                    cells.lastOrNull { it.cell.column == cell.column && it.row + it.span == r - first }?.let { it.span++ }
                    continue
                }
                val width = starts[cell.column + cell.span] - starts[cell.column]
                val inside = max(width - (cell.marginLeft + cell.marginRight) * UNITS, 10f * UNITS)
                cells.add(Laid(cell, r - first, 1, Stack(flow(cell.blocks, inside))))
            }
        }

        val rows = end - first
        val heights = FloatArray(rows)
        for (r in 0 until rows) {
            val row = table.rows[first + r]
            var height = row.height * UNITS
            if (!row.exactHeight || height <= 0f) {
                for (laid in cells) {
                    if (laid.row == r && laid.span == 1) {
                        height = max(height, laid.stack.height + (laid.cell.marginTop + laid.cell.marginBottom) * UNITS)
                    }
                }
            }
            heights[r] = max(height, 2f * UNITS)
        }
        for (laid in cells) {
            if (laid.span < 2) continue
            var have = 0f
            for (r in laid.row until laid.row + laid.span) have += heights[r]
            val need = laid.stack.height + (laid.cell.marginTop + laid.cell.marginBottom) * UNITS
            if (need > have) heights[laid.row + laid.span - 1] += need - have
        }
        val tops = FloatArray(rows + 1)
        for (r in 0 until rows) tops[r + 1] = tops[r] + heights[r]
        val total = tops[rows]

        val items = ArrayList<Item>()
        val boxes = ArrayList<Box>()
        for (laid in cells) {
            val cell = laid.cell
            val top = tops[laid.row]
            val bottom = tops[laid.row + laid.span]
            val left = origin + starts[cell.column]
            boxes.add(Box(cell, left, origin + starts[cell.column + cell.span], top, bottom))
            val free = bottom - top - (cell.marginTop + cell.marginBottom) * UNITS - laid.stack.height
            val offset = cell.marginTop * UNITS + when (cell.verticalAlign) {
                1 -> max(0f, free / 2f)
                2 -> max(0f, free)
                else -> 0f
            }
            val exact = laid.span == 1 && table.rows[first + laid.row].exactHeight && table.rows[first + laid.row].height > 0f
            for ((i, band) in laid.stack.bands.withIndex()) {
                val at = top + offset + laid.stack.tops[i]
                // A row of a fixed height shows only what fits in it.
                if (exact && i > 0 && at + band.height > bottom + SAME) break
                items.add(Item(at, left + cell.marginLeft * UNITS, band))
            }
        }

        val cuts = cuts(items, tops, total)
        val result = ArrayList<Band>(cuts.size)
        for (k in 0 until cuts.size - 1) {
            val from = cuts[k]
            val to = cuts[k + 1]
            val last = k == cuts.size - 2
            val here = items.filter { it.top >= from - SAME && (it.top < to - SAME || last) }
            val visible = boxes.filter { it.bottom > from + SAME && it.top < to - SAME }
            val band = Band(to - from, 0f, true) { page, x, y ->
                shade(page, visible, x, y, from, to)
                for (item in here) item.band.paint(page, x + item.x, y + item.top - from)
                borders(page, visible, x, y, from, to)
            }
            band.notes = here.flatMap { it.band.notes }
            band.bookmarks = here.flatMap { it.band.bookmarks }
            result.add(band)
        }
        return result
    }

    /** The heights at which the group can be cut without going through any line. */
    private fun cuts(items: List<Item>, rowTops: FloatArray, total: Float): FloatArray {
        val sorted = items.sortedBy { it.top }
        val starts = FloatArray(sorted.size) { sorted[it].top }
        val reach = FloatArray(sorted.size)
        var furthest = 0f
        for ((i, item) in sorted.withIndex()) {
            furthest = max(furthest, item.top + item.band.height)
            reach[i] = furthest
        }
        fun safe(y: Float): Boolean {
            var low = 0
            var high = starts.size
            while (low < high) {
                val middle = (low + high) / 2
                if (starts[middle] < y - SAME) low = middle + 1 else high = middle
            }
            return low == 0 || reach[low - 1] <= y + SAME
        }
        val candidates = ArrayList<Float>()
        for (y in rowTops) candidates.add(y)
        for (item in items) candidates.add(item.top + item.band.height)
        candidates.sort()
        val result = ArrayList<Float>()
        result.add(0f)
        for (y in candidates) {
            if (y > result.last() + 4f * UNITS && y < total - 4f * UNITS && safe(y)) result.add(y)
        }
        result.add(total)
        return result.toFloatArray()
    }

    private fun shade(page: CanvasPage, boxes: List<Box>, x: Float, y: Float, from: Float, to: Float) {
        if (boxes.none { it.cell.shade != null }) return
        page.add { canvas ->
            val paint = Paint()
            for (box in boxes) {
                paint.color = box.cell.shade ?: continue
                canvas.drawRect(x + box.left, y + max(box.top, from) - from, x + box.right, y + minOf(box.bottom, to) - from, paint)
            }
        }
    }

    private fun borders(page: CanvasPage, boxes: List<Box>, x: Float, y: Float, from: Float, to: Float) {
        if (boxes.none { it.cell.borders.any }) return
        page.add { canvas ->
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            fun draw(line: Line?, x0: Float, y0: Float, x1: Float, y1: Float) {
                if (line == null) return
                paint.color = line.color
                paint.strokeWidth = line.width * UNITS
                canvas.drawLine(x0, y0, x1, y1, paint)
            }
            for (box in boxes) {
                val left = x + box.left
                val right = x + box.right
                val top = y + max(box.top, from) - from
                val bottom = y + minOf(box.bottom, to) - from
                val borders = box.cell.borders
                draw(borders.left, left, top, left, bottom)
                draw(borders.right, right, top, right, bottom)
                if (box.top >= from - SAME) draw(borders.top, left, top, right, top)
                if (box.bottom <= to + SAME) draw(borders.bottom, left, bottom, right, bottom)
            }
        }
    }
}
