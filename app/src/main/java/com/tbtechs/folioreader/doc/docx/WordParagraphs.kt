package com.tbtechs.folioreader.doc.docx

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.ReplacementSpan
import android.text.style.TabStopSpan
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import com.tbtechs.folioreader.doc.canvas.UNITS
import com.tbtechs.folioreader.doc.pptx.Fonts
import com.tbtechs.folioreader.doc.pptx.Pictures
import com.tbtechs.folioreader.office.docx.Align
import com.tbtechs.folioreader.office.docx.BreakPiece
import com.tbtechs.folioreader.office.docx.CharStyle
import com.tbtechs.folioreader.office.docx.ImagePiece
import com.tbtechs.folioreader.office.docx.NotePiece
import com.tbtechs.folioreader.office.docx.PageField
import com.tbtechs.folioreader.office.docx.Paragraph
import com.tbtechs.folioreader.office.docx.Piece
import com.tbtechs.folioreader.office.docx.TabStop
import com.tbtechs.folioreader.office.docx.TextPiece
import com.tbtechs.folioreader.office.docx.WordLink
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val PAINT_FLAGS = TextPaint.ANTI_ALIAS_FLAG or TextPaint.SUBPIXEL_TEXT_FLAG or TextPaint.LINEAR_TEXT_FLAG
private const val DEFAULT_TAB = 36f
private const val LEAST_WIDTH = 72f * UNITS
private const val LINK_COLOR = 0xFF0563C1.toInt()

/**
 * One strip of a page that is never cut in two: a line of text, a slice of a table. Lengths are in
 * layout units. [paint] draws it with its left edge at the column's left edge and its top at y.
 */
internal class Band(
    val height: Float,
    /** Space above, left out at the top of a page. */
    var gap: Float,
    var canBreakBefore: Boolean,
    val paint: (page: CanvasPage, x: Float, y: Float) -> Unit,
) {
    var newPage = false
    var newColumn = false
    var notes: List<Stack> = emptyList()
    var bookmarks: List<String> = emptyList()
    var heading: Pair<String, Int>? = null

    /** The rows to draw again above this band when it starts a page. */
    var repeat: List<Band> = emptyList()
}

/** Bands set one below the other: a header, a note, the inside of a table cell. */
internal class Stack(val bands: List<Band>) {
    /** Where each band starts, the first one's gap left out. */
    val tops = FloatArray(bands.size)
    val height: Float

    init {
        var y = 0f
        for ((i, band) in bands.withIndex()) {
            if (i > 0) y += band.gap
            tops[i] = y
            y += band.height
        }
        height = y
    }

    fun paint(page: CanvasPage, x: Float, y: Float) {
        for ((i, band) in bands.withIndex()) band.paint(page, x, y + tops[i])
    }
}

/** What the layout needs to know beyond the paragraph itself. */
internal class Setting(
    val pictures: Pictures,
    /** The page number to write into page fields. */
    val pageNumber: Int,
    val pageCount: Int,
    /** The page and place a bookmark is at, or null while it isn't known. */
    val bookmark: (String) -> Pair<Int, Float>?,
    /** The tallest a picture may be. */
    val maxHeight: Float,
)

/** Sets the look of a stretch of text. */
private class CharSpan(
    private val face: Typeface,
    private val size: Float,
    private val scaleX: Float,
    private val color: Int,
    private val background: Int?,
    private val underline: Boolean,
    private val strike: Boolean,
    private val shift: Int,
) : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = configure(paint)

    override fun updateDrawState(paint: TextPaint) {
        configure(paint)
        paint.color = color
        if (background != null) paint.bgColor = background
        paint.isUnderlineText = underline
        paint.isStrikeThruText = strike
    }

    private fun configure(paint: TextPaint) {
        paint.typeface = face
        paint.textScaleX = scaleX
        paint.textSize = size
        if (shift != 0) {
            paint.textSize = size * 0.65f
            paint.baselineShift += (if (shift > 0) -size * 0.35f else size * 0.14f).roundToInt()
        }
    }
}

