package com.tbtechs.folioreader.doc.pptx

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.Shader
import com.tbtechs.folioreader.office.ArrowHead
import com.tbtechs.folioreader.office.ColorMath
import com.tbtechs.folioreader.office.Fill
import com.tbtechs.folioreader.office.FillMode
import com.tbtechs.folioreader.office.GeoPath
import com.tbtechs.folioreader.office.Geometry
import com.tbtechs.folioreader.office.GradientFill
import com.tbtechs.folioreader.office.LineStyle
import com.tbtechs.folioreader.office.PatternFill
import com.tbtechs.folioreader.office.SolidFill
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin

/** One pixel of a pattern is this many layout units: 0.75 pt, a pixel on a 96 dpi screen. */
private const val PATTERN_PIXEL = 7.5f

/** A line end: the [path] to draw, whether it is [open] (drawn as a line) or closed (filled), and how much of the line it replaces. */
internal class Arrow(val path: Path, val open: Boolean, val trim: Float)

/**
 * Turns what the file says about fills, lines and outlines into Android paths and paints.
 * All lengths are layout units (tenths of a point).
 */
internal object Paints {
    private val tiles = HashMap<String, Bitmap>()

    fun path(shape: GeoPath): Path {
        val path = Path()
        path.fillType = Path.FillType.EVEN_ODD
        val pts = shape.points
        var p = 0
        for (op in shape.ops) {
            when (op) {
                GeoPath.MOVE -> {
                    path.moveTo(pts[p], pts[p + 1])
                    p += 2
                }
                GeoPath.LINE -> {
                    path.lineTo(pts[p], pts[p + 1])
                    p += 2
                }
                GeoPath.CUBIC -> {
                    path.cubicTo(pts[p], pts[p + 1], pts[p + 2], pts[p + 3], pts[p + 4], pts[p + 5])
                    p += 6
                }
                GeoPath.QUAD -> {
                    path.quadTo(pts[p], pts[p + 1], pts[p + 2], pts[p + 3])
                    p += 4
                }
                GeoPath.CLOSE -> path.close()
            }
        }
        return path
    }

    /** A rectangle with the corner at the origin, for shapes whose outline is unknown. */
    fun rect(w: Float, h: Float): Path {
        val path = Path()
        path.addRect(0f, 0f, w, h, Path.Direction.CW)
        return path
    }

    /** The colour a path of a preset is filled with: some paths of a shape are lighter or darker than the rest. */
    fun adjusted(color: Int, mode: Int): Int = when (mode) {
        FillMode.LIGHTEN -> ColorMath.lighten(color, 0.4f)
        FillMode.LIGHTEN_LESS -> ColorMath.lighten(color, 0.2f)
        FillMode.DARKEN -> ColorMath.darken(color, 0.4f)
        FillMode.DARKEN_LESS -> ColorMath.darken(color, 0.2f)
        else -> color
    }

    /** A paint for filling a shape of [w] x [h]; null when there is nothing to fill with (or the fill is a picture). */
    fun fill(fill: Fill?, w: Float, h: Float, mode: Int): Paint? {
        if (fill == null || mode == FillMode.NONE) return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.FILL
        when (fill) {
            is SolidFill -> paint.color = adjusted(fill.color, mode)
            is GradientFill -> {
                val shader = gradient(fill, w, h, mode)
                if (shader != null) {
                    paint.shader = shader
                } else {
                    val first = fill.stops.firstOrNull() ?: return null
                    paint.color = adjusted(first.color, mode)
                }
            }
            is PatternFill -> {
                val bitmap = tile(fill.preset, adjusted(fill.foreground, mode), adjusted(fill.background, mode))
                val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                val matrix = Matrix()
                matrix.setScale(PATTERN_PIXEL, PATTERN_PIXEL)
                shader.setLocalMatrix(matrix)
                paint.shader = shader
                paint.isFilterBitmap = false
            }
            else -> return null
        }
        return paint
    }

    private fun gradient(g: GradientFill, w: Float, h: Float, mode: Int): Shader? {
        if (g.stops.size < 2 || w <= 0f || h <= 0f) return null
        val stops = g.stops.sortedBy { it.pos }
        val colors = IntArray(stops.size) { adjusted(stops[it].color, mode) }
        val positions = FloatArray(stops.size) { stops[it].pos.coerceIn(0f, 1f) }
        if (g.radial) {
            val cx = g.cx * w
            val cy = g.cy * h
            val radius = max(max(hypot(cx, cy), hypot(w - cx, cy)), max(hypot(cx, h - cy), hypot(w - cx, h - cy)))
            if (radius <= 0f) return null
            return RadialGradient(cx, cy, radius, colors, positions, Shader.TileMode.CLAMP)
        }
        // The gradient line runs through the centre and is long enough for the corners to get the end colours.
        val radians = Math.toRadians(g.angle.toDouble())
        val dx = cos(radians).toFloat()
        val dy = sin(radians).toFloat()
        val half = (abs(w * dx) + abs(h * dy)) / 2f
        if (half <= 0f) return null
        val cx = w / 2f
        val cy = h / 2f
        return LinearGradient(cx - dx * half, cy - dy * half, cx + dx * half, cy + dy * half, colors, positions, Shader.TileMode.CLAMP)
    }

