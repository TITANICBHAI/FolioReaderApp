package com.tbtechs.folioreader.doc.pptx

import android.graphics.Paint
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LineHeightSpan
import android.text.style.MetricAffectingSpan
import android.text.style.StrikethroughSpan
import android.text.style.TabStopSpan
import android.text.style.UnderlineSpan
import com.tbtechs.folioreader.doc.canvas.UNITS
import com.tbtechs.folioreader.office.LinkTarget
import com.tbtechs.folioreader.office.RunStyle
import com.tbtechs.folioreader.office.TextBody
import com.tbtechs.folioreader.office.TextParagraph
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val PAINT_FLAGS = TextPaint.ANTI_ALIAS_FLAG or TextPaint.SUBPIXEL_TEXT_FLAG or TextPaint.LINEAR_TEXT_FLAG
private const val UNWRAPPED_WIDTH = 400_000

/** A hyperlink inside a laid out paragraph: the characters [start] until [end]. */
internal class LinkRange(val start: Int, val end: Int, val target: LinkTarget)

/** A bullet or number to draw next to the first line of a paragraph; [x] is from the left edge of the text block. */
internal class BulletMark(val text: String, val paint: TextPaint, val x: Float, val baseline: Float)

/**
 * One paragraph, laid out. [layout] is null for an empty paragraph, which only takes up space.
 * [top] is where it starts in the text block, [x] how far it is moved to the right of the block's edge.
 */
internal class LaidParagraph(
    val layout: StaticLayout?,
    val top: Float,
    val height: Float,
    val x: Float,
    val bullet: BulletMark?,
    val links: List<LinkRange>,
    /** The room taken by the text and bullet: from [inkLeft] to [inkRight], measured from the edge of the block. */
    val inkLeft: Float,
    val inkRight: Float,
    /** The space between the paragraph before this one and its first line (needed to break text into columns). */
    val before: Float = 0f,
)

internal class LaidText(val paragraphs: List<LaidParagraph>, val height: Float, val inkLeft: Float, val inkRight: Float)

/** Sets the typeface, size, width, letter spacing and baseline of a stretch of text. */
private class RunSpan(
    private val face: android.graphics.Typeface,
    private val size: Float,
    private val scaleX: Float,
    private val letterSpacing: Float,
    private val shift: Float,
) : MetricAffectingSpan() {
    override fun updateMeasureState(paint: TextPaint) = configure(paint)

    override fun updateDrawState(paint: TextPaint) = configure(paint)

    private fun configure(paint: TextPaint) {
        paint.typeface = face
        paint.textSize = size
        paint.textScaleX = scaleX
        paint.letterSpacing = letterSpacing
        if (shift != 0f) paint.baselineShift = -shift.roundToInt()
    }
}

/**
 * Line spacing the way PowerPoint does it: the extra room (or the lack of it) is above the line,
 * so that more spacing pushes the first line down and less spacing pulls it up.
 *
 * Android hands the metrics that a span left behind on one line to the next line of the same run
 * of text. Without undoing that, every line would be stretched on top of the stretch of the line
 * before it and the lines of a long paragraph would drift apart.
 */
private class PowerPointLines(private val percent: Float, private val points: Float) : LineHeightSpan {
    private var leftAscent = 0
    private var leftShift = 0

    override fun chooseHeight(text: CharSequence, start: Int, end: Int, spanstartv: Int, lineHeight: Int, fm: Paint.FontMetricsInt) {
        if (start == 0) leftShift = 0
        if (leftShift != 0 && fm.ascent == leftAscent) fm.ascent += leftShift
        leftShift = 0
        val natural = (fm.descent - fm.ascent).toFloat()
        val wanted = if (points > 0f) points else natural * percent
        if (wanted <= 0f || natural <= 0f) return
        val shift = (wanted - natural).roundToInt()
        fm.ascent -= shift
        fm.top = min(fm.top, fm.ascent)
        leftAscent = fm.ascent
        leftShift = shift
    }
}

