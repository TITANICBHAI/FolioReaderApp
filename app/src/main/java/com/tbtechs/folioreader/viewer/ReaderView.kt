package com.tbtechs.folioreader.viewer

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import android.view.ActionMode
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.InputDevice
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.TextPage
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class PageColors { NORMAL, NIGHT, SEPIA }

/** [offset] is how far down the page the top of the screen is, as a fraction of the page. */
data class ReadingPosition(val page: Int, val offset: Float = 0f, val zoom: Float = 1f)

enum class SelectionAction { COPY, SHARE, SEARCH_WEB, SPEAK }

/** A run of characters on one page. */
data class TextMatch(val page: Int, val start: Int, val end: Int)

interface ReaderListener {
    fun onTap()
    fun onPageChanged(page: Int)
    fun onLink(link: PageLink)
    fun onSelection(action: SelectionAction, text: String, truncated: Boolean)
    fun onNoText()
    fun onSelectionChanged(active: Boolean)
}

private const val MAX_ZOOM = 8f
private const val TILE = 512
private const val MAX_SIDE = 4096
private const val MAX_SELECTED = 200_000

/**
 * Shows a [Document]: continuous or page by page, with pinch zoom, text selection, links, search
 * highlights and a fast scroller. All document access happens on a [RenderWorker].
 */