    @Synchronized
    private fun tile(preset: String, foreground: Int, background: Int): Bitmap {
        val key = "$preset/$foreground/$background"
        tiles[key]?.let { return it }
        val pixels = IntArray(64)
        for (y in 0 until 8) for (x in 0 until 8) pixels[y * 8 + x] = if (patternBit(preset, x, y)) foreground else background
        val bitmap = Bitmap.createBitmap(pixels, 8, 8, Bitmap.Config.ARGB_8888)
        if (tiles.size > 48) tiles.clear()
        tiles[key] = bitmap
        return bitmap
    }

    /** The 8 x 8 ordered dither pattern: pixel (x, y) is 0 to 63, the order in which pixels turn on. */
    private fun bayer(x: Int, y: Int): Int {
        val a = (x xor y) and 7
        val b = y and 7
        var v = 0
        for (k in 0 until 3) v = v or (((a shr k) and 1) shl (5 - 2 * k)) or (((b shr k) and 1) shl (4 - 2 * k))
        return v
    }

    private fun patternBit(name: String, x: Int, y: Int): Boolean {
        if (name.startsWith("pct")) return bayer(x, y) < (name.substring(3).toIntOrNull() ?: 50) * 64 / 100
        val up = (x + y) and 7
        val down = (x - y) and 7
        val diamond = abs((x and 7) - 4) + abs((y and 7) - 4)
        return when (name) {
            "horz" -> y % 8 == 0
            "ltHorz" -> y % 4 == 0
            "narHorz" -> y % 2 == 0
            "dkHorz" -> y % 4 < 2
            "dashHorz" -> y % 4 == 0 && ((x + (y / 4) * 4) % 8) < 4
            "vert" -> x % 8 == 0
            "ltVert" -> x % 4 == 0
            "narVert" -> x % 2 == 0
            "dkVert" -> x % 4 < 2
            "dashVert" -> x % 4 == 0 && ((y + (x / 4) * 4) % 8) < 4
            "upDiag" -> up == 0
            "ltUpDiag" -> up % 4 == 0
            "dkUpDiag" -> up % 4 < 2
            "wdUpDiag" -> up < 3
            "dashUpDiag" -> up % 4 == 0 && (x and 3) < 2
            "dnDiag" -> down == 0
            "ltDnDiag" -> down % 4 == 0
            "dkDnDiag" -> down % 4 < 2
            "wdDnDiag" -> down < 3
            "dashDnDiag" -> down % 4 == 0 && (x and 3) < 2
            "cross", "lgGrid" -> x % 8 == 0 || y % 8 == 0
            "smGrid" -> x % 4 == 0 || y % 4 == 0
            "dotGrid" -> x % 4 == 0 && y % 4 == 0
            "diagCross" -> up == 0 || down == 0
            "smCheck" -> (((x shr 1) + (y shr 1)) and 1) == 0
            "lgCheck" -> (((x shr 2) + (y shr 2)) and 1) == 0
            "smConfetti" -> ((x * 7 + y * 13 + x * y) and 7) < 2
            "lgConfetti" -> (((x shr 1) * 7 + (y shr 1) * 13 + (x shr 1) * (y shr 1)) and 7) < 3
            "openDmnd" -> diamond == 4
            "solidDmnd" -> diamond <= 3
            "dotDmnd" -> diamond == 0 || diamond == 4 && (x and 1) == 0
            "horzBrick" -> y % 4 == 0 || (x + ((y / 4) and 1) * 4) % 8 == 0
            "zigZag" -> ((x + abs((y and 7) - 4)) and 3) == 0
            else -> bayer(x, y) < 32
        }
    }

    // Dash patterns as lengths of line and gap in multiples of the line width, as PowerPoint draws them.
    private fun dashesOf(name: String): FloatArray? = when (name) {
        "sysDot" -> floatArrayOf(1f, 1f)
        "sysDash" -> floatArrayOf(3f, 1f)
        "dot" -> floatArrayOf(1f, 3f)
        "dash" -> floatArrayOf(4f, 3f)
        "lgDash" -> floatArrayOf(8f, 3f)
        "dashDot" -> floatArrayOf(4f, 3f, 1f, 3f)
        "lgDashDot" -> floatArrayOf(8f, 3f, 1f, 3f)
        "lgDashDotDot" -> floatArrayOf(8f, 3f, 1f, 3f, 1f, 3f)
        "sysDashDot" -> floatArrayOf(3f, 1f, 1f, 1f)
        "sysDashDotDot" -> floatArrayOf(3f, 1f, 1f, 1f, 1f, 1f)
        else -> null
    }