/** Lays out the paragraphs of a text body to a width, in layout units (tenths of a point). */
internal class TextEngine {
    /**
     * [width] is the room for text. [scale] is the font scale of "shrink text on overflow", and
     * [lineReduction] the line spacing taken away by it. With [wrap] false lines are never broken.
     */
    fun layout(body: TextBody, width: Float, scale: Float, lineReduction: Float, wrap: Boolean): LaidText {
        var y = 0f
        var left = Float.MAX_VALUE
        var right = 0f
        var owed = 0f
        val list = ArrayList<LaidParagraph>(body.paragraphs.size)
        for ((i, p) in body.paragraphs.withIndex()) {
            val lead = p.runs.firstOrNull()?.style ?: p.endStyle
            val before = if (i > 0) space(p.style.spaceBefore, lead.size, scale) else 0f
            y += before
            val laid = paragraph(p, width, scale, lineReduction, wrap, y, owed + before)
            list.add(laid)
            y += laid.height
            if (laid.layout != null) {
                left = min(left, laid.x + laid.inkLeft)
                right = max(right, laid.x + laid.inkRight)
            }
            owed = if (i < body.paragraphs.size - 1) space(p.style.spaceAfter, lead.size, scale) else 0f
            y += owed
        }
        return LaidText(list, y - owed, if (left == Float.MAX_VALUE) 0f else left, right)
    }

    private fun space(value: Float, size: Float, scale: Float): Float =
        if (value < 0f) -value * size * 1.2f * scale * UNITS else value * UNITS

