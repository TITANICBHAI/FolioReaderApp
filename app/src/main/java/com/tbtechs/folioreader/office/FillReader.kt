package com.tbtechs.folioreader.office

import kotlin.math.cos
import kotlin.math.sin

/** The first child of [props] that says how to fill something in, or null. */
internal fun fillElementOf(props: XmlNode?): XmlNode? {
    if (props == null) return null
    for (c in props.children) {
        when (c.name) {
            "solidFill", "gradFill", "blipFill", "pattFill", "noFill", "grpFill" -> return c
        }
    }
    return null
}

/**
 * Reads fills, lines and shadows. Colours are worked out against the colour map in force, and
 * the "placeholder colour" of a theme style is whatever the shape's style reference names.
 */
internal class FillReader(
    private val theme: Theme,
    private val colors: ColorResolver,
    private val rels: Relationships,
) {
    /** Reads a fill element. Null means the element says nothing usable (or "inherit from the group"). */
    fun fill(el: XmlNode, placeholder: Int?): Fill? = when (el.name) {
        "noFill" -> NoFill
        "solidFill" -> colors.resolveChild(el, placeholder)?.let { SolidFill(it) }
        "gradFill" -> gradient(el, placeholder)
        "pattFill" -> pattern(el, placeholder)
        "blipFill" -> picture(el)
        else -> null
    }

    /** The fill a style reference (`fillRef`, `bgRef`) leads to in the theme. */
    fun styleFill(ref: XmlNode?): Fill? {
        if (ref == null) return null
        val idx = ref.int("idx") ?: return null
        if (idx <= 0) return null
        val color = colors.resolveChild(ref)
        val entry = if (idx >= 1001) theme.backgroundStyles.getOrNull(idx - 1001) else theme.fillStyles.getOrNull(idx - 1)
        if (entry == null) return color?.let { SolidFill(it) }
        return fill(entry, color)
    }

    private fun gradient(el: XmlNode, placeholder: Int?): Fill? {
        val stops = ArrayList<GradStop>()
        el.child("gsLst")?.let { list ->
            for (gs in list.all("gs")) {
                val color = colors.resolveChild(gs, placeholder) ?: continue
                stops.add(GradStop((gs.float("pos") ?: 0f) / 100000f, color))
            }
        }
        if (stops.isEmpty()) return null
        if (stops.size == 1) return SolidFill(stops[0].color)
        stops.sortBy { it.pos }
        val path = el.child("path")
        if (path != null) {
            val rect = path.child("fillToRect")
            val l = rect?.float("l") ?: 50000f
            val t = rect?.float("t") ?: 50000f
            val r = rect?.float("r") ?: 50000f
            val b = rect?.float("b") ?: 50000f
            return GradientFill(stops, 0f, true, (l + (100000f - r)) / 200000f, (t + (100000f - b)) / 200000f)
        }
        val angle = (el.child("lin")?.float("ang") ?: 0f) / 60000f
        return GradientFill(stops, angle, false)
    }

    private fun pattern(el: XmlNode, placeholder: Int?): Fill {
        val fore = colors.resolveChild(el.child("fgClr"), placeholder) ?: 0xFF000000.toInt()
        val back = colors.resolveChild(el.child("bgClr"), placeholder) ?: 0xFFFFFFFF.toInt()
        return PatternFill(el.attr("prst") ?: "pct50", fore, back)
    }

    private fun picture(el: XmlNode): Fill? {
        val blip = el.child("blip") ?: return null
        val rel = rels[blip.attr("r:embed")] ?: return null
        if (rel.external) return null
        val alpha = (blip.child("alphaModFix")?.float("amt") ?: 100000f) / 100000f
        return PictureFill(rel.target, alpha.coerceIn(0f, 1f), el.child("tile") != null, cropOf(el.child("srcRect")))
    }

    /** Reads a `srcRect` element into fractions (left, top, right, bottom), or null if nothing is cut. */
    fun cropOf(rect: XmlNode?): FloatArray? {
        if (rect == null) return null
        val l = (rect.float("l") ?: 0f) / 100000f
        val t = (rect.float("t") ?: 0f) / 100000f
        val r = (rect.float("r") ?: 0f) / 100000f
        val b = (rect.float("b") ?: 0f) / 100000f
        if (l == 0f && t == 0f && r == 0f && b == 0f) return null
        // A crop that leaves nothing of the picture would draw nothing at all; ignore it.
        if (l + r >= 1f || t + b >= 1f) return null
        return floatArrayOf(l, t, r, b)
    }

    /**
     * A line made from [sources] (`ln` elements, the most specific first) and, below them all, the
     * theme line style that [styleRef] (`lnRef`) names. Returns null when there is no visible line.
     */
    fun line(sources: List<XmlNode?>, styleRef: XmlNode?): LineStyle? {
        val refColor = if (styleRef != null) colors.resolveChild(styleRef) else null
        val list = ArrayList<XmlNode>(sources.size + 1)
        for (s in sources) if (s != null) list.add(s)
        var themeEntry = false
        if (styleRef != null) {
            val idx = styleRef.int("idx") ?: 0
            if (idx >= 1) {
                val entry = theme.lineStyles.getOrNull(idx - 1)
                if (entry != null) {
                    list.add(entry)
                    themeEntry = true
                }
            }
        }
        var color: Int? = null
        var found = false
        for (ln in list) {
            val el = fillElementOf(ln) ?: continue
            found = true
            when (val f = fill(el, refColor)) {
                is SolidFill -> color = f.color
                is GradientFill -> color = f.stops.firstOrNull()?.color
                is PatternFill -> color = f.foreground
                else -> return null
            }
            break
        }
        if (!found) {
            // A style that names a line but whose theme has no definition for it: use the colour alone.
            if (styleRef != null && !themeEntry && (styleRef.int("idx") ?: 0) >= 1 && refColor != null) color = refColor else return null
        }
        val lineColor = color ?: return null

        var width = 9525L
        for (ln in list) {
            val w = ln.long("w")
            if (w != null) {
                width = w
                break
            }
        }
        var dash = "solid"
        for (ln in list) {
            val preset = ln.child("prstDash")
            if (preset != null) {
                dash = preset.attr("val") ?: "solid"
                break
            }
            if (ln.child("custDash") != null) {
                dash = "dash"
                break
            }
        }
        var cap = "flat"
        for (ln in list) {
            val c = ln.attr("cap")
            if (c != null) {
                cap = c
                break
            }
        }
        var join = "round"
        outer@ for (ln in list) {
            for (j in ln.children) {
                if (j.name == "round" || j.name == "bevel" || j.name == "miter") {
                    join = j.name
                    break@outer
                }
            }
        }
        var head: ArrowHead? = null
        var tail: ArrowHead? = null
        for (ln in list) {
            val h = ln.child("headEnd")
            if (h != null) {
                head = arrow(h)
                break
            }
        }
        for (ln in list) {
            val t = ln.child("tailEnd")
            if (t != null) {
                tail = arrow(t)
                break
            }
        }
        return LineStyle(width.toDouble(), lineColor, dash, cap, join, head, tail)
    }

    private fun arrow(el: XmlNode): ArrowHead? {
        val type = el.attr("type") ?: return null
        if (type == "none") return null
        return ArrowHead(type, sizeIndex(el.attr("w")), sizeIndex(el.attr("len")))
    }

    private fun sizeIndex(value: String?): Int = when (value) {
        "sm" -> 0
        "lg" -> 2
        else -> 1
    }

    /** The outer shadow in an `effectLst`, in EMU, or null. */
    fun shadow(effects: XmlNode?): Shadow? {
        val shadow = effects?.child("outerShdw") ?: return null
        val blur = shadow.double("blurRad") ?: 0.0
        val distance = shadow.double("dist") ?: 0.0
        val direction = Math.toRadians((shadow.double("dir") ?: 0.0) / 60000.0)
        val color = colors.resolveChild(shadow) ?: 0x66000000
        return Shadow(distance * cos(direction), distance * sin(direction), blur, color)
    }
}
