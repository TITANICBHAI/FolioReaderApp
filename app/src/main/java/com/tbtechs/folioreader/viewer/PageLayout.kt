package com.tbtechs.folioreader.viewer

import com.tbtechs.folioreader.doc.Document

enum class LayoutMode { CONTINUOUS, PAGED }

/**
 * Where every page sits, in pixels at zoom 1. Positions are doubles because a long document at
 * high zoom goes beyond what floats can address precisely.
 */
internal class PageLayout(
    val mode: LayoutMode,
    val viewWidth: Int,
    val viewHeight: Int,
    document: Document,
    private val gap: Double,
) {
    val count = document.pageCount
    val left = DoubleArray(count)
    val top = DoubleArray(count)
    val width = DoubleArray(count)
    val height = DoubleArray(count)

    /** Pixels per point of each page at zoom 1. */
    val scale = DoubleArray(count)

    val contentWidth: Double
    val contentHeight: Double

    init {
        var y = 0.0
        for (i in 0 until count) {
            val w = document.pageWidth(i).toDouble().let { if (it.isFinite() && it >= 1.0) it else 612.0 }
            val rawHeight = document.pageHeight(i).toDouble().let { if (it.isFinite() && it >= 1.0) it else 792.0 }
            // Damaged files can claim absurd shapes; keep every page drawable.
            val h = rawHeight.coerceIn(w / 40.0, w * 40.0)
            if (mode == LayoutMode.CONTINUOUS) {
                scale[i] = viewWidth / w
                left[i] = 0.0
                top[i] = y
                width[i] = viewWidth.toDouble()
                height[i] = h * scale[i]
                y += height[i] + gap
            } else {
                scale[i] = minOf(viewWidth / w, viewHeight / h)
                width[i] = w * scale[i]
                height[i] = h * scale[i]
                left[i] = i.toDouble() * viewWidth + (viewWidth - width[i]) / 2.0
                top[i] = (viewHeight - height[i]) / 2.0
            }
        }
        contentWidth = if (mode == LayoutMode.CONTINUOUS) viewWidth.toDouble() else count.toDouble() * viewWidth
        contentHeight = if (mode == LayoutMode.CONTINUOUS) (y - gap).coerceAtLeast(0.0) else viewHeight.toDouble()
    }

    /** The page holding the content point, or the closest one to it. */
    fun pageAt(x: Double, y: Double): Int {
        if (count == 0) return 0
        if (mode == LayoutMode.PAGED) return (x / viewWidth).toInt().coerceIn(0, count - 1)
        var low = 0
        var high = count - 1
        while (low < high) {
            val middle = (low + high) / 2
            if (y < top[middle] + height[middle] + gap / 2.0) high = middle else low = middle + 1
        }
        return low
    }

    /** Pages that show in the content rectangle. */
    fun pagesIn(x0: Double, y0: Double, x1: Double, y1: Double): IntRange {
        if (count == 0) return IntRange.EMPTY
        return if (mode == LayoutMode.PAGED) {
            val first = (x0 / viewWidth).toInt().coerceIn(0, count - 1)
            val last = ((x1 - 0.5) / viewWidth).toInt().coerceIn(first, count - 1)
            first..last
        } else {
            val first = pageAt(0.0, y0)
            var last = first
            while (last + 1 < count && top[last + 1] < y1) last++
            first..last
        }
    }
}