@SuppressLint("ViewConstructor")
class ReaderView(
    context: Context,
    private val document: Document,
    private val listener: ReaderListener,
) : View(context) {

    private val density = resources.displayMetrics.density
    private fun dp(value: Float) = value * density

    private val handler = Handler(Looper.getMainLooper())

    private val pictures = object : LruCache<TileKey, Bitmap>(cacheBudget(context)) {
        override fun sizeOf(key: TileKey, value: Bitmap) = value.allocationByteCount
    }
    private val details = object : LruCache<Int, PageDetails>(160) {
        override fun entryRemoved(evicted: Boolean, key: Int, oldValue: PageDetails, newValue: PageDetails?) {
            if (evicted) worker.forget(key)
        }
    }
    private val worker: RenderWorker = RenderWorker(
        document, pictures,
        onPicture = { postInvalidate() },
        onDetails = { page, found -> handler.post { detailsArrived(page, found) } },
    )

    private var layout: PageLayout? = null
    private var pending: ReadingPosition? = null
    private var zoom = 1f
    private var settledZoom = 1f
    private var previousZoom = 0f
    private var offsetX = 0.0
    private var offsetY = 0.0
    private var insetTop = 0
    private var insetBottom = 0

    var currentPage = 0
        private set

    var mode = LayoutMode.CONTINUOUS
        set(value) {
            if (field == value) return
            val keep = position()
            field = value
            rebuild(keep.copy(zoom = 1f, offset = 0f))
        }

    var pageColors = PageColors.NORMAL
        set(value) {
            field = value
            applyColors()
        }

    /** The colour around the pages, chosen by the app theme. */
    var surroundColor = Color.rgb(227, 228, 232)
        set(value) {
            field = value
            applyColors()
        }

    var accentColor = Color.rgb(61, 90, 254)

    private val picturePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val paperPaint = Paint()
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(13f)
        textAlign = Paint.Align.CENTER
    }
    private var background0 = surroundColor

    private val scroller = OverScroller(context)
    private var flingLastX = 0
    private var flingLastY = 0
    private var animator: ValueAnimator? = null
    private var scaling = false
    private var scaledInGesture = false
    private var flingVelocityX = 0f
    private var edgePull = 0f
    private var startPage = 0

    private var indicatorUntil = 0L
    private var draggingThumb = false
    private var thumbGrab = 0f

    private var matches: Map<Int, List<TextMatch>> = emptyMap()
    private var currentMatch: TextMatch? = null
    private var revealing: TextMatch? = null

    private var selectionStart: TextPoint? = null
    private var selectionEnd: TextPoint? = null
    private var pressed: PagePoint? = null
    private var dragHandle = 0
    private var grabX = 0f
    private var grabY = 0f
    private var dragX = 0f
    private var dragY = 0f
    private var actionMode: ActionMode? = null

    private val touchSlopFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity * 4

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        isSaveEnabled = false
        applyColors()
    }

    private data class TextPoint(val page: Int, val index: Int) : Comparable<TextPoint> {
        override fun compareTo(other: TextPoint) =
            if (page != other.page) page.compareTo(other.page) else index.compareTo(other.index)
    }

    /** A point on a page, in points. */
    private data class PagePoint(val page: Int, val x: Float, val y: Float)

    // ---------------------------------------------------------------- public API

    fun setInsets(top: Int, bottom: Int) {
        if (top == insetTop && bottom == insetBottom) return
        val keep = position()
        insetTop = top
        insetBottom = bottom
        if (layout != null) show(keep)
    }

    fun position(): ReadingPosition {
        val current = layout ?: return pending ?: ReadingPosition(currentPage)
        if (mode == LayoutMode.PAGED) return ReadingPosition(currentPage, 0f, zoom)
        val top = (offsetY + insetTop) / zoom
        val page = current.pageAt(0.0, top)
        val offset = ((top - current.top[page]) / current.height[page]).toFloat()
        return ReadingPosition(page, offset.coerceIn(-1f, 1f), zoom)
    }

    fun restore(position: ReadingPosition) {
        if (layout == null) pending = position else show(position)
    }

    /** Jumps to a page; [offset] is a fraction of its height that should end up near the top. */
    fun goToPage(page: Int, offset: Float = 0f) {
        stopMotion()
        val current = layout
        if (current == null) {
            pending = ReadingPosition(page, offset.coerceAtLeast(0f))
            return
        }
        val target = page.coerceIn(0, current.count - 1)
        val keptZoom = if (mode == LayoutMode.PAGED) 1f else zoom
        if (offset > 0f && mode == LayoutMode.CONTINUOUS) {
            show(ReadingPosition(target, offset.coerceAtMost(1f), keptZoom))
            offsetY -= dp(32f)
            clamp()
            moved()
        } else {
            show(ReadingPosition(target, 0f, keptZoom))
        }
        showIndicator()
    }

    fun showMatches(all: Map<Int, List<TextMatch>>, current: TextMatch?) {
        matches = all
        currentMatch = current
        invalidate()
    }

    /** Scrolls so that [match] can be seen. */
    fun reveal(match: TextMatch) {
        val known = details.get(match.page)
        if (known != null) {
            revealing = null
            scrollToMatch(match, known.text)
            return
        }
        revealing = match
        goToPage(match.page)
        requestDetails(match.page)
    }

    fun clearSelection() {
        val had = selectionStart != null
        selectionStart = null
        selectionEnd = null
        dragHandle = 0
        val mode = actionMode
        actionMode = null
        mode?.finish()
        if (had) listener.onSelectionChanged(false)
        invalidate()
    }

    val hasSelection: Boolean get() = selectionStart != null

    fun trimMemory() {
        pictures.evictAll()
        previousZoom = 0f
        invalidate()
    }

    /** Stops background work; [onStopped] runs once the document is no longer being used. */
    fun shutdown(onStopped: () -> Unit) {
        stopMotion()
        handler.removeCallbacksAndMessages(null)
        removeCallbacks(autoScroll)
        clearSelection()
        worker.shutdown()
        Thread {
            worker.join()
            onStopped()
        }.start()
    }

    // ---------------------------------------------------------------- layout

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val current = layout
        if (current == null) {
            rebuild(pending ?: ReadingPosition(currentPage))
            pending = null
        } else if (w != current.viewWidth || (mode == LayoutMode.PAGED && h != current.viewHeight)) {
            rebuild(position().let { it.copy(zoom = if (w != oldw) 1f else it.zoom) })
        } else {
            clamp()
            moved()
        }
    }

    private fun rebuild(position: ReadingPosition) {
        if (width <= 0 || height <= 0 || document.pageCount == 0) {
            layout = null
            pending = position
            return
        }
        stopMotion()
        layout = PageLayout(mode, width, height, document, dp(8f).toDouble())
        previousZoom = 0f
        pictures.evictAll()
        worker.reset()
        show(position)
    }

    private fun minZoom(): Float = if (mode == LayoutMode.CONTINUOUS && width > height) 0.4f else 1f

    private fun show(position: ReadingPosition) {
        val current = layout ?: return
        if (current.count == 0) return
        val page = position.page.coerceIn(0, current.count - 1)
        zoom = position.zoom.coerceIn(minZoom(), MAX_ZOOM)
        currentPage = page
        if (mode == LayoutMode.CONTINUOUS) {
            offsetY = (current.top[page] + position.offset * current.height[page]) * zoom - insetTop
            offsetX = (current.contentWidth * zoom - width) / 2.0
        } else {
            offsetX = (current.left[page] + current.width[page] / 2.0) * zoom - width / 2.0
            offsetY = (current.top[page] + current.height[page] / 2.0) * zoom - height / 2.0
        }
        clamp()
        settle()
        listener.onPageChanged(currentPage)
        describeForAccessibility()
    }

    private fun minOffsetY(current: PageLayout): Double = boundsY(current).first
    private fun maxOffsetY(current: PageLayout): Double = boundsY(current).second

    private fun boundsX(current: PageLayout): Pair<Double, Double> {
        val start: Double
        val size: Double
        if (mode == LayoutMode.PAGED) {
            val page = currentPage.coerceIn(0, current.count - 1)
            start = current.left[page] * zoom
            size = current.width[page] * zoom
        } else {
            start = 0.0
            size = current.contentWidth * zoom
        }
        if (size <= width) {
            val centred = start + (size - width) / 2.0
            return centred to centred
        }
        return start to start + size - width
    }

    private fun boundsY(current: PageLayout): Pair<Double, Double> {
        val start: Double
        val size: Double
        var above = insetTop
        var below = insetBottom
        if (mode == LayoutMode.PAGED) {
            val page = currentPage.coerceIn(0, current.count - 1)
            start = current.top[page] * zoom
            size = current.height[page] * zoom
            // A page that fits is centred on the whole screen; the bars simply lie over it.
            if (size <= height) {
                above = 0
                below = 0
            }
        } else {
            start = 0.0
            size = current.contentHeight * zoom
        }
        val room = height - above - below
        if (size <= room) {
            val centred = start - above - (room - size) / 2.0
            return centred to centred
        }
        return start - above to start + size - height + below
    }

    private fun clamp() {
        val current = layout ?: return
        val x = boundsX(current)
        val y = boundsY(current)
        offsetX = offsetX.coerceIn(x.first, x.second)
        offsetY = offsetY.coerceIn(y.first, y.second)
    }

    /** Called after every change of position. */
    private fun moved() {
        updateCurrentPage()
        actionMode?.invalidateContentRect()
        postInvalidateOnAnimation()
    }

    private fun updateCurrentPage() {
        val current = layout ?: return
        val page = if (mode == LayoutMode.PAGED) {
            ((offsetX + width / 2.0) / zoom / current.viewWidth).toInt().coerceIn(0, current.count - 1)
        } else {
            mostVisiblePage(current)
        }
        if (page != currentPage) {
            currentPage = page
            listener.onPageChanged(page)
            describeForAccessibility()
        }
    }

    private fun mostVisiblePage(current: PageLayout): Int {
        val top = (offsetY + insetTop) / zoom
        val bottom = (offsetY + height - insetBottom) / zoom
        var page = current.pageAt(0.0, top)
        var best = page
        var bestVisible = 0.0
        while (page < current.count && current.top[page] < bottom) {
            val visible = minOf(bottom, current.top[page] + current.height[page]) - maxOf(top, current.top[page])
            if (visible > bestVisible + 1.0) {
                best = page
                bestVisible = visible
            }
            page++
        }
        val atEnd = offsetY >= maxOffsetY(current) - 1.0 && offsetY > minOffsetY(current) + 1.0
        return if (atEnd) current.count - 1 else best
    }

    private fun settle() {
        if (zoom != settledZoom) {
            previousZoom = settledZoom
            settledZoom = zoom
        }
        moved()
    }

    // ---------------------------------------------------------------- drawing

    private fun applyColors() {
        when (pageColors) {
            PageColors.NORMAL -> {
                picturePaint.colorFilter = null
                paperPaint.color = Color.WHITE
                background0 = surroundColor
            }
            PageColors.NIGHT -> {
                // Inverts lightness but keeps hues, then softens to dark grey and light grey.
                picturePaint.colorFilter = ColorMatrixColorFilter(
                    floatArrayOf(
                        0.465f, -1.158f, -0.117f, 0f, 225f,
                        -0.345f, -0.348f, -0.117f, 0f, 225f,
                        -0.345f, -1.158f, 0.693f, 0f, 225f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                paperPaint.color = Color.rgb(18, 18, 18)
                background0 = Color.BLACK
            }
            PageColors.SEPIA -> {
                picturePaint.colorFilter = ColorMatrixColorFilter(
                    floatArrayOf(
                        0.957f, 0f, 0f, 0f, 0f,
                        0f, 0.925f, 0f, 0f, 0f,
                        0f, 0f, 0.847f, 0f, 0f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                )
                paperPaint.color = Color.rgb(244, 236, 216)
                // In the dark theme a light surround would glare around the pages.
                background0 = if (Color.luminance(surroundColor) < 0.2f) {
                    Color.rgb(38, 34, 27)
                } else {
                    Color.rgb(207, 197, 174)
                }
            }
        }
        invalidate()
    }

    /** The page's rectangle on screen, on whole pixels so that tiles stay sharp. */
    private fun screenRect(current: PageLayout, page: Int, into: RectF) {
        val left = (current.left[page] * zoom - offsetX).roundToInt().toFloat()
        val top = (current.top[page] * zoom - offsetY).roundToInt().toFloat()
        into.set(
            left, top,
            left + (current.width[page] * zoom).roundToInt(), top + (current.height[page] * zoom).roundToInt(),
        )
    }

    private fun visiblePages(current: PageLayout): IntRange =
        current.pagesIn(offsetX / zoom, offsetY / zoom, (offsetX + width) / zoom, (offsetY + height) / zoom)

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(background0)
        val current = layout ?: return
        val page = RectF()
        for (index in visiblePages(current)) {
            screenRect(current, index, page)
            canvas.drawRect(page, paperPaint)
            val base = baseJob(current, index)
            val picture = pictures.get(base.key)
            if (picture != null) {
                canvas.drawBitmap(picture, null, page, picturePaint)
            } else if (worker.hasFailed(base.key)) {
                textPaint.color = Color.GRAY
                canvas.drawText("This page can’t be shown", page.centerX(), page.centerY(), textPaint)
            }
            if (previousZoom > 0f && previousZoom != settledZoom) drawTiles(canvas, current, index, page, previousZoom)
            drawTiles(canvas, current, index, page, settledZoom)
            drawHighlights(canvas, current, index, page)
        }
        drawHandles(canvas, current)
        drawScroller(canvas, current)
        excludeFromSystemGestures(current)
        requestWork(current)
    }

    /** Stops the edge "back" swipe from taking over drags of the scroll thumb or a selection handle. */
    private fun excludeFromSystemGestures(current: PageLayout) {
        val areas = ArrayList<Rect>(3)
        if (hasThumb(current) && (draggingThumb || SystemClock.uptimeMillis() < indicatorUntil)) {
            val y = thumbY(current).toInt()
            areas.add(Rect(width - dp(32f).toInt(), y - dp(12f).toInt(), width, y + dp(60f).toInt()))
        }
        if (selectionStart != null) {
            val reach = dp(24f).toInt()
            for (start in booleanArrayOf(true, false)) {
                val (x, y, _) = handleAnchor(current, start) ?: continue
                areas.add(Rect(x.toInt() - reach, y.toInt() - reach, x.toInt() + reach, y.toInt() + reach))
            }
        }
        if (areas != systemGestureExclusionRects) systemGestureExclusionRects = areas
    }

    private fun baseSize(current: PageLayout, page: Int): Pair<Int, Int> {
        var w = current.width[page]
        var h = current.height[page]
        val limit = 2.0 * width * height
        if (w * h > limit) {
            val factor = sqrt(limit / (w * h))
            w *= factor
            h *= factor
        }
        val side = maxOf(w, h)
        if (side > MAX_SIDE) {
            w *= MAX_SIDE / side
            h *= MAX_SIDE / side
        }
        return w.roundToInt().coerceAtLeast(1) to h.roundToInt().coerceAtLeast(1)
    }

    private fun baseJob(current: PageLayout, page: Int): Job.Picture {
        val (w, h) = baseSize(current, page)
        return Job.Picture(TileKey(page, 0, w, h), w, h, 0, 0, w, h)
    }

    private fun needsTiles(current: PageLayout, page: Int, atZoom: Float) =
        current.width[page] * atZoom > baseSize(current, page).first * 1.05

    /** Calls [action] for each tile of the page that is on screen, at tile zoom [atZoom]. */
    private inline fun forTiles(
        current: PageLayout, page: Int, atZoom: Float,
        action: (column: Int, row: Int, tileWidth: Int, tileHeight: Int, pageWidth: Int, pageHeight: Int) -> Unit,
    ) {
        if (!needsTiles(current, page, atZoom)) return
        val pageWidth = (current.width[page] * atZoom).roundToInt()
        val pageHeight = (current.height[page] * atZoom).roundToInt()
        // The visible part of the page, in pixels at the tile zoom.
        val x0 = (offsetX / zoom - current.left[page]) * atZoom
        val y0 = (offsetY / zoom - current.top[page]) * atZoom
        val x1 = x0 + width.toDouble() / zoom * atZoom
        val y1 = y0 + height.toDouble() / zoom * atZoom
        if (x1 <= 0 || y1 <= 0 || x0 >= pageWidth || y0 >= pageHeight) return
        val firstColumn = floor(x0.coerceAtLeast(0.0) / TILE).toInt()
        val lastColumn = ceil(x1.coerceAtMost(pageWidth.toDouble()) / TILE).toInt() - 1
        val firstRow = floor(y0.coerceAtLeast(0.0) / TILE).toInt()
        val lastRow = ceil(y1.coerceAtMost(pageHeight.toDouble()) / TILE).toInt() - 1
        for (row in firstRow..lastRow) {
            for (column in firstColumn..lastColumn) {
                val w = minOf(TILE, pageWidth - column * TILE)
                val h = minOf(TILE, pageHeight - row * TILE)
                if (w > 0 && h > 0) action(column, row, w, h, pageWidth, pageHeight)
            }
        }
    }

    private fun zoomKey(value: Float) = (value * 1000f).roundToInt()

    private fun drawTiles(canvas: Canvas, current: PageLayout, page: Int, on: RectF, atZoom: Float) {
        val ratio = zoom / atZoom
        val key = zoomKey(atZoom)
        val target = RectF()
        forTiles(current, page, atZoom) { column, row, w, h, _, _ ->
            val tile = pictures.get(TileKey(page, key, column, row)) ?: return@forTiles
            val left = on.left + column * TILE * ratio
            val top = on.top + row * TILE * ratio
            target.set(left, top, left + w * ratio, top + h * ratio)
            canvas.drawBitmap(tile, null, target, picturePaint)
        }
    }

    /** Tells the worker what is worth drawing now, most urgent first, within the cache budget. */
    private fun requestWork(current: PageLayout) {
        val jobs = ArrayList<Job>()
        var budget = (pictures.maxSize() * 0.8).toLong()
        fun add(job: Job.Picture) {
            val bytes = job.width.toLong() * job.height * 4
            if (bytes <= budget) {
                budget -= bytes
                jobs.add(job)
            }
        }
        val visible = visiblePages(current)
        for (page in visible) add(baseJob(current, page))
        if (!scaling && animator == null) {
            val key = zoomKey(settledZoom)
            val tiles = ArrayList<Pair<Float, Job.Picture>>()
            for (page in visible) {
                val left = current.left[page] * settledZoom - offsetX
                val top = current.top[page] * settledZoom - offsetY
                forTiles(current, page, settledZoom) { column, row, w, h, pageWidth, pageHeight ->
                    val dx = (left + column * TILE + w / 2.0 - width / 2.0).toFloat()
                    val dy = (top + row * TILE + h / 2.0 - height / 2.0).toFloat()
                    tiles.add(
                        dx * dx + dy * dy to Job.Picture(
                            TileKey(page, key, column, row), w, h, column * TILE, row * TILE, pageWidth, pageHeight,
                        ),
                    )
                }
            }
            tiles.sortBy { it.first }
            tiles.forEach { add(it.second) }
        }
        for (page in visible) if (details.get(page) == null) jobs.add(Job.Details(page))
        for (page in intArrayOf(visible.last + 1, visible.first - 1)) {
            if (page in 0 until current.count) add(baseJob(current, page))
        }
        worker.want(jobs)
    }

    // ---------------------------------------------------------------- details, highlights

    private fun requestDetails(page: Int) {
        worker.execute {
            val found = PageDetails(document.textPage(page) ?: TextPage.EMPTY, document.links(page))
            handler.post { detailsArrived(page, found) }
        }
    }

    private fun detailsArrived(page: Int, found: PageDetails) {
        details.put(page, found)
        revealing?.takeIf { it.page == page }?.let {
            revealing = null
            scrollToMatch(it, found.text)
        }
        pressed?.takeIf { it.page == page }?.let {
            pressed = null
            selectWord(it, found.text)
        }
        invalidate()
    }

    private fun scrollToMatch(match: TextMatch, text: TextPage) {
        val current = layout ?: return
        val box = text.rects(match.start, match.end).firstOrNull()
        if (box == null) {
            goToPage(match.page)
            return
        }
        stopMotion()
        if (mode == LayoutMode.PAGED && match.page != currentPage) {
            show(ReadingPosition(match.page))
        }
        val scale = current.scale[match.page] * zoom
        val left = current.left[match.page] * zoom + box.left * scale
        val top = current.top[match.page] * zoom + box.top * scale
        val right = left + box.width() * scale
        val bottom = top + box.height() * scale
        // Leave the screen alone when the match is already comfortably in view.
        val visibleX = left >= offsetX && right <= offsetX + width
        val visibleY = top >= offsetY + insetTop && bottom <= offsetY + height - insetBottom - dp(48f)
        if (!visibleX) offsetX = (left + right) / 2.0 - width / 2.0
        if (!visibleY) offsetY = top - insetTop - (height - insetTop - insetBottom) * 0.3
        if (mode == LayoutMode.CONTINUOUS) currentPage = match.page
        clamp()
        moved()
        listener.onPageChanged(currentPage)
    }

    private fun drawHighlights(canvas: Canvas, current: PageLayout, page: Int, on: RectF) {
        val text = details.get(page)?.text ?: return
        val scale = (current.scale[page] * zoom).toFloat()
        fun fill(from: Int, until: Int, color: Int) {
            fillPaint.color = color
            for (box in text.rects(from, until)) {
                canvas.drawRect(
                    on.left + box.left * scale, on.top + box.top * scale,
                    on.left + box.right * scale, on.top + box.bottom * scale, fillPaint,
                )
            }
        }
        matches[page]?.forEach {
            fill(it.start, it.end, if (it == currentMatch) 0x99FF8F00.toInt() else 0x66FFD54F)
        }
        val start = selectionStart
        val end = selectionEnd
        if (start != null && end != null && page in start.page..end.page) {
            fill(
                if (page == start.page) start.index else 0,
                if (page == end.page) end.index else text.length,
                (accentColor and 0x00FFFFFF) or 0x55000000,
            )
        }
    }

    // ---------------------------------------------------------------- selection

    private fun pagePoint(x: Float, y: Float, clampToPage: Boolean): PagePoint? {
        val current = layout ?: return null
        var cx = (offsetX + x) / zoom
        var cy = (offsetY + y) / zoom
        val page = current.pageAt(cx, cy)
        val left = current.left[page]
        val top = current.top[page]
        if (clampToPage) {
            cx = cx.coerceIn(left, left + current.width[page])
            cy = cy.coerceIn(top, top + current.height[page])
        } else if (cx < left || cx > left + current.width[page] || cy < top || cy > top + current.height[page]) {
            return null
        }
        val scale = current.scale[page]
        return PagePoint(page, ((cx - left) / scale).toFloat(), ((cy - top) / scale).toFloat())
    }

    private fun longPress(x: Float, y: Float) {
        val point = pagePoint(x, y, clampToPage = false) ?: return
        clearSelection()
        val known = details.get(point.page)
        if (known != null) {
            selectWord(point, known.text)
        } else {
            pressed = point
            requestDetails(point.page)
        }
    }

    private fun selectWord(point: PagePoint, text: TextPage) {
        val current = layout ?: return
        val reach = (dp(16f) / (current.scale[point.page] * zoom)).toFloat()
        val index = text.indexAt(point.x, point.y, reach)
        if (index < 0) {
            if (text.length == 0) listener.onNoText()
            return
        }
        val word = text.wordAt(index)
        if (word.isEmpty()) return
        selectionStart = TextPoint(point.page, word.first)
        selectionEnd = TextPoint(point.page, word.last + 1)
        listener.onSelectionChanged(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        showActions()
        invalidate()
    }

    /** Where the handle's corner sits on screen: under the first or after the last selected character. */
    private fun handleAnchor(current: PageLayout, start: Boolean): Triple<Float, Float, Float>? {
        val point = (if (start) selectionStart else selectionEnd) ?: return null
        val text = details.get(point.page)?.text ?: return null
        var index = if (start) point.index else point.index - 1
        val step = if (start) 1 else -1
        while (index in 0 until text.length && text.right(index) <= text.left(index)) index += step
        if (index !in 0 until text.length) return null
        val page = RectF()
        screenRect(current, point.page, page)
        val scale = (current.scale[point.page] * zoom).toFloat()
        val x = page.left + (if (start) text.left(index) else text.right(index)) * scale
        val y = page.top + text.bottom(index) * scale
        return Triple(x, y, (text.bottom(index) - text.top(index)) * scale)
    }

    private fun drawHandles(canvas: Canvas, current: PageLayout) {
        if (selectionStart == null) return
        val r = dp(10f)
        fillPaint.color = accentColor
        handleAnchor(current, true)?.let { (x, y, _) ->
            canvas.drawCircle(x - r, y + r, r, fillPaint)
            canvas.drawRect(x - r, y, x, y + r, fillPaint)
        }
        handleAnchor(current, false)?.let { (x, y, _) ->
            canvas.drawCircle(x + r, y + r, r, fillPaint)
            canvas.drawRect(x, y, x + r, y + r, fillPaint)
        }
    }

    private fun startHandleDrag(event: MotionEvent): Boolean {
        val current = layout ?: return false
        if (selectionStart == null) return false
        val r = dp(10f)
        val reach = dp(24f)
        for (start in booleanArrayOf(false, true)) {
            val (x, y, lineHeight) = handleAnchor(current, start) ?: continue
            val cx = if (start) x - r else x + r
            if (abs(event.x - cx) <= reach && abs(event.y - (y + r)) <= reach) {
                dragHandle = if (start) 1 else 2
                grabX = x - event.x
                grabY = y - lineHeight / 2f - event.y
                actionMode?.hide(Long.MAX_VALUE / 2)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
        }
        return false
    }

    private fun dragSelection() {
        val point = pagePoint(dragX + grabX, dragY + grabY, clampToPage = true) ?: return
        val text = details.get(point.page)?.text
        if (text == null) {
            requestDetails(point.page)
            return
        }
        val index = text.indexAt(point.x, point.y, 100_000f)
        if (index < 0) return
        val start = selectionStart ?: return
        val end = selectionEnd ?: return
        val here = TextPoint(point.page, index)
        val after = TextPoint(point.page, index + 1)
        if (dragHandle == 1) {
            if (here < end) {
                selectionStart = here
            } else {
                selectionStart = end
                selectionEnd = after
                dragHandle = 2
            }
        } else if (after > start) {
            selectionEnd = after
        } else {
            selectionEnd = start
            selectionStart = here
            dragHandle = 1
        }
        invalidate()
    }

    /** Scrolls while a handle is held near the top or bottom edge. */
    private val autoScroll: Runnable = object : Runnable {
        override fun run() {
            if (dragHandle == 0 || mode != LayoutMode.CONTINUOUS) return
            val edge = dp(48f)
            val step = when {
                dragY < insetTop + edge -> -dp(10f)
                dragY > height - insetBottom - edge -> dp(10f)
                else -> 0f
            }
            if (step != 0f) {
                offsetY += step
                clamp()
                moved()
                dragSelection()
            }
            postOnAnimation(this)
        }
    }

    private fun showActions() {
        if (actionMode != null) {
            actionMode?.hide(0)
            actionMode?.invalidateContentRect()
            return
        }
        actionMode = startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                if (document.canCopy) {
                    menu.add(Menu.NONE, 1, 1, android.R.string.copy)
                    menu.add(Menu.NONE, 2, 2, "Share")
                    menu.add(Menu.NONE, 3, 3, "Search web")
                }
                menu.add(Menu.NONE, 4, 4, "Read aloud")
                menu.add(Menu.NONE, 5, 5, "Select page")
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    1 -> collectSelection(SelectionAction.COPY)
                    2 -> collectSelection(SelectionAction.SHARE)
                    3 -> collectSelection(SelectionAction.SEARCH_WEB)
                    4 -> collectSelection(SelectionAction.SPEAK)
                    5 -> {
                        selectPage()
                        return true
                    }
                }
                clearSelection()
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                // Closing the toolbar (for example with Back) drops the selection too.
                if (actionMode === mode) {
                    actionMode = null
                    clearSelection()
                }
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: Rect) {
                val current = layout
                val start = current?.let { handleAnchor(it, true) }
                val end = current?.let { handleAnchor(it, false) }
                if (start == null && end == null) {
                    outRect.set(0, insetTop, width, insetTop + 1)
                    return
                }
                val top = (start?.let { it.second - it.third } ?: 0f).toInt().coerceIn(0, height)
                val bottom = ((end?.second ?: height.toFloat()) + dp(24f)).toInt().coerceIn(top, height)
                outRect.set(0, top, width, bottom)
            }
        }, ActionMode.TYPE_FLOATING)
    }

    private fun selectPage() {
        val page = selectionStart?.page ?: return
        val text = details.get(page)?.text ?: return
        selectionStart = TextPoint(page, 0)
        selectionEnd = TextPoint(page, text.length)
        actionMode?.invalidateContentRect()
        invalidate()
    }

    private fun collectSelection(action: SelectionAction) {
        val from = selectionStart ?: return
        val to = selectionEnd ?: return
        worker.execute {
            val builder = StringBuilder()
            for (page in from.page..to.page) {
                val text = document.textPage(page) ?: continue
                val start = if (page == from.page) from.index.coerceIn(0, text.length) else 0
                val end = if (page == to.page) to.index.coerceIn(start, text.length) else text.length
                if (builder.isNotEmpty()) builder.append('\n')
                builder.append(text.text, start, end)
                if (builder.length > MAX_SELECTED) break
            }
            val truncated = builder.length > MAX_SELECTED
            if (truncated) builder.setLength(MAX_SELECTED)
            val result = cleanText(builder.toString())
            handler.post { listener.onSelection(action, result, truncated) }
        }
    }

    // ---------------------------------------------------------------- gestures

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            stopMotion()
            startPage = currentPage
            edgePull = 0f
            flingVelocityX = 0f
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            pan(distanceX, distanceY)
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (scaledInGesture) return true
            flingVelocityX = velocityX
            if (mode == LayoutMode.PAGED && zoom <= 1.01f) return true
            flingLastX = 0
            flingLastY = 0
            val far = Int.MAX_VALUE / 2
            scroller.fling(0, 0, -velocityX.toInt(), -velocityY.toInt(), -far, far, -far, far)
            showIndicator()
            postInvalidateOnAnimation()
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            tap(e.x, e.y)
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val target = if (abs(zoom - 1f) > 0.05f) 1f else 2.5f
            animateZoom(target, e.x, e.y)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (!scaledInGesture) longPress(e.x, e.y)
        }
    })

    private val pinch = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            scaling = true
            scaledInGesture = true
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            zoomAround(zoom * detector.scaleFactor, detector.focusX, detector.focusY)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            scaling = false
            settle()
        }
    }).apply { isQuickScaleEnabled = false }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (layout == null) return false
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            requestFocus()
            scaledInGesture = false
            if (startThumbDrag(event)) return true
            if (startHandleDrag(event)) {
                dragX = event.x
                dragY = event.y
                postOnAnimation(autoScroll)
                return true
            }
        }
        if (draggingThumb) {
            dragThumb(event)
            return true
        }
        if (dragHandle != 0) {
            dragX = event.x
            dragY = event.y
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> dragSelection()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragHandle = 0
                    removeCallbacks(autoScroll)
                    showActions()
                }
            }
            return true
        }
        pinch.onTouchEvent(event)
        gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (mode == LayoutMode.PAGED) finishPageDrag()
        }
        return true
    }

    private fun pan(dx: Float, dy: Float) {
        val current = layout ?: return
        val beforeX = offsetX
        if (mode == LayoutMode.PAGED && zoom <= 1.01f) {
            // Drag between pages; the page settles when the finger lifts.
            offsetX = (offsetX + dx).coerceIn(0.0, (current.contentWidth - width).coerceAtLeast(0.0))
        } else {
            offsetX += dx
            offsetY += dy
            clamp()
            if (mode == LayoutMode.PAGED && !scaling) edgePull += dx - (offsetX - beforeX).toFloat()
        }
        actionMode?.hide(ViewConfiguration.getDefaultActionModeHideDuration().toLong())
        showIndicator()
        moved()
    }

    private fun finishPageDrag() {
        val current = layout ?: return
        if (scaledInGesture) {
            if (zoom <= 1.01f) animatePage(currentPage)
            return
        }
        if (zoom <= 1.01f) {
            val position = offsetX / width
            var target = position.roundToInt()
            if (flingVelocityX < -touchSlopFling) target = floor(position).toInt() + 1
            if (flingVelocityX > touchSlopFling) target = ceil(position).toInt() - 1
            target = target.coerceIn(startPage - 1, startPage + 1).coerceIn(0, current.count - 1)
            animatePage(target)
        } else if (abs(edgePull) > width / 4f) {
            val target = currentPage + if (edgePull > 0) 1 else -1
            if (target in 0 until current.count) goToPage(target)
        }
    }

    private fun animatePage(target: Int) {
        val current = layout ?: return
        val from = offsetX
        val to = (current.left[target] + current.width[target] / 2.0) - width / 2.0
        if (abs(to - from) < 1.0) {
            show(ReadingPosition(target))
            return
        }
        runAnimation(220L, { fraction ->
            offsetX = from + (to - from) * fraction
            moved()
        }) {
            show(ReadingPosition(target))
            showIndicator()
        }
    }

    private fun runAnimation(duration: Long, step: (Float) -> Unit, done: () -> Unit) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addUpdateListener { step(it.animatedValue as Float) }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var stopped = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    stopped = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (animator === animation) animator = null
                    if (!stopped) done()
                }
            })
            start()
        }
    }

    private fun stopMotion() {
        scroller.forceFinished(true)
        val running = animator
        animator = null
        running?.cancel()
    }

    override fun computeScroll() {
        if (!scroller.computeScrollOffset()) return
        val dx = scroller.currX - flingLastX
        val dy = scroller.currY - flingLastY
        flingLastX = scroller.currX
        flingLastY = scroller.currY
        val beforeX = offsetX
        val beforeY = offsetY
        offsetX += dx
        offsetY += dy
        clamp()
        if ((dx != 0 || dy != 0) && offsetX == beforeX && offsetY == beforeY) scroller.forceFinished(true)
        showIndicator()
        moved()
    }

    private fun zoomAround(value: Float, focusX: Float, focusY: Float) {
        val target = value.coerceIn(minZoom(), MAX_ZOOM)
        val contentX = (offsetX + focusX) / zoom
        val contentY = (offsetY + focusY) / zoom
        zoom = target
        offsetX = contentX * target - focusX
        offsetY = contentY * target - focusY
        clamp()
        moved()
    }

    private fun animateZoom(target: Float, focusX: Float, focusY: Float) {
        val from = zoom
        val to = target.coerceIn(minZoom(), MAX_ZOOM)
        runAnimation(200L, { fraction -> zoomAround(from + (to - from) * fraction, focusX, focusY) }) { settle() }
    }

    private fun tap(x: Float, y: Float) {
        if (selectionStart != null) {
            clearSelection()
            return
        }
        val current = layout
        val point = pagePoint(x, y, clampToPage = false)
        if (current != null && point != null) {
            val slop = (dp(6f) / (current.scale[point.page] * zoom)).toFloat()
            val link = details.get(point.page)?.links?.firstOrNull {
                point.x >= it.bounds.left - slop && point.x <= it.bounds.right + slop &&
                    point.y >= it.bounds.top - slop && point.y <= it.bounds.bottom + slop
            }
            if (link != null) {
                playSoundEffect(android.view.SoundEffectConstants.CLICK)
                if (link.uri != null) listener.onLink(link) else if (link.page >= 0) goToPage(link.page, link.offset)
                return
            }
        }
        listener.onTap()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val step = height * 0.85f
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> pan(0f, dp(64f))
            KeyEvent.KEYCODE_DPAD_UP -> pan(0f, -dp(64f))
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_SPACE ->
                if (mode == LayoutMode.PAGED) goToPage(currentPage + 1) else pan(0f, step)
            KeyEvent.KEYCODE_PAGE_UP ->
                if (mode == LayoutMode.PAGED) goToPage(currentPage - 1) else pan(0f, -step)
            KeyEvent.KEYCODE_DPAD_RIGHT ->
                if (mode == LayoutMode.PAGED) goToPage(currentPage + 1) else pan(dp(64f), 0f)
            KeyEvent.KEYCODE_DPAD_LEFT ->
                if (mode == LayoutMode.PAGED) goToPage(currentPage - 1) else pan(-dp(64f), 0f)
            KeyEvent.KEYCODE_MOVE_HOME -> goToPage(0)
            KeyEvent.KEYCODE_MOVE_END -> goToPage(document.pageCount - 1)
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_CLASS_POINTER)) {
            val vertical = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            val horizontal = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
            stopMotion()
            if (event.metaState and KeyEvent.META_CTRL_ON != 0) {
                zoomAround(zoom * (1f + vertical * 0.15f), event.x, event.y)
                settle()
            } else if (mode == LayoutMode.PAGED && zoom <= 1.01f) {
                if (vertical != 0f) goToPage(currentPage + if (vertical < 0) 1 else -1)
            } else {
                pan(horizontal * dp(64f), -vertical * dp(64f))
            }
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    // ---------------------------------------------------------------- fast scroller

    private val hideIndicator = Runnable { invalidate() }

    private fun showIndicator() {
        indicatorUntil = SystemClock.uptimeMillis() + 1600
        removeCallbacks(hideIndicator)
        postDelayed(hideIndicator, 1650)
    }

    private fun hasThumb(current: PageLayout) =
        mode == LayoutMode.CONTINUOUS && current.count > 1 && current.contentHeight * zoom > height * 3.0

    private fun thumbTrack(): Pair<Float, Float> = insetTop + dp(8f) to height - insetBottom - dp(56f)

    private fun thumbY(current: PageLayout): Float {
        val (top, bottom) = thumbTrack()
        val range = maxOffsetY(current) - minOffsetY(current)
        val fraction = if (range <= 0) 0f else ((offsetY - minOffsetY(current)) / range).toFloat()
        return top + (bottom - top) * fraction.coerceIn(0f, 1f)
    }

    private fun startThumbDrag(event: MotionEvent): Boolean {
        val current = layout ?: return false
        if (!hasThumb(current) || SystemClock.uptimeMillis() > indicatorUntil) return false
        val y = thumbY(current)
        if (event.x < width - dp(32f) || event.y < y - dp(12f) || event.y > y + dp(60f)) return false
        stopMotion()
        draggingThumb = true
        thumbGrab = event.y - y
        parent?.requestDisallowInterceptTouchEvent(true)
        showIndicator()
        invalidate()
        return true
    }

    private fun dragThumb(event: MotionEvent) {
        val current = layout ?: return
        val (top, bottom) = thumbTrack()
        val fraction = ((event.y - thumbGrab - top) / (bottom - top).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val minimum = minOffsetY(current)
        offsetY = minimum + (maxOffsetY(current) - minimum) * fraction
        showIndicator()
        moved()
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            draggingThumb = false
            invalidate()
        }
    }

    private fun drawScroller(canvas: Canvas, current: PageLayout) {
        if (current.count < 2) return
        val showing = draggingThumb || SystemClock.uptimeMillis() < indicatorUntil
        if (!showing) return
        val label = "${currentPage + 1} / ${current.count}"
        val half = textPaint.measureText(label) / 2f + dp(12f)
        val bubbleX: Float
        val bubbleY: Float
        if (hasThumb(current)) {
            val y = thumbY(current)
            val wide = if (draggingThumb) dp(10f) else dp(6f)
            fillPaint.color = accentColor
            canvas.drawRoundRect(width - wide - dp(3f), y, width - dp(3f), y + dp(48f), wide / 2, wide / 2, fillPaint)
            bubbleX = width - dp(28f) - half
            bubbleY = y + dp(24f)
        } else {
            bubbleX = width / 2f
            bubbleY = height - insetBottom - dp(28f)
        }
        fillPaint.color = 0xCC202124.toInt()
        canvas.drawRoundRect(bubbleX - half, bubbleY - dp(14f), bubbleX + half, bubbleY + dp(14f), dp(14f), dp(14f), fillPaint)
        textPaint.color = Color.WHITE
        canvas.drawText(label, bubbleX, bubbleY + dp(4.5f), textPaint)
    }

    // ---------------------------------------------------------------- accessibility

    private fun describeForAccessibility() {
        val page = currentPage
        val label = "Page ${page + 1} of ${document.pageCount}"
        contentDescription = label
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        if (!manager.isEnabled || !manager.isTouchExplorationEnabled) return
        worker.execute {
            val text = document.textPage(page)?.text.orEmpty().take(4000)
            handler.post { if (currentPage == page) contentDescription = "$label. $text" }
        }
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isScrollable = document.pageCount > 1
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
        AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> {
            goToPage(currentPage + 1)
            true
        }
        AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
            goToPage(currentPage - 1)
            true
        }
        else -> super.performAccessibilityAction(action, arguments)
    }

    private fun cacheBudget(context: Context): Int {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val megabytes = if (manager.isLowRamDevice) 32 else (manager.memoryClass / 3).coerceIn(48, 192)
        return megabytes * 1024 * 1024
    }
}

/** Tidies text taken from a page: joins words hyphenated at line ends and drops invisible marks. */
internal fun cleanText(text: String): String = text
    .replace("\u0002\n", "")
    .replace("\u0002", "")
    .replace("­\n", "")
    .replace("­", "")
    .filter { it != '\u0000' && it != '￾' && it != '￿' }
    .trim()
