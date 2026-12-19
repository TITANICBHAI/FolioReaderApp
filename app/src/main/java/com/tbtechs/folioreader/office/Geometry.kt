package com.tbtechs.folioreader.office

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** How a path is filled: as the shape's fill, not at all, or a lighter or darker version of it. */
object FillMode {
    const val NORMAL = 0
    const val NONE = 1
    const val LIGHTEN = 2
    const val LIGHTEN_LESS = 3
    const val DARKEN = 4
    const val DARKEN_LESS = 5
}

/** One step of an outline definition. [args] are numbers or names of guides. */
class GeoCmd(val op: Char, val args: List<String>)

class PathDef(val w: Double, val h: Double, val fill: Int, val stroke: Boolean, val cmds: List<GeoCmd>)

/**
 * A shape outline as the Office file format defines it: adjust values, formulas ("guides"), the
 * rectangle for text and the paths. Presets come from a bundled file; custom shapes are in the slide.
 */
class GeoDef(
    val adjusts: List<Pair<String, String>>,
    val guides: List<Pair<String, String>>,
    val textRect: List<String>?,
    val paths: List<PathDef>,
) {
    companion object {
        /** Reads a `custGeom` element. */
        fun fromXml(node: XmlNode): GeoDef {
            val adjusts = ArrayList<Pair<String, String>>()
            node.child("avLst")?.let { list ->
                for (gd in list.all("gd")) {
                    adjusts.add((gd.attr("name") ?: continue) to (gd.attr("fmla") ?: continue))
                }
            }
            val guides = ArrayList<Pair<String, String>>()
            node.child("gdLst")?.let { list ->
                for (gd in list.all("gd")) {
                    guides.add((gd.attr("name") ?: continue) to (gd.attr("fmla") ?: continue))
                }
            }
            val rect = node.child("rect")?.let {
                listOf(it.attr("l") ?: "l", it.attr("t") ?: "t", it.attr("r") ?: "r", it.attr("b") ?: "b")
            }
            val paths = ArrayList<PathDef>()
            node.child("pathLst")?.let { list ->
                for (path in list.all("path")) {
                    val fill = when (path.attr("fill")) {
                        "none" -> FillMode.NONE
                        "lighten" -> FillMode.LIGHTEN
                        "lightenLess" -> FillMode.LIGHTEN_LESS
                        "darken" -> FillMode.DARKEN
                        "darkenLess" -> FillMode.DARKEN_LESS
                        else -> FillMode.NORMAL
                    }
                    val cmds = ArrayList<GeoCmd>()
                    for (c in path.children) {
                        val points = c.all("pt").map { listOf(it.attr("x") ?: "0", it.attr("y") ?: "0") }.flatten()
                        when (c.name) {
                            "moveTo" -> cmds.add(GeoCmd('M', points))
                            "lnTo" -> cmds.add(GeoCmd('L', points))
                            "cubicBezTo" -> cmds.add(GeoCmd('C', points))
                            "quadBezTo" -> cmds.add(GeoCmd('Q', points))
                            "arcTo" -> cmds.add(
                                GeoCmd('A', listOf(c.attr("wR") ?: "0", c.attr("hR") ?: "0", c.attr("stAng") ?: "0", c.attr("swAng") ?: "0")),
                            )
                            "close" -> cmds.add(GeoCmd('Z', emptyList()))
                        }
                    }
                    paths.add(PathDef(path.double("w") ?: 0.0, path.double("h") ?: 0.0, fill, path.attr("stroke") != "0" && path.attr("stroke") != "false", cmds))
                }
            }
            return GeoDef(adjusts, guides, rect, paths)
        }
    }
}

/** The bundled definitions of the ~190 preset shapes (see tools/gen_presets.py for the format). */
class PresetLibrary(private val text: String) {
    private val cache = HashMap<String, GeoDef?>()

    @Synchronized
    fun get(name: String): GeoDef? {
        if (cache.containsKey(name)) return cache[name]
        val def = load(name)
        cache[name] = def
        return def
    }

