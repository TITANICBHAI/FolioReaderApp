package com.tbtechs.folioreader.doc.pptx

import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import com.tbtechs.folioreader.doc.canvas.UNITS
import com.tbtechs.folioreader.office.AutoShape
import com.tbtechs.folioreader.office.EMU_PER_POINT
import com.tbtechs.folioreader.office.Fill
import com.tbtechs.folioreader.office.FillMode
import com.tbtechs.folioreader.office.GeoPath
import com.tbtechs.folioreader.office.GeoResult
import com.tbtechs.folioreader.office.Geometry
import com.tbtechs.folioreader.office.LineStyle
import com.tbtechs.folioreader.office.LinkTarget
import com.tbtechs.folioreader.office.NoFill
import com.tbtechs.folioreader.office.PictureFill
import com.tbtechs.folioreader.office.PictureShape
import com.tbtechs.folioreader.office.PlaceholderShape
import com.tbtechs.folioreader.office.PptxReader
import com.tbtechs.folioreader.office.Shadow
import com.tbtechs.folioreader.office.Slide
import com.tbtechs.folioreader.office.SolidFill
import com.tbtechs.folioreader.office.TableCell
import com.tbtechs.folioreader.office.TableShape
import com.tbtechs.folioreader.office.TextBody
import com.tbtechs.folioreader.office.Xfrm
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val EMU_PER_UNIT = Geometry.EMU_PER_UNIT

/** Whether a page is being drawn into a file (printing, saving as PDF) rather than onto the screen. */
internal class RenderMode {
    @Volatile
    var export = false
}

private fun u(emu: Double): Float = (emu / EMU_PER_UNIT).toFloat()

/** Draws a picture from the file into a frame, cropped and clipped, at the sharpness the canvas needs. */
private class PictureDrawer(private val pictures: Pictures, private val mode: RenderMode) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    private val scratch = Matrix()
    private val gray = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })

    @Suppress("DEPRECATION")
    private fun sharpness(canvas: Canvas): Float {
        canvas.getMatrix(scratch)
        val scale = scratch.mapRadius(1f)
        // Printing and saving to PDF draw at one pixel per point; ask for about 200 dpi there.
        return if (mode.export) max(scale, 0.28f) else scale
    }

    /**
     * Draws [part] so that the part of it left after [crop] (left, top, right, bottom as shares of
     * the picture) fills the frame 0, 0, [w], [h]. Returns false if the picture can't be decoded.
     */
    fun draw(canvas: Canvas, part: String, w: Float, h: Float, crop: FloatArray?, clip: Path?, alpha: Float, grayscale: Boolean): Boolean {
        if (w <= 0f || h <= 0f) return true
        val cl = crop?.getOrNull(0) ?: 0f
        val ct = crop?.getOrNull(1) ?: 0f
        val cr = crop?.getOrNull(2) ?: 0f
        val cb = crop?.getOrNull(3) ?: 0f
        val sw = 1f - cl - cr
        val sh = 1f - ct - cb
        if (sw <= 0.001f || sh <= 0.001f) return true
        // Where the whole picture lands; what lies outside the frame is cut off by the clip.
        val dst = RectF(-cl / sw * w, -ct / sh * h, (1f - cl) / sw * w, (1f - ct) / sh * h)
        val side = ceil(max(dst.width(), dst.height()) * sharpness(canvas)).toInt().coerceIn(64, 2048)
        val bitmap = pictures.get(part, side) ?: return false
        var shown = bitmap
        var target = dst
        if (cl > 0f || ct > 0f || cr > 0f || cb > 0f) {
            // Stretching a bitmap blends in the pixels beside its edge, so a crop is cut out first
            // (rounded outwards; the clip below trims what is left over) and drawn on its own.
            val bw = bitmap.width
            val bh = bitmap.height
            val x0 = floor(max(cl, 0f) * bw).toInt().coerceIn(0, bw - 1)
            val y0 = floor(max(ct, 0f) * bh).toInt().coerceIn(0, bh - 1)
            val x1 = ceil((1f - max(cr, 0f)) * bw).toInt().coerceIn(x0 + 1, bw)
            val y1 = ceil((1f - max(cb, 0f)) * bh).toInt().coerceIn(y0 + 1, bh)
            if (x0 > 0 || y0 > 0 || x1 < bw || y1 < bh) {
                val piece = pictures.piece(part, bitmap, x0, y0, x1 - x0, y1 - y0)
                if (piece != null) {
                    shown = piece
                    target = RectF(
                        (x0.toFloat() / bw - cl) / sw * w, (y0.toFloat() / bh - ct) / sh * h,
                        (x1.toFloat() / bw - cl) / sw * w, (y1.toFloat() / bh - ct) / sh * h,
                    )
                }
            }
        }
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        paint.colorFilter = if (grayscale) gray else null
        canvas.save()
        if (clip != null) canvas.clipPath(clip) else canvas.clipRect(0f, 0f, w, h)
        canvas.drawBitmap(shown, null, target, paint)
        canvas.restore()
        return true
    }

    /** Fills [clip] with copies of the picture, each as large as the picture would be at 96 dpi. */
    fun tile(canvas: Canvas, part: String, clip: Path, alpha: Float): Boolean {
        val stored = pictures.dimensions(part) ?: return false
        val bitmap = pictures.get(part, 512) ?: return false
        val scale = 7.5f * stored[0] / bitmap.width
        val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        val matrix = Matrix()
        matrix.setScale(scale, scale)
        shader.setLocalMatrix(matrix)
        paint.shader = shader
        paint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        paint.colorFilter = null
        canvas.drawPath(clip, paint)
        paint.shader = null
        return true
    }
}

