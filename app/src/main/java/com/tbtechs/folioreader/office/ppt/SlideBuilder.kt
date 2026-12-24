package com.tbtechs.folioreader.office.ppt

import com.tbtechs.folioreader.office.ArrowHead
import com.tbtechs.folioreader.office.AutoShape
import com.tbtechs.folioreader.office.BodyStyle
import com.tbtechs.folioreader.office.Bullet
import com.tbtechs.folioreader.office.EMU_PER_POINT
import com.tbtechs.folioreader.office.Fill
import com.tbtechs.folioreader.office.GeoSpec
import com.tbtechs.folioreader.office.GradStop
import com.tbtechs.folioreader.office.GradientFill
import com.tbtechs.folioreader.office.LineStyle
import com.tbtechs.folioreader.office.LinkTarget
import com.tbtechs.folioreader.office.NoFill
import com.tbtechs.folioreader.office.ParaStyle
import com.tbtechs.folioreader.office.PictureFill
import com.tbtechs.folioreader.office.PictureShape
import com.tbtechs.folioreader.office.RunStyle
import com.tbtechs.folioreader.office.Shadow
import com.tbtechs.folioreader.office.SlideShape
import com.tbtechs.folioreader.office.SolidFill
import com.tbtechs.folioreader.office.TextBody
import com.tbtechs.folioreader.office.TextParagraph
import com.tbtechs.folioreader.office.TextRun
import com.tbtechs.folioreader.office.Xfrm
import com.tbtechs.folioreader.office.bulletText

private const val EMU_PER_MASTER_UNIT = 1587.5
private const val POINTS_PER_MASTER_UNIT = 0.125f

/** Where a group's own coordinates lie on the slide, and how the groups around mirror them. */
private class Space(
    val fromX: Double,
    val fromY: Double,
    val scaleX: Double,
    val scaleY: Double,
    val toX: Double,
    val toY: Double,
    val width: Double,
    val height: Double,
    val flipH: Boolean,
    val flipV: Boolean,
) {
    companion object {
        val SLIDE = Space(0.0, 0.0, 1.0, 1.0, 0.0, 0.0, 0.0, 0.0, false, false)
    }
}