    private fun load(name: String): GeoDef? {
        val marker = "@$name\n"
        val at = if (text.startsWith(marker)) 0 else text.indexOf("\n$marker").let { if (it < 0) -1 else it + 1 }
        if (at < 0) return null
        val start = at + marker.length
        val end = text.indexOf("\n@", start).let { if (it < 0) text.length else it }
        val adjusts = ArrayList<Pair<String, String>>()
        val guides = ArrayList<Pair<String, String>>()
        var rect: List<String>? = null
        val paths = ArrayList<PathDef>()
        var cmds: ArrayList<GeoCmd>? = null
        var header: List<String> = emptyList()
        fun finish() {
            val list = cmds ?: return
            val fill = when (header.getOrNull(2)) {
                "x" -> FillMode.NONE
                "l" -> FillMode.LIGHTEN
                "m" -> FillMode.LIGHTEN_LESS
                "d" -> FillMode.DARKEN
                "e" -> FillMode.DARKEN_LESS
                else -> FillMode.NORMAL
            }
            paths.add(PathDef(header.getOrNull(0)?.toDoubleOrNull() ?: 0.0, header.getOrNull(1)?.toDoubleOrNull() ?: 0.0, fill, header.getOrNull(3) != "0", list))
            cmds = null
        }
        for (line in text.substring(start, end).split('\n')) {
            if (line.length < 1) continue
            val parts = line.split(' ')
            when (parts[0]) {
                "a" -> adjusts.add(parts[1] to parts.drop(2).joinToString(" "))
                "g" -> guides.add(parts[1] to parts.drop(2).joinToString(" "))
                "t" -> rect = parts.drop(1)
                "p" -> {
                    finish()
                    header = parts.drop(1)
                    cmds = ArrayList()
                }
                "M", "L", "C", "Q", "A" -> cmds?.add(GeoCmd(parts[0][0], parts.drop(1)))
                "Z" -> cmds?.add(GeoCmd('Z', emptyList()))
            }
        }
        finish()
        return GeoDef(adjusts, guides, rect, paths)
    }
}

/** A drawable outline in layout units, relative to the shape's top left corner. */
class GeoPath(val ops: ByteArray, val points: FloatArray, val fill: Int, val stroke: Boolean) {
    companion object {
        const val MOVE: Byte = 0
        const val LINE: Byte = 1
        const val CUBIC: Byte = 2
        const val QUAD: Byte = 3
        const val CLOSE: Byte = 4
    }

    /** The first and last segments as (x0, y0, x1, y1), for arrow heads; null if the path has none. */
    fun startSegment(): FloatArray? {
        var p = 0
        var sx = 0f
        var sy = 0f
        var started = false
        for (op in ops) {
            when (op) {
                MOVE -> {
                    sx = points[p]
                    sy = points[p + 1]
                    started = true
                    p += 2
                }
                LINE -> if (started) return floatArrayOf(sx, sy, points[p], points[p + 1])
                CUBIC -> if (started) return floatArrayOf(sx, sy, firstDistinct(sx, sy, p, 3), firstDistinctY(sx, sy, p, 3))
                QUAD -> if (started) return floatArrayOf(sx, sy, firstDistinct(sx, sy, p, 2), firstDistinctY(sx, sy, p, 2))
                else -> {}
            }
            if (op == LINE) p += 2 else if (op == CUBIC) p += 6 else if (op == QUAD) p += 4
        }
        return null
    }

    // The control point that gives a bezier its start direction: the first one that is not on the start point.
    private fun firstDistinct(sx: Float, sy: Float, p: Int, count: Int): Float {
        for (k in 0 until count) {
            val x = points[p + k * 2]
            val y = points[p + k * 2 + 1]
            if (abs(x - sx) > 0.01f || abs(y - sy) > 0.01f) return x
        }
        return points[p + (count - 1) * 2]
    }

