package com.tbtechs.folioreader.office

import java.io.IOException
import kotlin.math.abs

private const val MAX_SHAPES = 4000
private const val MAX_DEPTH = 20

/** Reads an `xfrm` element (also the one of a group, which has the same layout). */
internal fun xfrmFrom(x: XmlNode): Xfrm? {
    val off = x.child("off") ?: return null
    val ext = x.child("ext") ?: return null
    fun finite(v: Double?): Double = if (v == null || v.isNaN() || v.isInfinite()) 0.0 else v.coerceIn(-1.0e10, 1.0e10)
    return Xfrm(
        finite(off.double("x")), finite(off.double("y")),
        finite(ext.double("cx")), finite(ext.double("cy")),
        normalizeAngle(finite(x.double("rot")) / 60000.0), x.bool("flipH"), x.bool("flipV"),
    )
}

internal fun xfrmOf(props: XmlNode?): Xfrm? {
    val x = props?.child("xfrm") ?: return null
    return xfrmFrom(x)
}

internal fun normalizeAngle(degrees: Double): Double {
    var a = degrees % 360.0
    if (a < 0.0) a += 360.0
    return a
}

/**
 * Maps the coordinates that a group's children use onto the slide. [group] is the group's own frame
 * on the slide (already mapped through any group around it); null stands for the slide itself.
 */
internal class GroupMap(
    private val group: Xfrm?,
    private val childX: Double,
    private val childY: Double,
    private val childW: Double,
    private val childH: Double,
) {
    private val sx = if (group != null && childW > 0.0) group.w / childW else 1.0
    private val sy = if (group != null && childH > 0.0) group.h / childH else 1.0
    private val cosR = if (group != null) Math.cos(Math.toRadians(group.rot)) else 1.0
    private val sinR = if (group != null) Math.sin(Math.toRadians(group.rot)) else 0.0

    fun apply(c: Xfrm): Xfrm {
        val g = group ?: return c
        var lx = (c.x + c.w / 2.0 - childX) * sx
        var ly = (c.y + c.h / 2.0 - childY) * sy
        if (g.flipH) lx = g.w - lx
        if (g.flipV) ly = g.h - ly
        val dx = lx - g.w / 2.0
        val dy = ly - g.h / 2.0
        val cx = g.x + g.w / 2.0 + dx * cosR - dy * sinR
        val cy = g.y + g.h / 2.0 + dx * sinR + dy * cosR
        // A child turned a quarter turn has its width along the group's vertical axis.
        val quarter = abs(((c.rot % 180.0) + 180.0) % 180.0 - 90.0) < 1.0
        val w = c.w * (if (quarter) sy else sx)
        val h = c.h * (if (quarter) sx else sy)
        val mirrored = g.flipH != g.flipV
        val rot = normalizeAngle(g.rot + if (mirrored) -c.rot else c.rot)
        return Xfrm(cx - w / 2.0, cy - h / 2.0, w, h, rot, c.flipH != g.flipH, c.flipV != g.flipV)
    }

    companion object {
        val IDENTITY = GroupMap(null, 0.0, 0.0, 0.0, 0.0)
    }
}