/** Turns the shapes of one slide, and those of its master, into what the renderer draws. */
internal class SlideBuilder(
    private val reader: PptReader,
    private val scheme: IntArray,
    private val master: Master,
    private val footers: Footers,
    private val slideNumber: Int,
    private val outline: List<TextSource>,
) {
    val shapes = ArrayList<SlideShape>()

    /** The master's shapes that show through on its slides. [own] are the placeholders the slide has itself. */
    fun decorations(drawing: Drawing, own: Set<Int>) {
        for (shape in drawing.shapes) {
            val wanted = when (shape.placement) {
                0 -> true
                MASTER_DATE -> footers.flags and HAS_DATE != 0 && MASTER_DATE !in own
                MASTER_NUMBER -> footers.flags and HAS_NUMBER != 0 && MASTER_NUMBER !in own
                MASTER_FOOTER -> footers.flags and HAS_FOOTER != 0 && MASTER_FOOTER !in own
                // Titles and bodies on a master are patterns for the slides, not things on them.
                else -> false
            }
            if (wanted) add(shape, Space.SLIDE, 0)
        }
    }

    fun add(members: List<RawShape>) {
        for (shape in members) add(shape, Space.SLIDE, 0)
    }

    private fun add(shape: RawShape, space: Space, depth: Int) {
        if (shape.deleted || depth > MOST_DEPTH || shapes.size >= MOST_SHAPES) return
        val inherited = inherited(shape)
        var properties = shape.properties
        for (above in inherited) properties = properties.over(above.properties)
        if (properties.flag(HIDDEN, 0x2) == true) return
        val anchor = shape.anchor ?: inherited.firstNotNullOfOrNull { it.anchor } ?: return
        val box = place(anchor, space, properties)

        if (shape.isGroup) {
            val bounds = shape.groupBounds ?: return
            val wide = (bounds[2] - bounds[0]).toDouble()
            val high = (bounds[3] - bounds[1]).toDouble()
            val inside = Space(
                bounds[0].toDouble(), bounds[1].toDouble(),
                if (wide != 0.0) box[2] / wide else 1.0, if (high != 0.0) box[3] / high else 1.0,
                box[0], box[1], box[2], box[3],
                space.flipH != shape.flipH, space.flipV != shape.flipV,
            )
            for (member in shape.members) add(member, inside, depth + 1)
            return
        }

        val xf = Xfrm(
            box[0] * EMU_PER_MASTER_UNIT, box[1] * EMU_PER_MASTER_UNIT,
            box[2] * EMU_PER_MASTER_UNIT, box[3] * EMU_PER_MASTER_UNIT,
            rotationOf(properties), space.flipH != shape.flipH, space.flipV != shape.flipV,
        )
        val line = lineOf(shape, properties)
        val shadow = shadowOf(properties)
        val link = shapeLink(shape)
        val name = "Shape ${shape.id}"
        val picture = properties.get(PICTURE)
        if (picture != null && picture > 0) {
            val crop = floatArrayOf(
                fraction(properties, CROP_LEFT), fraction(properties, CROP_TOP),
                fraction(properties, CROP_RIGHT), fraction(properties, CROP_BOTTOM),
            )
            shapes.add(
                PictureShape(
                    xf, name, "blip/$picture", crop.takeIf { c -> c.any { it != 0f } }, Outlines.of(shape), line,
                    shadow, 1f, properties.flag(PICTURE_FLAGS, 0x4) == true, link,
                ),
            )
            return
        }
        val geometry: GeoSpec = Outlines.of(shape)
        val fill = fillOf(shape, properties)
        val isLine = shape.kind in LINE_KINDS
        val text = if (isLine) null else textOf(shape, properties)
        if ((fill == null || fill == NoFill) && line == null && text == null && link == null) return
        shapes.add(
            AutoShape(
                xf, name, geometry, if (isLine) NoFill else fill, line, shadow, text, link,
                shape.placement in TITLE_PLACEMENTS,
            ),
        )
    }

    /** The master shapes [shape] takes its looks from, nearest first. */
    private fun inherited(shape: RawShape): List<RawShape> {
        val result = ArrayList<RawShape>()
        var next = shape.properties.get(BASED_ON)
        while (next != null && result.size < 4) {
            val found = master.byId[next] ?: break
            if (found === shape || found in result) break
            result.add(found)
            next = found.properties.get(BASED_ON)
        }
        return result
    }

    /** The shape's box on the slide as x, y, width, height in master units. */
    private fun place(anchor: IntArray, space: Space, properties: Properties): DoubleArray {
        var x = space.toX + (anchor[0] - space.fromX) * space.scaleX
        var y = space.toY + (anchor[1] - space.fromY) * space.scaleY
        var w = (anchor[2] - anchor[0]) * space.scaleX
        var h = (anchor[3] - anchor[1]) * space.scaleY
        // Shapes turned on their side are stored with the box they cover after turning.
        val turn = rotationOf(properties)
        if ((turn >= 45 && turn < 135) || (turn >= 225 && turn < 315)) {
            x += (w - h) / 2
            y += (h - w) / 2
            w = h.also { h = w }
        }
        if (space.flipH) x = 2 * space.toX + space.width - x - w
        if (space.flipV) y = 2 * space.toY + space.height - y - h
        return doubleArrayOf(x, y, w, h)
    }

    private fun rotationOf(properties: Properties): Double {
        val degrees = properties.get(ROTATION, 0) / 65536.0
        return ((degrees % 360) + 360) % 360
    }

    private fun fraction(properties: Properties, id: Int): Float = properties.get(id, 0) / 65536f

    // ---- Colours, fills, lines ----

    private fun color(reference: Int, opacity: Int = FULL, properties: Properties? = null): Int {
        val flags = reference ushr 24
        val rgb = when {
            flags and 0x08 != 0 -> scheme[(reference and 0xFF).coerceIn(0, 7)]
            // "The same as the fill" and its like; the changes made to it are not applied.
            flags and 0x10 != 0 -> properties?.get(FILL_COLOR)?.takeIf { it ushr 24 and 0x10 == 0 }?.let { color(it) }
                ?: scheme[TEXT_COLOR]
            else -> (reference and 0xFF shl 16) or (reference and 0xFF00) or (reference ushr 16 and 0xFF)
        }
        val alpha = (opacity.coerceIn(0, FULL).toLong() * 255 / FULL).toInt()
        return (alpha shl 24) or (rgb and 0xFFFFFF)
    }

    private fun plain(shape: RawShape): Boolean =
        shape.placement == 0 && shape.kind != PICTURE_FRAME && shape.kind != TEXT_BOX

    fun background(shape: RawShape?): Fill {
        val properties = shape?.properties ?: return SolidFill(scheme[0])
        return paint(properties) ?: SolidFill(scheme[0])
    }

    private fun fillOf(shape: RawShape, properties: Properties): Fill? {
        if (shape.kind in LINE_KINDS) return NoFill
        val filled = properties.flag(FILL_FLAGS, 0x10) ?: plain(shape)
        return if (filled) paint(properties) else NoFill
    }

    private fun paint(properties: Properties): Fill? {
        val opacity = properties.get(FILL_OPACITY, FULL)
        val front = color(properties.get(FILL_COLOR, WHITE), opacity, properties)
        val back = color(properties.get(FILL_BACK_COLOR, WHITE), properties.get(FILL_BACK_OPACITY, opacity), properties)
        return when (val kind = properties.get(FILL_TYPE, 0)) {
            2, 3 -> {
                val blip = properties.get(FILL_PICTURE)
                if (blip != null && blip > 0) {
                    PictureFill("blip/$blip", (opacity.coerceIn(0, FULL) / FULL.toFloat()), kind == 2, null)
                } else {
                    SolidFill(front)
                }
            }
            4, 5, 6, 7, 9 -> gradient(properties, kind == 5 || kind == 6, front, back)
            else -> SolidFill(front)
        }
    }

    private fun gradient(properties: Properties, radial: Boolean, front: Int, back: Int): Fill {
        val focus = properties.get(FILL_FOCUS, 0).coerceIn(-100, 100)
        // The focus says where along the way the first colour is; a negative one swaps the two.
        val first = if (focus < 0) back else front
        val second = if (focus < 0) front else back
        val at = kotlin.math.abs(focus) / 100f
        val stops = when {
            at <= 0f -> listOf(GradStop(0f, first), GradStop(1f, second))
            at >= 1f -> listOf(GradStop(0f, second), GradStop(1f, first))
            else -> listOf(GradStop(0f, second), GradStop(at, first), GradStop(1f, second))
        }
        val angle = 90f + properties.get(FILL_ANGLE, 0) / 65536f
        return GradientFill(stops, angle, radial)
    }

    private fun lineOf(shape: RawShape, properties: Properties): LineStyle? {
        val on = properties.flag(LINE_FLAGS, 0x8) ?: plain(shape)
        if (!on) return null
        val dash = DASHES.getOrElse(properties.get(LINE_DASH, 0)) { "solid" }
        fun arrow(type: Int, width: Int, length: Int): ArrowHead? {
            val name = ARROWS.getOrNull(properties.get(type, 0)) ?: return null
            if (name.isEmpty()) return null
            return ArrowHead(name, properties.get(width, 1).coerceIn(0, 2), properties.get(length, 1).coerceIn(0, 2))
        }
        return LineStyle(
            properties.get(LINE_WIDTH, 9525).coerceAtLeast(0).toDouble(),
            color(properties.get(LINE_COLOR, 0), properties.get(LINE_OPACITY, FULL), properties),
            dash,
            when (properties.get(LINE_CAP, 2)) {
                0 -> "rnd"
                1 -> "sq"
                else -> "flat"
            },
            when (properties.get(LINE_JOIN, 2)) {
                0 -> "bevel"
                1 -> "miter"
                else -> "round"
            },
            arrow(0x1D0, 0x1D2, 0x1D3),
            arrow(0x1D1, 0x1D4, 0x1D5),
        )
    }

    private fun shadowOf(properties: Properties): Shadow? {
        if (properties.flag(SHADOW_FLAGS, 0x2) != true) return null
        return Shadow(
            properties.get(0x205, 25400).toDouble(), properties.get(0x206, 25400).toDouble(), 0.0,
            color(properties.get(0x201, 0x808080), properties.get(0x204, FULL), properties),
        )
    }

    // ---- Links ----

    private fun target(info: Record?): LinkTarget? {
        val atom = info?.child(Type.INTERACTIVE_ATOM) ?: return null
        if (atom.u8(8) != ACTION_HYPERLINK) return null
        val (address, place) = reader.hyperlinks[atom.u32(4)] ?: return null
        // A link to a slide is written "id,number,name".
        val slide = place?.split(',')?.getOrNull(1)?.trim()?.toIntOrNull()
        if (slide != null && slide > 0) return LinkTarget(null, slide - 1)
        val uri = address?.takeIf { a -> SCHEMES.any { a.startsWith(it, ignoreCase = true) } } ?: return null
        return LinkTarget(uri, -1)
    }

    private fun shapeLink(shape: RawShape): LinkTarget? = target(shape.clientData?.child(Type.INTERACTIVE_INFO))

    // ---- Text ----

    private fun sourceOf(shape: RawShape): TextSource? {
        val box = shape.textbox ?: return null
        val reference = box.child(Type.OUTLINE_TEXT_REF)
        if (reference != null) return outline.getOrNull(reference.u32(0))
        return TextSource.of(box.children).firstOrNull()
    }

    private fun textOf(shape: RawShape, properties: Properties): TextBody? {
        val source = sourceOf(shape) ?: return null
        val text = source.text
        if (text.isEmpty()) return null

        val kind = source.kind
        val levels = master.styles[kind]
        val formatting = source.atom(Type.STYLE_TEXT)?.let { TextStyles.runs(it, text.length) }
        val paragraphRuns = formatting?.first.orEmpty()
        val charRuns = formatting?.second.orEmpty()
        val ruler = source.atom(Type.TEXT_RULER)?.let { TextStyles.ruler(it) }

        // The run that covers each position, found by walking along as the text is.
        var paraIndex = 0
        var paraEnd = paragraphRuns.firstOrNull()?.count ?: Int.MAX_VALUE
        fun paragraphAt(at: Int): ParaRun? {
            while (at >= paraEnd && paraIndex < paragraphRuns.size - 1) paraEnd += paragraphRuns[++paraIndex].count
            return paragraphRuns.getOrNull(paraIndex)
        }
        var charIndex = 0
        var charEnd = charRuns.firstOrNull()?.count ?: Int.MAX_VALUE
        fun charsAt(at: Int): CharProps {
            while (at >= charEnd && charIndex < charRuns.size - 1) charEnd += charRuns[++charIndex].count
            return charRuns.getOrNull(charIndex)?.props ?: CharProps()
        }

        val fields = fieldsOf(source)
        val links = linksOf(source)
        val paragraphs = ArrayList<TextParagraph>()
        var start = 0
        while (start <= text.length && paragraphs.size < MOST_PARAGRAPHS) {
            var end = text.indexOf('\r', start)
            if (end < 0) end = text.length
            val run = paragraphAt(start)
            val level = run?.level ?: 0
            val style = levels[level]
            var para = run?.props ?: ParaProps()
            ruler?.let { para = para.over(it[level]) }
            para = para.over(style.para)

            val runs = ArrayList<TextRun>()
            var firstSize = 0f
            var at = start
            while (at < end) {
                val props = charsAt(at).over(style.chars)
                val link = links.firstOrNull { at >= it.first && at < it.second }
                val field = fields[at]
                if (field != null) {
                    val look = runStyle(props, link?.third)
                    if (firstSize == 0f) firstSize = look.size
                    runs.add(TextRun(field, look, link?.third))
                    at++
                    continue
                }
                if (text[at] == '\u000B') {
                    runs.add(TextRun("\n", runStyle(props, null), null))
                    at++
                    continue
                }
                // As far as the formatting, the link and plain characters go on.
                var stop = minOf(end, charEnd)
                if (link != null) stop = minOf(stop, link.second)
                for (other in links) if (other.first > at) stop = minOf(stop, other.first)
                var next = at + 1
                while (next < stop && text[next] != '\u000B' && next !in fields) next++
                val piece = text.substring(at, next).filter { it >= ' ' || it == '\t' }
                val look = runStyle(props, link?.third)
                if (firstSize == 0f) firstSize = look.size
                if (piece.isNotEmpty()) runs.add(TextRun(piece, look, link?.third))
                at = next
            }
            val closing = runStyle(charsAt(end).over(style.chars), null)
            if (firstSize == 0f) firstSize = closing.size
            paragraphs.add(TextParagraph(paragraphStyle(para, level, firstSize), runs, closing))
            start = end + 1
        }
        val body = TextBody(bodyStyle(properties), paragraphs)
        return body.takeUnless { it.isEmpty }
    }

    private fun runStyle(props: CharProps, link: LinkTarget?): RunStyle {
        val reference = props.color
        val index = reference?.ushr(24)
        val written = when {
            index == null -> scheme[TEXT_COLOR]
            index < 8 -> scheme[index]
            index == 0xFE -> color((reference ?: 0) and 0xFFFFFF)
            else -> scheme[TEXT_COLOR]
        }
        return RunStyle(
            (props.size ?: 18).coerceIn(1, 4000).toFloat(),
            props.bold == true,
            props.italic == true,
            props.underline == true || link != null,
            false,
            (props.position ?: 0).coerceIn(-100, 100) / 100f,
            0f,
            if (link != null) scheme[LINK_COLOR] else written,
            reader.fonts[props.font ?: 0] ?: "Arial",
            0,
            0,
        )
    }

    private fun paragraphStyle(para: ParaProps, level: Int, textSize: Float): ParaStyle {
        val margin = (para.leftMargin ?: 0) * POINTS_PER_MASTER_UNIT
        val first = (para.indent ?: para.leftMargin ?: 0) * POINTS_PER_MASTER_UNIT
        val line = para.lineSpacing ?: 100
        // Spacing is a percentage when positive and a distance when negative.
        fun space(value: Int?): Float = when {
            value == null || value == 0 -> 0f
            value > 0 -> -value / 100f
            else -> -value * POINTS_PER_MASTER_UNIT
        }
        val bullet = if (para.hasBullet == true) {
            val font = if (para.ownBulletFont == true) reader.fonts[para.bulletFont ?: 0] else null
            val own = if (para.ownBulletColor == true) para.bulletColor else null
            val tint = own?.let {
                val index = it ushr 24
                when {
                    index < 8 -> scheme[index]
                    index == 0xFE -> color(it and 0xFFFFFF)
                    else -> null
                }
            }
            val stated = if (para.ownBulletSize == true) para.bulletSize ?: 100 else 100
            val size = if (stated > 0) stated / 100f else -stated / textSize.coerceAtLeast(1f)
            val char = (para.bulletChar ?: 0x2022).toChar().toString()
            Bullet(1, bulletText(char, font), font, tint, size.coerceIn(0.25f, 4f), "", 1)
        } else {
            Bullet(0, "", null, null, 1f, "", 1)
        }
        return ParaStyle(
            level,
            margin,
            0f,
            first - margin,
            (para.align ?: 0).coerceIn(0, 3),
            para.rtl == true,
            if (line >= 0) line / 100f else 0f,
            if (line < 0) -line * POINTS_PER_MASTER_UNIT else 0f,
            space(para.spaceBefore),
            space(para.spaceAfter),
            bullet,
            (para.tabSize ?: 576).coerceAtLeast(1) * POINTS_PER_MASTER_UNIT,
        )
    }

    private fun bodyStyle(properties: Properties): BodyStyle {
        fun inset(id: Int, fallback: Int) = (properties.get(id, fallback) / EMU_PER_POINT).toFloat()
        val anchor = properties.get(0x87, 0)
        return BodyStyle(
            inset(0x81, 91440), inset(0x82, 45720), inset(0x83, 91440), inset(0x84, 45720),
            when (anchor) {
                1, 4 -> 1
                2, 5, 7, 9 -> 2
                else -> 0
            },
            anchor == 3 || anchor == 4 || anchor == 5 || anchor == 8 || anchor == 9,
            properties.get(0x85, 0) != 2,
            when (properties.get(0x88, 0)) {
                1, 3, 5 -> "vert"
                2 -> "vert270"
                else -> "horz"
            },
            0f,
            if (properties.flag(0xBF, 0x2) == true) 2 else 0,
            1f,
            0f,
            1,
            0f,
        )
    }

    /** What stands at each position of the text that holds a slide number, a date and the like. */
    private fun fieldsOf(source: TextSource): Map<Int, String> {
        val result = HashMap<Int, String>()
        val date = footers.date.takeIf { footers.flags and HAS_OWN_DATE != 0 } ?: reader.today
        for (atom in source.atoms) {
            val value = when (atom.type) {
                Type.SLIDE_NUMBER_FIELD -> slideNumber.toString()
                Type.DATE_FIELD, Type.GENERIC_DATE_FIELD -> date
                Type.HEADER_FIELD -> footers.header.orEmpty()
                Type.FOOTER_FIELD -> footers.footer.orEmpty()
                else -> continue
            }
            result[atom.u32(0)] = value
        }
        return result
    }

    /** The stretches of the text that are links, as start, end and target. */
    private fun linksOf(source: TextSource): List<Triple<Int, Int, LinkTarget>> {
        val result = ArrayList<Triple<Int, Int, LinkTarget>>()
        var pending: LinkTarget? = null
        for (atom in source.atoms) {
            if (atom.type == Type.INTERACTIVE_INFO) {
                pending = target(atom)
            } else if (atom.type == Type.TEXT_INTERACTIVE) {
                val from = atom.u32(0)
                val to = atom.u32(4)
                pending?.let { if (from >= 0 && to > from) result.add(Triple(from, to, it)) }
                pending = null
            }
        }
        return result
    }

    private companion object {
        const val MOST_DEPTH = 32
        const val MOST_SHAPES = 4000
        const val MOST_PARAGRAPHS = 5000
        const val FULL = 0x10000
        const val WHITE = 0xFFFFFF
        const val TEXT_COLOR = 1
        const val LINK_COLOR = 6
        const val ACTION_HYPERLINK = 4
        const val PICTURE_FRAME = 75
        const val TEXT_BOX = 202
        const val MASTER_DATE = 7
        const val MASTER_NUMBER = 8
        const val MASTER_FOOTER = 9
        const val HAS_DATE = 0x1
        const val HAS_OWN_DATE = 0x4
        const val HAS_NUMBER = 0x8
        const val HAS_FOOTER = 0x20

        const val ROTATION = 0x4
        const val PICTURE = 0x104
        const val CROP_TOP = 0x100
        const val CROP_BOTTOM = 0x101
        const val CROP_LEFT = 0x102
        const val CROP_RIGHT = 0x103
        const val PICTURE_FLAGS = 0x13F
        const val FILL_TYPE = 0x180
        const val FILL_COLOR = 0x181
        const val FILL_OPACITY = 0x182
        const val FILL_BACK_COLOR = 0x183
        const val FILL_BACK_OPACITY = 0x184
        const val FILL_PICTURE = 0x186
        const val FILL_ANGLE = 0x18B
        const val FILL_FOCUS = 0x18C
        const val FILL_FLAGS = 0x1BF
        const val LINE_COLOR = 0x1C0
        const val LINE_OPACITY = 0x1C1
        const val LINE_WIDTH = 0x1CB
        const val LINE_DASH = 0x1CE
        const val LINE_JOIN = 0x1D6
        const val LINE_CAP = 0x1D7
        const val LINE_FLAGS = 0x1FF
        const val SHADOW_FLAGS = 0x23F
        const val BASED_ON = 0x301
        const val HIDDEN = 0x3BF

        val LINE_KINDS = setOf(20, 32, 33, 34, 35, 36, 37, 38, 39, 40)
        val TITLE_PLACEMENTS = setOf(1, 3, 13, 15, 17)
        val DASHES = listOf(
            "solid", "sysDash", "sysDot", "sysDashDot", "sysDashDotDot", "dot", "dash", "lgDash", "dashDot",
            "lgDashDot", "lgDashDotDot",
        )
        val ARROWS = listOf("", "triangle", "stealth", "diamond", "oval", "arrow")
        val SCHEMES = listOf("http://", "https://", "mailto:", "tel:")
    }
}