    private fun firstDistinctY(sx: Float, sy: Float, p: Int, count: Int): Float {
        for (k in 0 until count) {
            val x = points[p + k * 2]
            val y = points[p + k * 2 + 1]
            if (abs(x - sx) > 0.01f || abs(y - sy) > 0.01f) return y
        }
        return points[p + (count - 1) * 2 + 1]
    }

    fun endSegment(): FloatArray? {
        // Walk the path remembering the last two distinct points that were drawn.
        var p = 0
        var cx = 0f
        var cy = 0f
        var ex = 0f
        var ey = 0f
        var px = 0f
        var py = 0f
        var any = false
        for (op in ops) {
            when (op) {
                MOVE -> {
                    cx = points[p]
                    cy = points[p + 1]
                    p += 2
                }
                LINE -> {
                    px = cx
                    py = cy
                    cx = points[p]
                    cy = points[p + 1]
                    ex = cx
                    ey = cy
                    any = true
                    p += 2
                }
                CUBIC -> {
                    // Direction at the end comes from the last control point.
                    px = points[p + 2]
                    py = points[p + 3]
                    if (abs(points[p + 4] - px) < 0.01f && abs(points[p + 5] - py) < 0.01f) {
                        px = points[p]
                        py = points[p + 1]
                    }
                    cx = points[p + 4]
                    cy = points[p + 5]
                    ex = cx
                    ey = cy
                    any = true
                    p += 6
                }
                QUAD -> {
                    px = points[p]
                    py = points[p + 1]
                    cx = points[p + 2]
                    cy = points[p + 3]
                    ex = cx
                    ey = cy
                    any = true
                    p += 4
                }
                else -> {}
            }
        }
        return if (any) floatArrayOf(px, py, ex, ey) else null
    }
}

/** [textLeft]..[textBottom] is the rectangle for text, in layout units from the shape's corner. */
class GeoResult(
    val paths: List<GeoPath>,
    val textLeft: Float, val textTop: Float, val textRight: Float, val textBottom: Float,
)

object Geometry {
    /** EMU per layout unit: layout units are tenths of a point and a point is 12700 EMU. */
    const val EMU_PER_UNIT = 1270.0

    fun build(def: GeoDef, widthEmu: Double, heightEmu: Double, overrides: Map<String, String>? = null): GeoResult {
        val ctx = GuideContext(widthEmu, heightEmu)
        for ((name, formula) in def.adjusts) {
            val own = overrides?.get(name)
            ctx.vars[name] = ctx.eval(own ?: formula)
        }
        if (overrides != null) {
            // Adjust values the shape sets for names the definition does not declare are still usable.
            for ((name, formula) in overrides) if (!ctx.vars.containsKey(name)) ctx.vars[name] = ctx.eval(formula)
        }
        for ((name, formula) in def.guides) ctx.vars[name] = ctx.eval(formula)

        val unitsW = (widthEmu / EMU_PER_UNIT).toFloat()
        val unitsH = (heightEmu / EMU_PER_UNIT).toFloat()
        val rect = def.textRect
        val tl: Float
        val tt: Float
        val tr: Float
        val tb: Float
        if (rect != null && rect.size == 4) {
            tl = limited(ctx.value(rect[0]) / EMU_PER_UNIT)
            tt = limited(ctx.value(rect[1]) / EMU_PER_UNIT)
            tr = limited(ctx.value(rect[2]) / EMU_PER_UNIT)
            tb = limited(ctx.value(rect[3]) / EMU_PER_UNIT)
        } else {
            tl = 0f
            tt = 0f
            tr = unitsW
            tb = unitsH
        }
        val paths = ArrayList<GeoPath>(def.paths.size)
        for (path in def.paths) paths.add(buildPath(ctx, path, unitsW, unitsH))
        return GeoResult(paths, tl, tt, max(tl, tr), max(tt, tb))
    }