/** A grey box with a label, for what the reader can't draw. */
private class BoxOp(private val matrix: Matrix?, private val w: Float, private val h: Float, private val label: String) : (Canvas) -> Unit {
    private val fill = Paint().apply {
        style = Paint.Style.FILL
        color = 0xFFF2F2F2.toInt()
    }
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = 0xFFBFBFBF.toInt()
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
        color = 0xFF666666.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.SANS_SERIF
    }

    fun paint(canvas: Canvas) {
        canvas.drawRect(0f, 0f, w, h, fill)
        canvas.drawRect(0f, 0f, w, h, border)
        if (label.isEmpty()) return
        var size = min(140f, h * 0.4f)
        text.textSize = size
        val room = w - 40f
        val wide = text.measureText(label)
        if (wide > room && wide > 0f) {
            size *= room / wide
            text.textSize = size
        }
        if (size >= 40f) canvas.drawText(label, w / 2f, h / 2f + size / 3f, text)
    }

    override fun invoke(canvas: Canvas) {
        if (matrix == null) {
            paint(canvas)
            return
        }
        canvas.save()
        canvas.concat(matrix)
        paint(canvas)
        canvas.restore()
    }
}

private class ShadowDraw(val dx: Float, val dy: Float, val blur: Float, val color: Int)

/** What is drawn for one path of a shape: fill, then outline. */
private class Part(val path: Path, val strokePath: Path, val fill: Paint?, val picture: PictureFill?, val stroke: Paint?)

private class ShapeOp(
    private val matrix: Matrix,
    private val parts: List<Part>,
    private val shadow: ShadowDraw?,
    private val arrows: List<Arrow>,
    private val arrowFill: Paint?,
    private val arrowStroke: Paint?,
    private val w: Float,
    private val h: Float,
    private val pictures: PictureDrawer,
    private val mode: RenderMode,
) : (Canvas) -> Unit {
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun invoke(canvas: Canvas) {
        canvas.save()
        canvas.concat(matrix)
        if (shadow != null) drawShadow(canvas, shadow)
        for (part in parts) {
            part.fill?.let { canvas.drawPath(part.path, it) }
            val picture = part.picture
            if (picture != null) {
                if (picture.tile) pictures.tile(canvas, picture.part, part.path, picture.alpha)
                else pictures.draw(canvas, picture.part, w, h, picture.crop, part.path, picture.alpha, false)
            }
            part.stroke?.let { canvas.drawPath(part.strokePath, it) }
        }
        for (arrow in arrows) {
            val paint = if (arrow.open) arrowStroke else arrowFill
            if (paint != null) canvas.drawPath(arrow.path, paint)
        }
        canvas.restore()
    }

    private fun drawShadow(canvas: Canvas, s: ShadowDraw) {
        shadowPaint.color = s.color
        shadowPaint.maskFilter = if (!mode.export && s.blur >= 2f) BlurMaskFilter(s.blur * 0.6f, BlurMaskFilter.Blur.NORMAL) else null
        canvas.save()
        canvas.translate(s.dx, s.dy)
        var any = false
        shadowPaint.style = Paint.Style.FILL
        for (part in parts) {
            if (part.fill != null || part.picture != null) {
                canvas.drawPath(part.path, shadowPaint)
                any = true
            }
        }
        if (!any) {
            shadowPaint.style = Paint.Style.STROKE
            for (part in parts) {
                val stroke = part.stroke ?: continue
                shadowPaint.strokeWidth = stroke.strokeWidth
                canvas.drawPath(part.strokePath, shadowPaint)
            }
        }
        shadowPaint.maskFilter = null
        canvas.restore()
    }
}