    /** A paint for stroking an outline; null if the line is invisible. */
    fun stroke(line: LineStyle): Paint? {
        if (ColorMath.alphaOf(line.color) == 0) return null
        val width = (line.width / Geometry.EMU_PER_UNIT).toFloat()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.style = Paint.Style.STROKE
        paint.color = line.color
        // Lines thinner than a third of a point are drawn one pixel wide, like PowerPoint does.
        paint.strokeWidth = if (width < 3f) 0f else width
        val rounded = line.cap == "rnd" || line.cap == "sq"
        paint.strokeCap = when (line.cap) {
            "rnd" -> Paint.Cap.ROUND
            "sq" -> Paint.Cap.SQUARE
            else -> Paint.Cap.BUTT
        }
        paint.strokeJoin = when (line.join) {
            "bevel" -> Paint.Join.BEVEL
            "miter" -> Paint.Join.MITER
            else -> Paint.Join.ROUND
        }
        paint.strokeMiter = 8f
        val dashes = dashesOf(line.dash)
        if (dashes != null) {
            val unit = max(width, 3f)
            // Round and square caps add half a line width to both ends of every dash.
            val lengths = FloatArray(dashes.size) { i ->
                val on = i % 2 == 0
                if (rounded) (if (on) max(0.01f, (dashes[i] - 1f) * unit) else (dashes[i] + 1f) * unit) else dashes[i] * unit
            }
            paint.pathEffect = DashPathEffect(lengths, 0f)
        }
        return paint
    }

    /**
     * The arrow head for a line end. [segment] is (x0, y0, x1, y1): the line comes from (x0, y0) and
     * ends at (x1, y1), where the tip is. Null for kinds of heads that are not known.
     */
    fun arrow(head: ArrowHead, segment: FloatArray, lineWidth: Float): Arrow? {
        val dx = segment[2] - segment[0]
        val dy = segment[3] - segment[1]
        val d = hypot(dx, dy)
        if (d < 0.001f) return null
        val ux = dx / d
        val uy = dy / d
        val nx = -uy
        val ny = ux
        val base = max(lineWidth, 20f)
        val factor = floatArrayOf(2f, 3f, 5f)
        val w = base * factor[head.size.coerceIn(0, 2)]
        val len = base * factor[head.length.coerceIn(0, 2)]
        val tx = segment[2]
        val ty = segment[3]
        val path = Path()
        return when (head.type) {
            "triangle" -> {
                path.moveTo(tx, ty)
                path.lineTo(tx - ux * len + nx * w / 2f, ty - uy * len + ny * w / 2f)
                path.lineTo(tx - ux * len - nx * w / 2f, ty - uy * len - ny * w / 2f)
                path.close()
                Arrow(path, false, len * 0.9f)
            }
            "stealth" -> {
                path.moveTo(tx, ty)
                path.lineTo(tx - ux * len + nx * w / 2f, ty - uy * len + ny * w / 2f)
                path.lineTo(tx - ux * len * 0.7f, ty - uy * len * 0.7f)
                path.lineTo(tx - ux * len - nx * w / 2f, ty - uy * len - ny * w / 2f)
                path.close()
                Arrow(path, false, len * 0.65f)
            }
            "diamond" -> {
                // Diamonds and ovals sit on the end of the line, half of them beyond it.
                path.moveTo(tx + ux * len / 2f, ty + uy * len / 2f)
                path.lineTo(tx + nx * w / 2f, ty + ny * w / 2f)
                path.lineTo(tx - ux * len / 2f, ty - uy * len / 2f)
                path.lineTo(tx - nx * w / 2f, ty - ny * w / 2f)
                path.close()
                Arrow(path, false, len * 0.5f)
            }
            "oval" -> {
                val across = Path()
                across.addOval(-len / 2f, -w / 2f, len / 2f, w / 2f, Path.Direction.CW)
                val matrix = Matrix()
                matrix.postRotate(Math.toDegrees(kotlin.math.atan2(uy, ux).toDouble()).toFloat())
                matrix.postTranslate(tx, ty)
                across.transform(matrix)
                Arrow(across, false, len * 0.5f)
            }
            "arrow" -> {
                path.moveTo(tx - ux * len + nx * w / 2f, ty - uy * len + ny * w / 2f)
                path.lineTo(tx, ty)
                path.lineTo(tx - ux * len - nx * w / 2f, ty - uy * len - ny * w / 2f)
                Arrow(path, true, 0f)
            }
            else -> null
        }
    }

    /** [path] shortened by [start] and [end] units, so that a thick line does not poke out of its arrow head. */
    fun trimmed(path: Path, start: Float, end: Float): Path {
        if (start <= 0f && end <= 0f) return path
        val measure = PathMeasure(path, false)
        val length = measure.length
        if (length <= start + end + 1f) return path
        val out = Path()
        if (!measure.getSegment(start, length - end, out, true)) return path
        // More than one stretch of line: leave it as it is.
        if (measure.nextContour()) return path
        return out
    }

    /** [color] with its transparency taken out against white, for things that must be opaque. */
    fun opaque(color: Int): Int {
        val a = ColorMath.alphaOf(color)
        if (a == 255) return color
        fun mix(c: Int) = (c * a + 255 * (255 - a)) / 255
        return Color.rgb(mix(ColorMath.redOf(color)), mix(ColorMath.greenOf(color)), mix(ColorMath.blueOf(color)))
    }
}