/** A picture in the line, or a grey box where one can't be shown. */
private class PictureSpan(private val pictures: Pictures, private val part: String?, private val width: Float, private val height: Float) : ReplacementSpan() {
    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        if (fm != null) {
            fm.ascent = -height.roundToInt()
            fm.top = fm.ascent
            fm.descent = 0
            fm.bottom = 0
        }
        return ceil(width).toInt()
    }

    override fun draw(canvas: Canvas, text: CharSequence?, start: Int, end: Int, x: Float, top: Int, y: Int, bottom: Int, paint: Paint) {
        val box = RectF(x, y - height, x + width, y.toFloat())
        val side = (max(width, height) / UNITS * 3f).roundToInt().coerceAtLeast(16)
        val bitmap = part?.let { pictures.get(it, side) }
        if (bitmap != null) {
            canvas.drawBitmap(bitmap, null, box, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        } else {
            val grey = Paint()
            grey.color = Color.rgb(0xEC, 0xEC, 0xEC)
            canvas.drawRect(box, grey)
            grey.style = Paint.Style.STROKE
            grey.strokeWidth = UNITS
            grey.color = Color.rgb(0xBD, 0xBD, 0xBD)
            canvas.drawRect(box, grey)
        }
    }
}

/**
 * Line spacing the way Word does it. Android hands the metrics that a span left behind on one line to
 * the next line of the same run of text, which is undone here before the new line is worked out.
 */
private class WordLines(private val multiple: Float, private val exact: Float, private val atLeast: Float, private val textHeight: Float) : LineHeightSpan {
    private var leftDescent = 0
    private var added = 0

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        if (start == 0) added = 0
        if (added != 0 && fm.descent == leftDescent) fm.descent -= added
        added = 0
        val natural = (fm.descent - fm.ascent).toFloat()
        if (natural <= 0f) return
        val wanted = when {
            exact > 0f -> if (natural > exact * 2f) natural else exact
            atLeast > 0f -> max(natural, atLeast)
            // A tall picture is not made taller still by wide line spacing.
            else -> natural + (multiple - 1f) * min(natural, textHeight)
        }
        added = (wanted - natural).roundToInt()
        fm.descent += added
        fm.bottom = max(fm.bottom, fm.descent)
        leftDescent = fm.descent
    }
}

/** A stretch of the laid out text that is a link or carries a footnote. */
private class Mark(val start: Int, val end: Int, val link: WordLink?, val note: NotePiece?)

/** The text of one line of a paragraph as written (up to a line break), with its pictures and marks. */
private class Written(val text: SpannableStringBuilder, val marks: List<Mark>)

internal class ParagraphLayout(private val setting: Setting, private val note: (NotePiece, Float) -> Stack?) {

    private fun paintOf(style: CharStyle): TextPaint {
        val face = Fonts.face(style.font, style.bold, style.italic)
        val paint = TextPaint(PAINT_FLAGS)
        paint.typeface = face.typeface
        paint.textSize = style.size * face.sizeScale * UNITS
        paint.textScaleX = face.scaleX
        paint.color = style.color ?: Color.BLACK
        return paint
    }