private class PictureOp(
    private val matrix: Matrix,
    private val frame: Path,
    private val w: Float,
    private val h: Float,
    private val part: String,
    private val crop: FloatArray?,
    private val alpha: Float,
    private val grayscale: Boolean,
    private val outline: Paint?,
    private val shadow: ShadowDraw?,
    private val drawer: PictureDrawer,
    private val mode: RenderMode,
    private val missing: BoxOp,
) : (Canvas) -> Unit {
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun invoke(canvas: Canvas) {
        canvas.save()
        canvas.concat(matrix)
        if (shadow != null) {
            shadowPaint.color = shadow.color
            shadowPaint.maskFilter = if (!mode.export && shadow.blur >= 2f) BlurMaskFilter(shadow.blur * 0.6f, BlurMaskFilter.Blur.NORMAL) else null
            canvas.save()
            canvas.translate(shadow.dx, shadow.dy)
            canvas.drawPath(frame, shadowPaint)
            canvas.restore()
            shadowPaint.maskFilter = null
        }
        if (!drawer.draw(canvas, part, w, h, crop, frame, alpha, grayscale)) missing.paint(canvas)
        outline?.let { canvas.drawPath(frame, it) }
        canvas.restore()
    }
}

/** Fills and borders of a table, drawn before its text. */
private class TableOp(
    private val fills: List<Pair<RectF, Paint>>,
    private val borders: List<Pair<FloatArray, Paint>>,
) : (Canvas) -> Unit {
    override fun invoke(canvas: Canvas) {
        for ((rect, paint) in fills) {
            canvas.save()
            canvas.translate(rect.left, rect.top)
            canvas.drawRect(0f, 0f, rect.width(), rect.height(), paint)
            canvas.restore()
        }
        for ((line, paint) in borders) canvas.drawLine(line[0], line[1], line[2], line[3], paint)
    }
}