/** Makes the shapes of one tree (a slide, a layout or a master) into [SlideShape]s. */
internal class ShapeParser(
    private val env: SlideEnv,
    private val level: Int,
    private val rels: Relationships,
    private val colors: ColorResolver,
) {
    companion object {
        const val MASTER = 0
        const val LAYOUT = 1
        const val SLIDE = 2
    }

    val shapes = ArrayList<SlideShape>()
    var title: String? = null
        private set

    private val fills = FillReader(env.theme, colors, rels)
    private val links = Links(env, rels)
    private val texts = TextParser(env, colors, links)
    private var count = 0

    fun parseTree(tree: XmlNode?, map: GroupMap = GroupMap.IDENTITY) {
        if (tree == null) return
        for (node in tree.children) parseNode(node, map, 0)
    }

    private fun parseNode(node: XmlNode, map: GroupMap, depth: Int) {
        if (depth > MAX_DEPTH || count >= MAX_SHAPES) return
        when (node.name) {
            "sp" -> shape(node, map, false)
            "cxnSp" -> shape(node, map, true)
            "pic" -> picture(node, map)
            "graphicFrame" -> frame(node, map)
            "grpSp" -> group(node, map, depth)
            "AlternateContent" -> {
                // Files carry a newer form and an older one; the older one only uses what every reader knows.
                val pick = node.child("Fallback") ?: node.child("Choice")
                if (pick != null) for (c in pick.children) parseNode(c, map, depth + 1)
            }
            "contentPart" -> env.unsupported.add("handwriting")
        }
    }

    private fun group(grp: XmlNode, map: GroupMap, depth: Int) {
        // Hiding a group hides everything in it.
        val cNv = grp.child("nvGrpSpPr")?.child("cNvPr")
        if (cNv != null && cNv.bool("hidden")) return
        val frame = grp.child("grpSpPr")?.child("xfrm")
        val own = frame?.let { xfrmFrom(it) }
        if (frame == null || own == null) {
            for (c in grp.children) parseNode(c, map, depth + 1)
            return
        }
        val mapped = map.apply(own)
        val chOff = frame.child("chOff")
        val chExt = frame.child("chExt")
        val inner = GroupMap(
            mapped,
            chOff?.double("x") ?: own.x, chOff?.double("y") ?: own.y,
            chExt?.double("cx") ?: own.w, chExt?.double("cy") ?: own.h,
        )
        for (c in grp.children) parseNode(c, inner, depth + 1)
    }

    private fun geometryOf(props: XmlNode?): GeoSpec? {
        if (props == null) return null
        val preset = props.child("prstGeom")
        if (preset != null) {
            val adjusts = HashMap<String, String>()
            preset.child("avLst")?.let { list ->
                for (gd in list.all("gd")) {
                    val n = gd.attr("name")
                    val f = gd.attr("fmla")
                    if (n != null && f != null) adjusts[n] = f
                }
            }
            return GeoSpec(preset.attr("prst") ?: "rect", null, adjusts)
        }
        val custom = props.child("custGeom")
        if (custom != null) return GeoSpec(null, GeoDef.fromXml(custom), emptyMap())
        return null
    }

    private fun fontDefaults(fontRef: XmlNode?): TextDefaults? {
        if (fontRef == null) return null
        val font = when (fontRef.attr("idx")) {
            "major" -> env.theme.major.latin
            "minor" -> env.theme.minor.latin
            else -> null
        }
        val color = colors.resolveChild(fontRef)
        if (font == null && color == null) return null
        return TextDefaults(font?.ifEmpty { null }, color, null, null)
    }

    private fun shape(sp: XmlNode, map: GroupMap, connector: Boolean) {
        val nv = sp.child(if (connector) "nvCxnSpPr" else "nvSpPr")
        val cNv = nv?.child("cNvPr")
        if (cNv != null && cNv.bool("hidden")) return
        val name = cNv?.attr("name") ?: ""
        val ph = nv?.path("nvPr", "ph")
        var phType: String? = null
        var layoutShape: XmlNode? = null
        var masterShape: XmlNode? = null
        if (ph != null) {
            // Placeholders of a layout or a master only describe where a slide's placeholders go.
            if (level != SLIDE) return
            val type = ph.attr("type") ?: "obj"
            phType = type
            val fromLayout = env.layout?.placeholders?.forSlide(type, ph.int("idx"))
            layoutShape = fromLayout?.node
            val fromMaster = if (fromLayout != null) env.master.placeholders.forMaster(fromLayout.type) else env.master.placeholders.forMaster(type)
            masterShape = fromMaster?.node
        }
        val props = sp.child("spPr")
        val layoutProps = layoutShape?.child("spPr")
        val masterProps = masterShape?.child("spPr")
        val frame = xfrmOf(props) ?: xfrmOf(layoutProps) ?: xfrmOf(masterProps) ?: return
        val xf = map.apply(frame)
        val geometry = geometryOf(props) ?: geometryOf(layoutProps) ?: geometryOf(masterProps) ?: GeoSpec.RECT
        val style = sp.child("style")

        var fill: Fill? = null
        var filled = false
        for (source in arrayOf(props, layoutProps, masterProps)) {
            val el = fillElementOf(source) ?: continue
            if (el.name == "grpFill") continue
            fill = fills.fill(el, null)
            filled = true
            break
        }
        if (!filled) fill = fills.styleFill(style?.child("fillRef"))
        val line = fills.line(
            listOf(props?.child("ln"), layoutProps?.child("ln"), masterProps?.child("ln")),
            style?.child("lnRef"),
        )
        val shadow = fills.shadow(props?.child("effectLst"))

        var text: TextBody? = null
        val tx = sp.child("txBody")
        if (tx != null && !connector) {
            val parsed = texts.parse(
                tx, layoutShape?.child("txBody"), masterShape?.child("txBody"),
                phType?.let { PlaceholderIndex.canonical(it) }, fontDefaults(style?.child("fontRef")),
            )
            if (!parsed.isEmpty) text = parsed
        }
        val isTitle = phType == "title" || phType == "ctrTitle"
        if (isTitle && title == null) {
            // Paragraphs of a title read as one line, the same way PptxReader.title() joins them.
            val t = text?.plainText()?.replace('\n', ' ')?.trim()
            if (!t.isNullOrEmpty()) title = t
        }
        count++
        shapes.add(AutoShape(xf, name, geometry, fill, line, shadow, text, links.of(cNv?.child("hlinkClick")), isTitle))
    }

    private fun picture(pic: XmlNode, map: GroupMap) {
        val nv = pic.child("nvPicPr")
        val cNv = nv?.child("cNvPr")
        if (cNv != null && cNv.bool("hidden")) return
        val props = pic.child("spPr")
        var layoutProps: XmlNode? = null
        var masterProps: XmlNode? = null
        val ph = nv?.path("nvPr", "ph")
        if (ph != null) {
            if (level != SLIDE) return
            val type = ph.attr("type") ?: "obj"
            val fromLayout = env.layout?.placeholders?.forSlide(type, ph.int("idx"))
            layoutProps = fromLayout?.node?.child("spPr")
            val fromMaster = if (fromLayout != null) env.master.placeholders.forMaster(fromLayout.type) else env.master.placeholders.forMaster(type)
            masterProps = fromMaster?.node?.child("spPr")
        }
        val frame = xfrmOf(props) ?: xfrmOf(layoutProps) ?: xfrmOf(masterProps) ?: return
        addPicture(pic, map.apply(frame), cNv?.attr("name") ?: "", links.of(cNv?.child("hlinkClick")))
    }

    private fun addPicture(pic: XmlNode, xf: Xfrm, name: String, link: LinkTarget?) {
        val props = pic.child("spPr")
        val fillNode = pic.child("blipFill")
        val blip = fillNode?.child("blip")
        val rel = rels[blip?.attr("r:embed")]
        count++
        if (blip == null || rel == null || rel.external) {
            env.unsupported.add("linked pictures")
            shapes.add(PlaceholderShape(xf, name, "Picture is not in the file"))
            return
        }
        val alpha = ((blip.child("alphaModFix")?.float("amt") ?: 100000f) / 100000f).coerceIn(0f, 1f)
        val line = fills.line(listOf(props?.child("ln")), pic.child("style")?.child("lnRef"))
        shapes.add(
            PictureShape(
                xf, name, rel.target, fills.cropOf(fillNode.child("srcRect")), geometryOf(props) ?: GeoSpec.RECT,
                line, fills.shadow(props?.child("effectLst")), alpha, blip.child("grayscl") != null, link,
            ),
        )
    }

    private fun frame(gf: XmlNode, map: GroupMap) {
        val nv = gf.child("nvGraphicFramePr")
        val cNv = nv?.child("cNvPr")
        if (cNv != null && cNv.bool("hidden")) return
        if (nv?.path("nvPr", "ph") != null && level != SLIDE) return
        val name = cNv?.attr("name") ?: ""
        val raw = gf.child("xfrm")?.let { xfrmFrom(it) } ?: return
        val xf = map.apply(raw)
        val data = gf.path("graphic", "graphicData") ?: return

        val table = data.child("tbl")
        if (table != null) {
            val parsed = TableParser(env, colors, fills, texts).parse(table, xf, name)
            if (parsed != null) {
                count++
                shapes.add(parsed)
            }
            return
        }
        if (data.child("chart") != null) {
            count++
            env.unsupported.add("charts")
            shapes.add(PlaceholderShape(xf, name, "Chart"))
            return
        }
        val diagram = data.child("relIds")
        if (diagram != null) {
            if (!smartArt(diagram, xf)) {
                count++
                env.unsupported.add("SmartArt")
                shapes.add(PlaceholderShape(xf, name, "SmartArt graphic"))
            }
            return
        }
        // An embedded object comes with a picture of what it looks like.
        val picture = data.firstDescendant("pic")
        if (picture != null) {
            addPicture(picture, xf, name, null)
            return
        }
        count++
        env.unsupported.add("other content")
        shapes.add(PlaceholderShape(xf, name, "Content that can't be shown"))
    }

    /** Draws SmartArt from the picture-like drawing PowerPoint saves next to it. Returns false if there is none. */
    private fun smartArt(ids: XmlNode, xf: Xfrm): Boolean {
        val dataPart = rels[ids.attr("r:dm")] ?: return false
        if (dataPart.external) return false
        val opc = env.reader.opc
        val drawingRel = try {
            val model = opc.xml(dataPart.target) ?: return false
            rels[model.firstDescendant("dataModelExt")?.attr("relId")] ?: return false
        } catch (e: IOException) {
            return false
        }
        if (drawingRel.external) return false
        val drawing = try {
            opc.xml(drawingRel.target)
        } catch (e: IOException) {
            null
        } ?: return false
        val tree = drawing.child("spTree") ?: return false
        // The drawing's own coordinates start at the corner of the frame and use the frame's size.
        val sub = ShapeParser(env, level, opc.relationships(drawingRel.target), colors)
        sub.parseTree(tree, GroupMap(xf, 0.0, 0.0, xf.w, xf.h))
        if (sub.shapes.isEmpty()) return false
        count += sub.shapes.size
        shapes.addAll(sub.shapes)
        return true
    }
}