    private fun buildPath(ctx: GuideContext, def: PathDef, unitsW: Float, unitsH: Float): GeoPath {
        val pw = if (def.w > 0.0) def.w else ctx.w
        val ph = if (def.h > 0.0) def.h else ctx.h
        val sx = if (pw > 0.0) unitsW / pw else 0.0
        val sy = if (ph > 0.0) unitsH / ph else 0.0
        var ops = ByteArray(def.cmds.size * 4 + 8)
        var opCount = 0
        var pts = FloatArray(def.cmds.size * 6 + 16)
        var ptCount = 0

        fun addOp(op: Byte) {
            if (opCount == ops.size) ops = ops.copyOf(ops.size * 2)
            ops[opCount++] = op
        }

        fun addPoint(x: Double, y: Double) {
            if (ptCount + 2 > pts.size) pts = pts.copyOf(pts.size * 2)
            pts[ptCount++] = limited(x * sx)
            pts[ptCount++] = limited(y * sy)
        }

        var cx = 0.0
        var cy = 0.0
        var startX = 0.0
        var startY = 0.0
        for (cmd in def.cmds) {
            val a = cmd.args
            when (cmd.op) {
                'M' -> if (a.size >= 2) {
                    cx = ctx.value(a[0])
                    cy = ctx.value(a[1])
                    startX = cx
                    startY = cy
                    addOp(GeoPath.MOVE)
                    addPoint(cx, cy)
                }
                'L' -> if (a.size >= 2) {
                    cx = ctx.value(a[0])
                    cy = ctx.value(a[1])
                    addOp(GeoPath.LINE)
                    addPoint(cx, cy)
                }
                'C' -> if (a.size >= 6) {
                    addOp(GeoPath.CUBIC)
                    for (k in 0 until 3) addPoint(ctx.value(a[k * 2]), ctx.value(a[k * 2 + 1]))
                    cx = ctx.value(a[4])
                    cy = ctx.value(a[5])
                }
                'Q' -> if (a.size >= 4) {
                    addOp(GeoPath.QUAD)
                    for (k in 0 until 2) addPoint(ctx.value(a[k * 2]), ctx.value(a[k * 2 + 1]))
                    cx = ctx.value(a[2])
                    cy = ctx.value(a[3])
                }
                'A' -> if (a.size >= 4) {
                    val rx = ctx.value(a[0])
                    val ry = ctx.value(a[1])
                    // A file can name any angle; one full turn is the most an arc can use.
                    val start = (ctx.value(a[2]) / 60000.0 * PI / 180.0) % (2.0 * PI)
                    val sweep = (ctx.value(a[3]) / 60000.0 * PI / 180.0).coerceIn(-2.0 * PI, 2.0 * PI)
                    if (rx > 0.0 && ry > 0.0 && sweep != 0.0) {
                        // Angles in the file are visual angles; the curve needs the matching parametric ones.
                        val t0 = parametric(start, rx, ry)
                        val t1 = parametric(start + sweep, rx, ry)
                        val total = t1 - t0
                        val centerX = cx - rx * cos(t0)
                        val centerY = cy - ry * sin(t0)
                        val segments = max(1, ceil(abs(total) / (PI / 2.0) - 1e-9).toInt())
                        val delta = total / segments
                        val k = 4.0 / 3.0 * tan(delta / 4.0)
                        var t = t0
                        for (s in 0 until segments) {
                            val t2 = t + delta
                            val x0 = centerX + rx * cos(t)
                            val y0 = centerY + ry * sin(t)
                            val x3 = centerX + rx * cos(t2)
                            val y3 = centerY + ry * sin(t2)
                            addOp(GeoPath.CUBIC)
                            addPoint(x0 - k * rx * sin(t), y0 + k * ry * cos(t))
                            addPoint(x3 + k * rx * sin(t2), y3 - k * ry * cos(t2))
                            addPoint(x3, y3)
                            t = t2
                        }
                        cx = centerX + rx * cos(t1)
                        cy = centerY + ry * sin(t1)
                    }
                }
                'Z' -> {
                    addOp(GeoPath.CLOSE)
                    cx = startX
                    cy = startY
                }
            }
        }
        return GeoPath(ops.copyOf(opCount), pts.copyOf(ptCount), def.fill, def.stroke)
    }