/** Turns a slide into a page of drawing steps. */
internal class SlideRenderer(
    private val reader: PptxReader,
    pictures: Pictures,
    private val mode: RenderMode,
) {
    private val engine = TextEngine()
    private val drawer = PictureDrawer(pictures, mode)

    private class Ctx(val page: CanvasPage, val slide: Slide)

    private class Placed(val paragraph: LaidParagraph, val first: Int, val end: Int, val x: Float, val y: Float)

    fun render(slide: Slide): CanvasPage {
        val page = CanvasPage((slide.width / EMU_PER_POINT).toFloat(), (slide.height / EMU_PER_POINT).toFloat())
        val ctx = Ctx(page, slide)
        background(ctx)
        for (shape in slide.shapes) {
            try {
                when (shape) {
                    is AutoShape -> auto(ctx, shape)
                    is PictureShape -> picture(ctx, shape)
                    is TableShape -> table(ctx, shape)
                    is PlaceholderShape -> placeholder(ctx, shape)
                }
            } catch (e: RuntimeException) {
                // One shape that can't be drawn must not take the rest of the slide with it.
            }
        }
        return page
    }

    private fun background(ctx: Ctx) {
        val slide = ctx.slide
        val w = u(slide.width)
        val h = u(slide.height)
        when (val bg = slide.background) {
            null, NoFill -> {}
            is SolidFill -> {
                val solid = Paints.opaque(bg.color)
                ctx.page.background = solid
                val paint = Paint()
                paint.color = solid
                ctx.page.add { c -> c.drawRect(0f, 0f, w, h, paint) }
            }
            is PictureFill -> ctx.page.add { c ->
                if (bg.tile) {
                    drawer.tile(c, bg.part, Paints.rect(w, h), bg.alpha)
                } else {
                    drawer.draw(c, bg.part, w, h, bg.crop, null, bg.alpha, false)
                }
            }
            else -> {
                val paint = Paints.fill(bg, w, h, FillMode.NORMAL)
                if (paint != null) ctx.page.add { c -> c.drawRect(0f, 0f, w, h, paint) }
            }
        }
    }

    /** Where a shape is: its own space (0, 0 to width, height) to the page. */
    private fun frame(xf: Xfrm): Matrix {
        val wu = u(xf.w)
        val hu = u(xf.h)
        val m = Matrix()
        m.postTranslate(-wu / 2f, -hu / 2f)
        if (xf.flipH || xf.flipV) m.postScale(if (xf.flipH) -1f else 1f, if (xf.flipV) -1f else 1f)
        if (xf.rot != 0.0) m.postRotate(xf.rot.toFloat())
        m.postTranslate(u(xf.x) + wu / 2f, u(xf.y) + hu / 2f)
        return m
    }

    private fun shadowOf(s: Shadow) = ShadowDraw(u(s.dx), u(s.dy), u(s.blur), s.color)

    private fun auto(ctx: Ctx, s: AutoShape) {
        val xf = s.xf
        if (xf.w < 0.0 || xf.h < 0.0) return
        val spec = s.geometry
        val def = spec.custom ?: spec.preset?.let { reader.presets.get(it) } ?: reader.presets.get("rect")
        val geo = def?.let { Geometry.build(it, xf.w, xf.h, spec.adjusts) }
        val m = frame(xf)
        val wu = u(xf.w)
        val hu = u(xf.h)
        val fill = s.fill
        if (geo != null && ((fill != null && fill !is NoFill) || s.line != null)) {
            val op = shapeOp(m, geo, fill, s.line, s.shadow, wu, hu)
            if (op != null) ctx.page.add(op)
        }
        s.link?.let { link(ctx, m, RectF(0f, 0f, wu, hu), it) }
        val body = s.text
        if (body != null && !body.isEmpty) text(ctx, body, xf, m, geo, wu, hu)
    }

    private fun shapeOp(m: Matrix, geo: GeoResult, fill: Fill?, line: LineStyle?, shadow: Shadow?, wu: Float, hu: Float): ShapeOp? {
        val stroke = line?.let { Paints.stroke(it) }
        val lineWidth = if (line != null) (line.width / EMU_PER_UNIT).toFloat() else 0f
        val parts = ArrayList<Part>(geo.paths.size)
        val arrows = ArrayList<Arrow>(2)
        var arrowsDone = false
        for (gp in geo.paths) {
            if (gp.ops.isEmpty()) continue
            val path = Paints.path(gp)
            val fillPaint = if (gp.fill != FillMode.NONE) Paints.fill(fill, wu, hu, gp.fill) else null
            val picture = if (gp.fill != FillMode.NONE) fill as? PictureFill else null
            val outline = if (gp.stroke) stroke else null
            var strokePath = path
            // Arrow heads belong to the first stretch of line that is open at its ends.
            if (outline != null && line != null && !arrowsDone && gp.ops.none { it == GeoPath.CLOSE }) {
                arrowsDone = true
                val head = line.head?.let { h -> gp.startSegment()?.let { seg -> Paints.arrow(h, floatArrayOf(seg[2], seg[3], seg[0], seg[1]), lineWidth) } }
                val tail = line.tail?.let { t -> gp.endSegment()?.let { seg -> Paints.arrow(t, seg, lineWidth) } }
                if (head != null || tail != null) {
                    strokePath = Paints.trimmed(path, head?.trim ?: 0f, tail?.trim ?: 0f)
                    if (head != null) arrows.add(head)
                    if (tail != null) arrows.add(tail)
                }
            }
            parts.add(Part(path, strokePath, fillPaint, picture, outline))
        }
        if (parts.isEmpty()) return null
        var arrowFill: Paint? = null
        var arrowStroke: Paint? = null
        if (arrows.isNotEmpty() && line != null) {
            arrowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = line.color
            }
            arrowStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = line.color
                strokeWidth = if (lineWidth < 3f) 0f else lineWidth
                strokeJoin = Paint.Join.MITER
                strokeCap = Paint.Cap.ROUND
            }
        }
        return ShapeOp(m, parts, shadow?.let { shadowOf(it) }, arrows, arrowFill, arrowStroke, wu, hu, drawer, mode)
    }

    private fun picture(ctx: Ctx, s: PictureShape) {
        val xf = s.xf
        if (xf.w < 0.0 || xf.h < 0.0) return
        val wu = u(xf.w)
        val hu = u(xf.h)
        val m = frame(xf)
        val spec = s.geometry
        val def = spec.custom ?: spec.preset?.let { reader.presets.get(it) }
        val geo = def?.let { Geometry.build(it, xf.w, xf.h, spec.adjusts) }
        val first = geo?.paths?.firstOrNull { it.ops.isNotEmpty() }
        val shape = if (first != null) Paints.path(first) else Paints.rect(wu, hu)
        val part = s.part
        if (part == null) {
            ctx.page.add(BoxOp(m, wu, hu, "Picture is not in the file"))
        } else {
            val missing = BoxOp(null, wu, hu, "Picture can't be shown")
            val outline = s.line?.let { Paints.stroke(it) }
            ctx.page.add(PictureOp(m, shape, wu, hu, part, s.crop, s.alpha, s.grayscale, outline, s.shadow?.let { shadowOf(it) }, drawer, mode, missing))
        }
        s.link?.let { link(ctx, m, RectF(0f, 0f, wu, hu), it) }
    }

    private fun placeholder(ctx: Ctx, s: PlaceholderShape) {
        val xf = s.xf
        if (xf.w <= 0.0 || xf.h <= 0.0) return
        ctx.page.add(BoxOp(frame(xf), u(xf.w), u(xf.h), s.label))
    }

    // ---- Text ----

    private fun text(ctx: Ctx, body: TextBody, xf: Xfrm, m: Matrix, geo: GeoResult?, wu: Float, hu: Float) {
        val b = body.body
        val boxLeft = geo?.textLeft ?: 0f
        val boxTop = geo?.textTop ?: 0f
        val boxRight = geo?.textRight ?: wu
        val boxBottom = geo?.textBottom ?: hu
        var left = boxLeft + b.left * UNITS
        var top = boxTop + b.top * UNITS
        var right = boxRight - b.right * UNITS
        var bottom = boxBottom - b.bottom * UNITS
        // Margins bigger than the shape leave nothing to write in: ignore them then.
        if (right - left < 1f) {
            left = boxLeft
            right = max(boxRight, boxLeft + 1f)
        }
        if (bottom - top < 1f) {
            top = boxTop
            bottom = max(boxBottom, boxTop + 1f)
        }
        placeText(ctx, body, m, RectF(left, top, right, bottom), xf.rot.toFloat(), xf.flipV)
    }

    /**
     * Writes [body] into [rect], given in the space of the shape that [m] takes to the page. Text is
     * never mirrored; in a shape that is flipped upside down it is turned over instead.
     */
    private fun placeText(ctx: Ctx, body: TextBody, m: Matrix, rect: RectF, rotation: Float, flipV: Boolean) {
        val b = body.body
        val turn = when (b.vertical) {
            "vert", "eaVert", "wordArtVert", "wordArtVertRtl", "mongolianVert" -> 90f
            "vert270" -> 270f
            else -> 0f
        }
        val sideways = turn != 0f
        val frameW = if (sideways) rect.height() else rect.width()
        val frameH = if (sideways) rect.width() else rect.height()
        val columns = if (sideways) 1 else b.columns
        val gap = b.columnSpacing * UNITS
        val columnW = if (columns > 1) max(1f, (frameW - gap * (columns - 1)) / columns) else frameW
        val laid = fit(body, columnW, frameH, columns)

        val centre = floatArrayOf(rect.centerX(), rect.centerY())
        m.mapPoints(centre)
        val tm = Matrix()
        tm.postTranslate(-frameW / 2f, -frameH / 2f)
        val angle = rotation + (if (flipV) 180f else 0f) + b.rotation + turn
        if (angle != 0f) tm.postRotate(angle)
        tm.postTranslate(centre[0], centre[1])

        val placed = ArrayList<Placed>()
        if (columns == 1) {
            val y0 = when (b.anchor) {
                1 -> (frameH - laid.height) / 2f
                2 -> frameH - laid.height
                else -> 0f
            }
            val dx = if (b.anchorCenter) (frameW - (laid.inkRight - laid.inkLeft)) / 2f - laid.inkLeft else 0f
            for (p in laid.paragraphs) placed.add(Placed(p, 0, p.layout?.lineCount ?: 0, p.x + dx, y0 + p.top))
        } else {
            flow(laid, columns, columnW, gap, frameH, placed)
        }
        for (pl in placed) emit(ctx, pl.paragraph, pl.first, pl.end, pl.x, pl.y, tm)
    }

    /** Lays the text out at [width], shrunk if the shape says so and it does not fit in [height]. */
    private fun fit(body: TextBody, width: Float, height: Float, columns: Int): LaidText {
        val b = body.body
        var scale = 1f
        var reduction = 0f
        if (b.autofit == 1) {
            scale = b.fontScale
            reduction = b.lineReduction
        }
        var laid = engine.layout(body, width, scale, reduction, b.wrap)
        if (b.autofit == 1) {
            var tries = 0
            while (tries < 14 && scale > 0.3f && laid.height / columns > height * 1.02f) {
                tries++
                scale = max(0.3f, scale - 0.05f)
                reduction = if (tries >= 3) 0.2f else 0.1f
                laid = engine.layout(body, width, scale, reduction, b.wrap)
            }
        }
        return laid
    }

    /** Fills the columns one after the other, from the top, breaking paragraphs between lines. */
    private fun flow(laid: LaidText, columns: Int, columnW: Float, gap: Float, height: Float, out: MutableList<Placed>) {
        var column = 0
        var y = 0f
        for (p in laid.paragraphs) {
            if (y > 0f) y += p.before
            val layout = p.layout
            if (layout == null) {
                y += p.height
                continue
            }
            var start = 0
            var segmentTop = y
            for (line in 0 until layout.lineCount) {
                val lineHeight = (layout.getLineBottom(line) - layout.getLineTop(line)).toFloat()
                if (y + lineHeight > height && y > 0f && column < columns - 1) {
                    if (line > start) out.add(Placed(p, start, line, column * (columnW + gap) + p.x, segmentTop))
                    column++
                    y = 0f
                    start = line
                    segmentTop = 0f
                }
                y += lineHeight
            }
            out.add(Placed(p, start, layout.lineCount, column * (columnW + gap) + p.x, segmentTop))
        }
    }

    /** Adds lines [first] until [end] of a paragraph at ([x], [y]) in the space [tm] takes to the page. */
    private fun emit(ctx: Ctx, p: LaidParagraph, first: Int, end: Int, x: Float, y: Float, tm: Matrix?) {
        val layout = p.layout ?: return
        if (end <= first) return
        ctx.page.addText(layout, x, y, tm, first, end)
        val mark = p.bullet
        if (mark != null && first == 0) {
            ctx.page.add { c ->
                if (tm != null) {
                    c.save()
                    c.concat(tm)
                }
                c.drawText(mark.text, x + mark.x, y + mark.baseline, mark.paint)
                if (tm != null) c.restore()
            }
        }
        if (p.links.isNotEmpty()) textLinks(ctx, p, layout, first, end, x, y, tm)
    }

    private fun textLinks(ctx: Ctx, p: LaidParagraph, layout: Layout, first: Int, end: Int, x: Float, y: Float, tm: Matrix?) {
        val origin = layout.getLineTop(first)
        for (link in p.links) {
            for (line in first until end) {
                val from = max(layout.getLineStart(line), link.start)
                val to = min(layout.getLineVisibleEnd(line), link.end)
                if (to <= from) continue
                val x0 = layout.getPrimaryHorizontal(from)
                val x1 = layout.getPrimaryHorizontal(to)
                val rect = RectF(
                    min(x0, x1) + x, (layout.getLineTop(line) - origin) + y,
                    max(x0, x1) + x, (layout.getLineBottom(line) - origin) + y,
                )
                link(ctx, tm, rect, link.target)
            }
        }
    }

    /** Makes [rect] (in the space [m] takes to the page) a link. */
    private fun link(ctx: Ctx, m: Matrix?, rect: RectF, target: LinkTarget) {
        val r = RectF(rect)
        m?.mapRect(r)
        r.set(r.left / UNITS, r.top / UNITS, r.right / UNITS, r.bottom / UNITS)
        val uri = target.uri
        if (uri != null) {
            ctx.page.links.add(PageLink(r, -1, 0f, uri))
        } else if (target.slide in 0 until reader.slideCount) {
            ctx.page.links.add(PageLink(r, target.slide, 0f, null))
        }
    }

    // ---- Tables ----

    private class Item(
        val cell: TableCell, val row: Int, val col: Int, val colSpan: Int, val rowSpan: Int,
        val laid: LaidText?, val need: Float,
    )

    private fun table(ctx: Ctx, t: TableShape) {
        val columns = t.columns.map { u(it) }
        val rowCount = t.rows.size
        if (columns.isEmpty() || rowCount == 0) return
        val colX = FloatArray(columns.size + 1)
        colX[0] = u(t.xf.x)
        for (i in columns.indices) colX[i + 1] = colX[i] + columns[i]
        val heights = FloatArray(rowCount) { u(t.rows[it].height) }

        val items = ArrayList<Item>()
        for ((r, row) in t.rows.withIndex()) {
            for ((c, cell) in row.cells.withIndex()) {
                if (cell.merged || c >= columns.size) continue
                val colSpan = min(max(cell.gridSpan, 1), columns.size - c)
                val rowSpan = min(max(cell.rowSpan, 1), rowCount - r)
                val inner = max(10f, colX[c + colSpan] - colX[c] - (cell.marginLeft + cell.marginRight) * UNITS)
                val laid = cell.text?.let { engine.layout(it, inner, 1f, 0f, true) }
                val need = (laid?.height ?: 0f) + (cell.marginTop + cell.marginBottom) * UNITS
                items.add(Item(cell, r, c, colSpan, rowSpan, laid, need))
            }
        }
        // Rows grow to fit their text; a cell that spans rows asks the last of them for what is missing.
        for (item in items) if (item.rowSpan == 1 && item.need > heights[item.row]) heights[item.row] = item.need
        for (item in items) {
            if (item.rowSpan <= 1) continue
            val last = item.row + item.rowSpan - 1
            var total = 0f
            for (k in item.row..last) total += heights[k]
            if (item.need > total) heights[last] += item.need - total
        }
        val rowY = FloatArray(rowCount + 1)
        rowY[0] = u(t.xf.y)
        for (r in 0 until rowCount) rowY[r + 1] = rowY[r] + heights[r]

        val fills = ArrayList<Pair<RectF, Paint>>()
        val borders = ArrayList<Pair<FloatArray, Paint>>()
        val paints = java.util.IdentityHashMap<LineStyle, Paint?>()
        for (item in items) {
            val rect = RectF(colX[item.col], rowY[item.row], colX[item.col + item.colSpan], rowY[item.row + item.rowSpan])
            val fill = item.cell.fill
            if (fill != null && fill !is NoFill) {
                val paint = Paints.fill(fill, rect.width(), rect.height(), FillMode.NORMAL)
                if (paint != null) fills.add(rect to paint)
            }
            val edges = arrayOf(
                floatArrayOf(rect.left, rect.top, rect.left, rect.bottom),
                floatArrayOf(rect.right, rect.top, rect.right, rect.bottom),
                floatArrayOf(rect.left, rect.top, rect.right, rect.top),
                floatArrayOf(rect.left, rect.bottom, rect.right, rect.bottom),
            )
            for (side in 0 until 4) {
                val style = item.cell.borders.getOrNull(side) ?: continue
                val paint = paints.getOrPut(style) {
                    Paints.stroke(style)?.also { if (it.pathEffect == null) it.strokeCap = Paint.Cap.SQUARE }
                } ?: continue
                borders.add(edges[side] to paint)
            }
        }
        if (fills.isNotEmpty() || borders.isNotEmpty()) ctx.page.add(TableOp(fills, borders))

        for (item in items) {
            val laid = item.laid ?: continue
            val cell = item.cell
            val left = colX[item.col] + cell.marginLeft * UNITS
            val top = rowY[item.row] + cell.marginTop * UNITS
            val room = rowY[item.row + item.rowSpan] - rowY[item.row] - (cell.marginTop + cell.marginBottom) * UNITS
            val y0 = when (cell.anchor) {
                1 -> (room - laid.height) / 2f
                2 -> room - laid.height
                else -> 0f
            }
            for (p in laid.paragraphs) emit(ctx, p, 0, p.layout?.lineCount ?: 0, left + p.x, top + y0 + p.top, null)
        }
    }
}