    private fun paragraph(p: TextParagraph, width: Float, scale: Float, lineReduction: Float, wrap: Boolean, top: Float, gap: Float): LaidParagraph {
        val style = p.style
        val lead = p.runs.firstOrNull()?.style ?: p.endStyle
        val leadFace = Fonts.face(lead.font, lead.bold, lead.italic)
        val leadSize = lead.size * UNITS * scale * leadFace.sizeScale
        val base = TextPaint(PAINT_FLAGS)
        base.typeface = leadFace.typeface
        base.textSize = leadSize
        base.textScaleX = leadFace.scaleX
        base.color = lead.color

        // Either a share of the natural line height or an exact height; never both.
        val points = if (style.lineSpacing <= 0f && style.lineSpacingPoints > 0f) style.lineSpacingPoints * UNITS else 0f
        val reduced = if (points > 0f) 0f else max(0.5f, (if (style.lineSpacing > 0f) style.lineSpacing else 1f) - lineReduction) * leadFace.lineFactor

        val hasText = p.runs.any { it.text.isNotEmpty() }
        if (!hasText) {
            val metrics = base.fontMetrics
            val natural = metrics.descent - metrics.ascent
            return LaidParagraph(null, top, if (points > 0f) points else natural * reduced, 0f, null, emptyList(), 0f, 0f, gap)
        }

        val text = SpannableStringBuilder()
        val links = ArrayList<LinkRange>()
        for (run in p.runs) {
            val s = run.style
            val face = Fonts.face(s.font, s.bold, s.italic)
            val start = text.length
            appendRun(text, run.text, s, face, scale)
            if (run.link != null && text.length > start) links.add(LinkRange(start, text.length, run.link))
        }

        val rtl = style.rtl
        val left = max(0f, style.marginLeft) * UNITS
        val firstLine = max(0f, style.marginLeft + style.indent) * UNITS
        val right = max(0f, style.marginRight) * UNITS

        var textStart = firstLine
        var markText: String? = null
        var markPaint: TextPaint? = null
        var markWidth = 0f
        val bullet = style.bullet
        if (bullet.kind != 0 && bullet.text.isNotEmpty()) {
            val bulletFace = if (bullet.font != null) Fonts.face(bullet.font, false, false) else leadFace
            val paint = TextPaint(PAINT_FLAGS)
            paint.typeface = bulletFace.typeface
            paint.textSize = bullet.size * lead.size * UNITS * scale * bulletFace.sizeScale
            paint.textScaleX = bulletFace.scaleX
            paint.color = bullet.color ?: lead.color
            markWidth = paint.measureText(bullet.text)
            // The text starts at the left margin, unless the bullet would run into it.
            textStart = max(left, firstLine + markWidth + 0.3f * leadSize)
            markText = bullet.text
            markPaint = paint
        }

        text.setSpan(PowerPointLines(reduced, points), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        if (text.indexOf('\t') >= 0) {
            val step = max(UNITS, style.tabSize * UNITS)
            var stop = step
            var count = 0
            while (stop < max(width, step) && count < 60) {
                text.setSpan(TabStopSpan.Standard(stop.roundToInt()), 0, text.length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
                stop += step
                count++
            }
        }

        val first = textStart.roundToInt()
        val rest = left.roundToInt()
        val edge = right.roundToInt()
        val leftIndents = if (rtl) intArrayOf(edge, edge) else intArrayOf(first, rest)
        val rightIndents = if (rtl) intArrayOf(first, rest) else intArrayOf(edge, edge)
        // "Left" and "right" in a file are the sides of the box; NORMAL means the reading side of the paragraph.
        val alignment = when (style.align) {
            1 -> Layout.Alignment.ALIGN_CENTER
            2 -> if (rtl) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE
            3 -> Layout.Alignment.ALIGN_NORMAL
            else -> if (rtl) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL
        }

        fun build(w: Int): StaticLayout {
            val builder = StaticLayout.Builder.obtain(text, 0, text.length, base, max(1, w))
                .setAlignment(alignment)
                .setIncludePad(false)
                .setUseLineSpacingFromFallbacks(true)
                .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
                .setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE)
                .setTextDirection(if (rtl) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
                .setIndents(leftIndents, rightIndents)
            if (style.align == 3) builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
            return builder.build()
        }

        val layout: StaticLayout
        val layoutWidth: Float
        var x = 0f
        if (wrap) {
            layoutWidth = max(1f, width)
            layout = build(layoutWidth.toInt())
        } else {
            val wide = build(UNWRAPPED_WIDTH)
            var longest = 0f
            for (line in 0 until wide.lineCount) longest = max(longest, wide.getLineWidth(line))
            val fitted = ceil(longest + max(first, rest) + edge).toInt() + 2
            layoutWidth = fitted.toFloat()
            layout = build(fitted)
            x = when (style.align) {
                1 -> (width - fitted) / 2f
                2 -> width - fitted
                else -> 0f
            }
        }
        var inkLeft = Float.MAX_VALUE
        var inkRight = 0f
        for (line in 0 until layout.lineCount) {
            inkLeft = min(inkLeft, layout.getLineLeft(line))
            inkRight = max(inkRight, layout.getLineRight(line))
        }
        val mark = if (markText != null && markPaint != null) {
            val markX = if (rtl) layoutWidth - firstLine - markWidth else firstLine
            inkLeft = min(inkLeft, markX)
            inkRight = max(inkRight, markX + markWidth)
            BulletMark(markText, markPaint, markX, layout.getLineBaseline(0).toFloat())
        } else {
            null
        }
        if (inkLeft == Float.MAX_VALUE) inkLeft = 0f
        return LaidParagraph(layout, top, layout.height.toFloat(), x, mark, links, inkLeft, inkRight, gap)
    }

    private fun appendRun(text: SpannableStringBuilder, content: String, s: RunStyle, face: Face, scale: Float) {
        if (content.isEmpty()) return
        val raised = s.baseline != 0f
        val full = s.size * UNITS * scale * face.sizeScale
        val size = if (raised) full * 0.66f else full
        when (s.caps) {
            1 -> segment(text, content.uppercase(), s, face, size, full)
            2 -> {
                // Small capitals: lower case letters become smaller capitals.
                var i = 0
                while (i < content.length) {
                    val lower = content[i].isLowerCase()
                    var j = i + 1
                    while (j < content.length && content[j].isLowerCase() == lower) j++
                    val part = content.substring(i, j)
                    if (lower) segment(text, part.uppercase(), s, face, size * 0.8f, full) else segment(text, part, s, face, size, full)
                    i = j
                }
            }
            else -> segment(text, content, s, face, size, full)
        }
    }

    private fun segment(text: SpannableStringBuilder, content: String, s: RunStyle, face: Face, size: Float, full: Float) {
        val start = text.length
        text.append(content)
        val end = text.length
        if (end == start) return
        val flag = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        text.setSpan(
            RunSpan(face.typeface, size, face.scaleX, if (size > 0f) s.spacing * UNITS / size else 0f, s.baseline * full),
            start, end, flag,
        )
        text.setSpan(ForegroundColorSpan(s.color), start, end, flag)
        if (s.underline) text.setSpan(UnderlineSpan(), start, end, flag)
        if (s.strike) text.setSpan(StrikethroughSpan(), start, end, flag)
        if (s.highlight != 0) text.setSpan(BackgroundColorSpan(s.highlight), start, end, flag)
    }
}