    private fun span(out: SpannableStringBuilder, text: String, style: CharStyle, linked: Boolean) {
        if (text.isEmpty()) return
        val face = Fonts.face(style.font, style.bold, style.italic)
        val size = style.size * face.sizeScale * UNITS
        fun add(value: String, at: Float) {
            val from = out.length
            out.append(value)
            out.setSpan(
                CharSpan(
                    face.typeface, at, face.scaleX, style.color ?: if (linked) LINK_COLOR else Color.BLACK,
                    style.background, style.underline, style.strike, style.shift,
                ),
                from, out.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        if (style.caps) {
            add(text.uppercase(), size)
        } else if (style.smallCaps) {
            var i = 0
            while (i < text.length) {
                val small = text[i].isLowerCase()
                var j = i + 1
                while (j < text.length && text[j].isLowerCase() == small) j++
                add(text.substring(i, j).uppercase(), if (small) size * 0.8f else size)
                i = j
            }
        } else {
            add(text, size)
        }
    }

    /** Splits the pieces at line breaks and turns each line into styled text. */
    private fun write(pieces: List<Piece>, width: Float): List<Written> {
        val lines = ArrayList<Written>()
        var text = SpannableStringBuilder()
        var marks = ArrayList<Mark>()
        fun end() {
            lines.add(Written(text, marks))
            text = SpannableStringBuilder()
            marks = ArrayList()
        }
        for (piece in pieces) {
            when (piece) {
                is TextPiece -> {
                    val parts = piece.text.split('\n')
                    for ((i, part) in parts.withIndex()) {
                        if (i > 0) end()
                        val from = text.length
                        span(text, part, piece.style, piece.link != null)
                        if (piece.link != null && text.length > from) marks.add(Mark(from, text.length, piece.link, null))
                    }
                }
                is ImagePiece -> {
                    var w = piece.width * UNITS
                    var h = piece.height * UNITS
                    val room = min(width / max(w, 1f), setting.maxHeight / max(h, 1f))
                    if (room < 1f) {
                        w *= room
                        h *= room
                    }
                    val from = text.length
                    text.append('\uFFFC')
                    text.setSpan(PictureSpan(setting.pictures, piece.part, w, h), from, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                is PageField -> span(text, (if (piece.total) setting.pageCount else setting.pageNumber).toString(), piece.style, false)
                is NotePiece -> {
                    val from = text.length
                    span(text, piece.label, piece.style, false)
                    marks.add(Mark(from, text.length, null, piece))
                }
                is BreakPiece -> {}
            }
        }
        end()
        return lines
    }

    private fun layoutOf(
        text: CharSequence, paint: TextPaint, width: Float, align: Int, rtl: Boolean, first: Float, rest: Float,
    ): StaticLayout {
        val alignment = when (align) {
            Align.CENTER -> Layout.Alignment.ALIGN_CENTER
            Align.END -> Layout.Alignment.ALIGN_OPPOSITE
            else -> Layout.Alignment.ALIGN_NORMAL
        }
        val builder = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.roundToInt().coerceAtLeast(1))
            .setAlignment(alignment)
            .setIncludePad(false)
            .setUseLineSpacingFromFallbacks(true)
            .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.FIRSTSTRONG_LTR)
        if (first > 0f || rest > 0f) {
            val indents = intArrayOf(first.roundToInt(), rest.roundToInt())
            if (rtl) builder.setIndents(null, indents) else builder.setIndents(indents, null)
        }
        if (align == Align.JUSTIFY) builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
        return builder.build()
    }

    /**
     * The bands of [paragraph] set in a column [columnWidth] wide. The first band's gap and breaking
     * rules are left for the caller, which knows what came before.
     */
    fun bands(paragraph: Paragraph, columnWidth: Float): List<Band> {
        // Page and column breaks cut the paragraph into parts that are set one after the other.
        val parts = ArrayList<List<Piece>>()
        val breaks = ArrayList<Boolean>()
        var current = ArrayList<Piece>()
        for (piece in paragraph.pieces) {
            if (piece is BreakPiece) {
                parts.add(current)
                breaks.add(piece.column)
                current = ArrayList()
            } else {
                current.add(piece)
            }
        }
        parts.add(current)

        val result = ArrayList<Band>()
        var pendingBreak: Boolean? = null
        var started = false
        for ((index, part) in parts.withIndex()) {
            val last = index == parts.size - 1
            // Nothing before or after a break takes no line of its own, except in an empty paragraph.
            if (part.isEmpty() && parts.size > 1) {
                if (!last) pendingBreak = breaks[index]
                if (last && pendingBreak != null) {
                    // A paragraph that ends with a break sends what follows to the new page.
                    result.add(Band(0f, 0f, true) { _, _, _ -> }.also { mark(it, pendingBreak!!) })
                }
                continue
            }
            val bands = part(paragraph, part, columnWidth, !started)
            started = true
            pendingBreak?.let { column -> bands.firstOrNull()?.let { mark(it, column) } }
            pendingBreak = if (last) null else breaks[index]
            result.addAll(bands)
        }
        decorate(paragraph, result, columnWidth)
        return result
    }

    private fun mark(band: Band, column: Boolean) {
        if (column) band.newColumn = true else band.newPage = true
    }

    private fun part(paragraph: Paragraph, pieces: List<Piece>, columnWidth: Float, first: Boolean): List<Band> {
        val format = paragraph.format
        val rtl = format.rightToLeft
        val start = format.indentStart * UNITS
        val end = format.indentEnd * UNITS
        val firstLine = format.firstLine * UNITS
        // The box the text is set in; a hanging first line makes it start further out.
        val hang = max(0f, -firstLine)
        val boxStart = start - hang
        val width = max(columnWidth - boxStart - end, LEAST_WIDTH)
        val boxX = if (rtl) end else boxStart

        val base = paintOf(paragraph.mark)
        val lead = pieces.firstNotNullOfOrNull { (it as? TextPiece)?.style } ?: paragraph.mark
        val factor = Fonts.face(lead.font, lead.bold, lead.italic).lineFactor
        val textHeight = lead.size * 1.3f * UNITS

        var indentFirst = hang + max(0f, firstLine) + (if (firstLine < 0) firstLine else 0f)
        var indentRest = hang
        val marker = if (first) paragraph.marker else null
        var markerPaint: TextPaint? = null
        var markerX = 0f
        if (marker != null) {
            markerPaint = paintOf(marker.style)
            markerX = indentFirst
            val room = markerX + markerPaint.measureText(marker.text) + 2f * UNITS
            // The text starts at the indent when the number fits before it, and after the number if not.
            indentFirst = max(if (firstLine < 0) hang else indentFirst, room + (if (firstLine < 0) 0f else 4f * UNITS))
        }

        val bands = ArrayList<Band>()
        var baseline = 0f
        for ((number, written) in write(pieces, width - max(indentFirst, indentRest)).withIndex()) {
            val text = written.text
            val indent = if (first && number == 0) indentFirst else indentRest
            if (text.isNotEmpty()) {
                text.setSpan(
                    WordLines(
                        if (format.lineExact > 0f || format.lineAtLeast > 0f) 1f else format.lineMultiple * factor,
                        format.lineExact * UNITS, format.lineAtLeast * UNITS, textHeight,
                    ),
                    0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE,
                )
            }
            val placed = if (text.contains('\t') && format.tabs.any { it.kind != TabStop.LEFT }) {
                tabbed(text, base, format.tabs, boxStart, width, indent)
            } else {
                if (text.contains('\t')) addTabStops(text, format.tabs, boxStart, width, hang)
                listOf(TextAt(layoutOf(text, base, width, format.align, rtl, indent, indentRest), 0f))
            }
            if (number == 0) {
                val main = placed.first().layout
                baseline = (main.getLineBaseline(0) - main.getLineTop(0)).toFloat()
            }
            bands.addAll(lineBands(placed, written.marks, boxX, base, columnWidth))
        }

        if (marker != null && markerPaint != null && bands.isNotEmpty()) {
            val paint = markerPaint
            val whole = bands[0]
            val x = if (rtl) columnWidth - start - markerX - paint.measureText(marker.text) else boxStart + markerX
            bands[0] = Band(whole.height, whole.gap, whole.canBreakBefore) { page, left, top ->
                page.add { canvas -> canvas.drawText(marker.text, left + x, top + baseline, paint) }
                whole.paint(page, left, top)
            }.also { it.notes = whole.notes }
        }

        // A line that stands alone at the foot or head of a page is avoided.
        for (i in 1 until bands.size) {
            bands[i].canBreakBefore = !format.keepLines && !(format.widowControl && (i == 1 || i == bands.size - 1) && bands.size > 2) &&
                !(format.widowControl && bands.size == 2)
        }
        return bands
    }

    /** A layout and where its left edge goes; [dots] is the stretch to fill with a dot leader. */
    private class TextAt(val layout: StaticLayout, val x: Float, val dots: Pair<Float, Float>? = null)

    private fun lineBands(placed: List<TextAt>, marks: List<Mark>, boxX: Float, base: TextPaint, columnWidth: Float): List<Band> {
        val main = placed.first()
        val layout = main.layout
        val bands = ArrayList<Band>(layout.lineCount)
        for (line in 0 until layout.lineCount) {
            val top = layout.getLineTop(line)
            val height = (layout.getLineBottom(line) - top).toFloat()
            val from = layout.getLineStart(line)
            val to = layout.getLineEnd(line)
            val here = marks.filter { it.start < to && it.end > from }
            val extras = if (line == layout.lineCount - 1) placed.drop(1) else emptyList()
            val band = Band(height, 0f, true) { page, left, y ->
                val x = left + boxX + main.x
                page.addText(layout, x, y, firstLine = line, endLine = line + 1)
                for (extra in extras) {
                    // The page number of a contents line: on the last line, at its tab stop.
                    val extraY = y + (layout.getLineBaseline(line) - top) - extra.layout.getLineBaseline(0)
                    page.addText(extra.layout, left + boxX + extra.x, extraY)
                    extra.dots?.let { (dotsFrom, dotsTo) ->
                        val baseline = y + layout.getLineBaseline(line) - top
                        page.add { canvas -> dotted(canvas, left + boxX + dotsFrom, left + boxX + dotsTo, baseline, base) }
                    }
                }
                for (mark in here) {
                    val link = mark.link ?: continue
                    val a = layout.getPrimaryHorizontal(max(mark.start, from))
                    val b = if (mark.end >= to) layout.getLineRight(line) else layout.getPrimaryHorizontal(mark.end)
                    addLink(page, link, RectF(x + min(a, b), y, x + max(a, b), y + height))
                }
            }
            val notes = here.filter { it.note != null && it.start >= from && it.start < to }
                .mapNotNull { mark -> mark.note?.let { note(it, columnWidth) } }
            band.notes = notes
            bands.add(band)
        }
        return bands
    }

    private fun addLink(page: CanvasPage, link: WordLink, box: RectF) {
        box.set(box.left / UNITS, box.top / UNITS, box.right / UNITS, box.bottom / UNITS)
        val uri = link.uri
        if (uri != null) {
            page.links.add(PageLink(box, -1, 0f, uri))
        } else {
            val target = link.anchor?.let(setting.bookmark) ?: return
            page.links.add(PageLink(box, target.first, target.second, null))
        }
    }

    private fun dotted(canvas: Canvas, from: Float, to: Float, baseline: Float, paint: TextPaint) {
        val step = max(paint.measureText("."), UNITS) * 1.6f
        var x = from + step
        while (x < to - step) {
            canvas.drawText(".", x, baseline, paint)
            x += step
        }
    }

    private fun addTabStops(text: SpannableStringBuilder, tabs: List<TabStop>, boxStart: Float, width: Float, hang: Float) {
        val stops = sortedSetOf<Int>()
        for (tab in tabs) stops.add((tab.position * UNITS - boxStart).roundToInt())
        // A hanging indent is a tab stop too.
        if (hang > 0f) stops.add(hang.roundToInt())
        var next = DEFAULT_TAB * UNITS
        val beyond = stops.lastOrNull() ?: 0
        while (next - boxStart < width && stops.size < 80) {
            val stop = (next - boxStart).roundToInt()
            if (stop > beyond) stops.add(stop)
            next += DEFAULT_TAB * UNITS
        }
        for (stop in stops) if (stop > 0) text.setSpan(TabStopSpan.Standard(stop), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
    }

    /**
     * Sets a line with centred or right aligned tab stops ("Title ..... 7", "left / centre / right").
     * The first layout holds the running text; the rest are single pieces placed on its last line.
     */
    private fun tabbed(
        text: SpannableStringBuilder, base: TextPaint, tabs: List<TabStop>, boxStart: Float, width: Float, indent: Float,
    ): List<TextAt> {
        val cuts = ArrayList<Int>()
        for (i in text.indices) if (text[i] == '\t') cuts.add(i)
        fun piece(from: Int, to: Int): CharSequence = text.subSequence(from, to)
        fun widthOf(value: CharSequence): Float = ceil(Layout.getDesiredWidth(value, base)) + 1f
        fun single(value: CharSequence, w: Float) = layoutOf(value, base, w, Align.START, false, 0f, 0f)

        class Cell(val value: CharSequence, val x: Float, val width: Float, val dots: Boolean)
        val cells = ArrayList<Cell>()
        var x = indent + widthOf(piece(0, cuts[0]))
        for ((n, cut) in cuts.withIndex()) {
            val value = piece(cut + 1, cuts.getOrNull(n + 1) ?: text.length)
            val w = widthOf(value)
            val here = x + boxStart
            // A contents line whose heading is long still has its page number at the right stop.
            val at = tabs.firstOrNull { it.position * UNITS > here + 1f }
                ?: if (n == cuts.size - 1) tabs.lastOrNull { it.kind == TabStop.RIGHT } else null
            val wanted = if (at == null) {
                ((here / (DEFAULT_TAB * UNITS)).toInt() + 1) * DEFAULT_TAB * UNITS - boxStart
            } else {
                val position = at.position * UNITS - boxStart
                when (at.kind) {
                    TabStop.CENTER -> position - w / 2f
                    TabStop.RIGHT -> position - w
                    else -> position
                }
            }
            val left = wanted.coerceIn(0f, max(0f, width - w))
            cells.add(Cell(value, left, w, at?.dots == true))
            x = left + w
        }
        // The running text wraps before the first thing that sits to its right.
        val room = cells.firstOrNull { it.value.isNotEmpty() }?.x?.takeIf { it > indent + 2f * DEFAULT_TAB * UNITS } ?: width
        val head = layoutOf(piece(0, cuts[0]), base, max(min(room - 2f * UNITS, width), 1f), Align.START, false, indent, 0f)
        val result = ArrayList<TextAt>()
        result.add(TextAt(head, 0f))
        var end = head.getLineRight(head.lineCount - 1)
        for (cell in cells) {
            val dots = if (cell.dots && cell.x > end) end to cell.x else null
            if (cell.value.isNotEmpty()) result.add(TextAt(single(cell.value, cell.width), cell.x, dots))
            end = cell.x + cell.width
        }
        return result
    }

    /** Adds the paragraph's shading and border lines behind its bands. */
    private fun decorate(paragraph: Paragraph, bands: MutableList<Band>, columnWidth: Float) {
        val format = paragraph.format
        if (format.shade == null && !format.borders.any) return
        val left = (if (format.rightToLeft) format.indentEnd else format.indentStart + min(0f, format.firstLine)) * UNITS - 2f * UNITS
        val right = columnWidth - (if (format.rightToLeft) format.indentStart else format.indentEnd) * UNITS + 2f * UNITS
        for (i in bands.indices) {
            val inner = bands[i]
            val first = i == 0
            val last = i == bands.size - 1
            val height = inner.height
            val wrapped = Band(height, inner.gap, inner.canBreakBefore) { page, x, y ->
                page.add { canvas ->
                    val paint = Paint()
                    format.shade?.let {
                        paint.color = it
                        canvas.drawRect(x + left, y, x + right, y + height, paint)
                    }
                    fun line(line: com.tbtechs.folioreader.office.docx.Line?, x0: Float, y0: Float, x1: Float, y1: Float) {
                        if (line == null) return
                        paint.color = line.color
                        paint.strokeWidth = line.width * UNITS
                        canvas.drawLine(x0, y0, x1, y1, paint)
                    }
                    line(format.borders.left, x + left, y, x + left, y + height)
                    line(format.borders.right, x + right, y, x + right, y + height)
                    if (first) line(format.borders.top, x + left, y, x + right, y)
                    if (last) line(format.borders.bottom, x + left, y + height, x + right, y + height)
                }
                inner.paint(page, x, y)
            }
            wrapped.newPage = inner.newPage
            wrapped.newColumn = inner.newColumn
            wrapped.notes = inner.notes
            bands[i] = wrapped
        }
    }
}