    /** Nothing a slide can show lies further than this (in layout units) from the shape; absurd values are cut back. */
    private const val LIMIT = 2.0e6

    private fun limited(v: Double): Float = if (v.isNaN()) 0f else v.coerceIn(-LIMIT, LIMIT).toFloat()

    /** The parametric angle of the point of an ellipse that is seen at [visual] from its centre. */
    private fun parametric(visual: Double, rx: Double, ry: Double): Double {
        val base = atan2(rx * sin(visual), ry * cos(visual))
        val turns = ((visual - base) / (2.0 * PI)).roundToInt()
        return base + turns * 2.0 * PI
    }

    /** Guide values for one shape. */
    class GuideContext(val w: Double, val h: Double) {
        val vars = HashMap<String, Double>()
        private val ss = min(w, h)
        private val ls = max(w, h)

        fun value(token: String?): Double {
            if (token == null || token.isEmpty()) return 0.0
            val c = token[0]
            if (c == '-' || c == '.' || (c in '0'..'9' && !isBuiltinName(token))) {
                token.toDoubleOrNull()?.let { return if (it.isFinite()) it else 0.0 }
            }
            vars[token]?.let { return it }
            val b = builtin(token)
            if (b != null) {
                vars[token] = b
                return b
            }
            return 0.0
        }

        // "3cd4" and "5cd8" start with a digit but are names, not numbers.
        private fun isBuiltinName(token: String): Boolean = token.endsWith("cd4") || token.endsWith("cd8") || token.endsWith("cd2")

        private fun builtin(name: String): Double? {
            when (name) {
                "l", "t" -> return 0.0
                "r", "w" -> return w
                "b", "h" -> return h
                "hc" -> return w / 2
                "vc" -> return h / 2
                "ss" -> return ss
                "ls" -> return ls
                "cd2" -> return 10800000.0
                "cd4" -> return 5400000.0
                "cd8" -> return 2700000.0
                "3cd4" -> return 16200000.0
                "3cd8" -> return 8100000.0
                "5cd8" -> return 13500000.0
                "7cd8" -> return 18900000.0
            }
            if (name.length > 2) {
                val divisor = name.substring(if (name.startsWith("ssd")) 3 else 2).toIntOrNull()
                if (divisor != null && divisor != 0) {
                    if (name.startsWith("wd")) return w / divisor
                    if (name.startsWith("hd")) return h / divisor
                    if (name.startsWith("ssd")) return ss / divisor
                }
            }
            return null
        }

        private fun toRadians(angle60k: Double): Double = angle60k / 60000.0 * PI / 180.0

        private fun toAngle(radians: Double): Double = radians * 180.0 / PI * 60000.0

        fun eval(formula: String): Double {
            val parts = formula.trim().split(' ').filter { it.isNotEmpty() }
            if (parts.isEmpty()) return 0.0
            val x = value(parts.getOrNull(1))
            val y = value(parts.getOrNull(2))
            val z = value(parts.getOrNull(3))
            val result = when (parts[0]) {
                "val" -> x
                "*/" -> if (z == 0.0) 0.0 else x * y / z
                "+-" -> x + y - z
                "+/" -> if (z == 0.0) 0.0 else (x + y) / z
                "?:" -> if (x > 0.0) y else z
                "abs" -> abs(x)
                "sqrt" -> sqrt(max(0.0, x))
                "max" -> max(x, y)
                "min" -> min(x, y)
                "pin" -> if (y < x) x else if (y > z) z else y
                "mod" -> sqrt(x * x + y * y + z * z)
                "sin" -> x * sin(toRadians(y))
                "cos" -> x * cos(toRadians(y))
                "tan" -> x * tan(toRadians(y))
                "at2" -> toAngle(atan2(y, x))
                "cat2" -> x * cos(atan2(z, y))
                "sat2" -> x * sin(atan2(z, y))
                else -> 0.0
            }
            // Huge or undefined results (a file can say anything) must not spread through the outline.
            return if (result.isFinite()) result else 0.0
        }
    }
}
