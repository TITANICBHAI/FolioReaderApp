package com.tbtechs.folioreader.office

import java.io.IOException

class PptxException(message: String) : IOException(message)

internal class PlaceholderEntry(val type: String, val idx: Int, val node: XmlNode)

/** The placeholder shapes of a layout or master, found by what the slide's own placeholder says. */
internal class PlaceholderIndex(tree: XmlNode?) {
    private val entries = ArrayList<PlaceholderEntry>()

    init {
        if (tree != null) {
            for (sp in tree.children) {
                if (sp.name != "sp") continue
                val ph = sp.path("nvSpPr", "nvPr", "ph") ?: continue
                entries.add(PlaceholderEntry(ph.attr("type") ?: "obj", ph.int("idx") ?: 0, sp))
            }
        }
    }

    /** The layout placeholder that a slide placeholder of [type] and [idx] takes its settings from. */
    fun forSlide(type: String, idx: Int?): PlaceholderEntry? {
        val canonical = canonical(type)
        val wanted = idx ?: 0
        for (e in entries) if (e.idx == wanted && canonical(e.type) == canonical) return e
        if (idx != null) for (e in entries) if (e.idx == idx) return e
        for (e in entries) if (canonical(e.type) == canonical) return e
        return null
    }

    /** The master placeholder behind a layout placeholder of [type]. */
    fun forMaster(type: String): PlaceholderEntry? {
        val wanted = when (val c = canonical(type)) {
            "title", "dt", "ftr", "sldNum" -> c
            else -> "body"
        }
        for (e in entries) if (canonical(e.type) == wanted) return e
        return null
    }

    companion object {
        fun canonical(type: String): String = when (type) {
            "ctrTitle" -> "title"
            "subTitle", "obj" -> "body"
            else -> type
        }
    }
}

internal class MasterData(
    val part: String,
    val theme: Theme,
    val colorMap: Map<String, String>,
    val rels: Relationships,
    val tree: XmlNode?,
    val background: XmlNode?,
    val placeholders: PlaceholderIndex,
    val titleStyle: XmlNode?,
    val bodyStyle: XmlNode?,
    val otherStyle: XmlNode?,
)

internal class LayoutData(
    val part: String,
    val master: MasterData,
    val colorMapOverride: Map<String, String>?,
    val rels: Relationships,
    val tree: XmlNode?,
    val background: XmlNode?,
    val placeholders: PlaceholderIndex,
    val showMasterShapes: Boolean,
)

/**
 * Reads a PowerPoint file (.pptx, .ppsx, .potx). Slides are worked out one at a time, on demand,
 * from the shared themes, masters and layouts, which are read once.
 */
class PptxReader private constructor(
    private val pkg: OpcPackage,
    override val presets: PresetLibrary,
    private val slideParts: List<String>,
    override val width: Double,
    override val height: Double,
    private val defaultTextStyle: XmlNode?,
    private val firstSlideNumber: Int,
    private val presentationRels: Relationships,
) : SlideDeck {
    override val slideCount: Int get() = slideParts.size
    override val pictures: PartSource get() = pkg

    override fun close() = pkg.close()

    private val masters = HashMap<String, MasterData>()
    private val layouts = HashMap<String, LayoutData>()
    private val slideIndexes = HashMap<String, Int>()
    private var tableStyleMap: Map<String, XmlNode>? = null

    init {
        for ((i, part) in slideParts.withIndex()) slideIndexes[OpcPackage.normalize(part)] = i
    }

    internal fun slideIndexOf(part: String): Int = slideIndexes[OpcPackage.normalize(part)] ?: -1

    internal val opc: OpcPackage get() = pkg

    @Synchronized
    private fun master(part: String): MasterData {
        val key = OpcPackage.normalize(part)
        masters[key]?.let { return it }
        val root = pkg.xml(part) ?: throw PptxException("This presentation is damaged (a slide master is missing).")
        val rels = pkg.relationships(part)
        val theme = rels.first("theme")?.let { rel -> pkg.xml(rel.target)?.let { Theme.parse(it) } }
            ?: presentationRels.first("theme")?.let { rel -> pkg.xml(rel.target)?.let { Theme.parse(it) } }
            ?: Theme.DEFAULT
        val map = ColorResolver.readMap(root.child("clrMap")) ?: ColorResolver.DEFAULT_MAP
        val common = root.child("cSld")
        val tree = common?.child("spTree")
        val styles = root.child("txStyles")
        val data = MasterData(
            part, theme, map, rels, tree, common?.child("bg"), PlaceholderIndex(tree),
            styles?.child("titleStyle"), styles?.child("bodyStyle"), styles?.child("otherStyle"),
        )
        masters[key] = data
        return data
    }

    @Synchronized
    private fun layout(part: String): LayoutData? {
        val key = OpcPackage.normalize(part)
        layouts[key]?.let { return it }
        val root = pkg.xml(part) ?: return null
        val rels = pkg.relationships(part)
        val masterPart = rels.first("slideMaster")?.target ?: firstMasterPart() ?: return null
        val master = master(masterPart)
        val common = root.child("cSld")
        val tree = common?.child("spTree")
        val data = LayoutData(
            part, master,
            ColorResolver.readMap(root.path("clrMapOvr", "overrideClrMapping")),
            rels, tree, common?.child("bg"), PlaceholderIndex(tree), root.bool("showMasterSp", true),
        )
        layouts[key] = data
        return data
    }

    private fun firstMasterPart(): String? = presentationRels.first("slideMaster")?.target

    @Synchronized
    internal fun tableStyles(): Map<String, XmlNode> {
        tableStyleMap?.let { return it }
        val result = HashMap<String, XmlNode>()
        val rel = presentationRels.first("tableStyles")
        if (rel != null) {
            try {
                val root = pkg.xml(rel.target)
                if (root != null) {
                    for (style in root.all("tblStyle")) {
                        val id = style.attr("styleId") ?: continue
                        result[id] = style
                    }
                }
            } catch (e: XmlException) {
                // A damaged style list only means tables use the built in styles.
            }
        }
        tableStyleMap = result
        return result
    }

    /** Works out slide [index] (zero based) completely. */
    @Synchronized
    override fun slide(index: Int): Slide {
        if (index !in slideParts.indices) throw IndexOutOfBoundsException("No slide $index")
        val part = slideParts[index]
        val root = pkg.xml(part) ?: throw PptxException("This presentation is damaged (slide ${index + 1} is missing).")
        val rels = pkg.relationships(part)
        val layoutData = rels.first("slideLayout")?.let { layout(it.target) }
        val masterData = layoutData?.master ?: master(firstMasterPart() ?: throw PptxException("This presentation has no slide master."))
        val unsupported = LinkedHashSet<String>()
        val env = SlideEnv(this, masterData.theme, masterData, layoutData, defaultTextStyle, index, index + firstSlideNumber, unsupported)

        val common = root.child("cSld")
        val slideMap = ColorResolver.readMap(root.path("clrMapOvr", "overrideClrMapping"))
        val masterColors = ColorResolver(masterData.theme, masterData.colorMap)
        val layoutColors = masterColors.withMap(layoutData?.colorMapOverride)
        val slideColors = layoutColors.withMap(slideMap)

        val background = backgroundOf(common?.child("bg"), slideColors, rels, env)
            ?: backgroundOf(layoutData?.background, layoutColors, layoutData?.rels ?: Relationships.EMPTY, env)
            ?: backgroundOf(masterData.background, masterColors, masterData.rels, env)

        val shapes = ArrayList<SlideShape>()
        if (root.bool("showMasterSp", true)) {
            if (layoutData == null || layoutData.showMasterShapes) {
                val parser = ShapeParser(env, ShapeParser.MASTER, masterData.rels, masterColors)
                parser.parseTree(masterData.tree)
                shapes.addAll(parser.shapes)
            }
            if (layoutData != null) {
                val parser = ShapeParser(env, ShapeParser.LAYOUT, layoutData.rels, layoutColors)
                parser.parseTree(layoutData.tree)
                shapes.addAll(parser.shapes)
            }
        }
        val own = ShapeParser(env, ShapeParser.SLIDE, rels, slideColors)
        own.parseTree(common?.child("spTree"))
        shapes.addAll(own.shapes)

        val notes = rels.first("notesSlide")?.let { notesText(it.target) }
        return Slide(index, width, height, background, shapes, own.title, unsupported, notes)
    }

    private fun notesText(part: String): String? {
        return try {
            val root = pkg.xml(part) ?: return null
            val tree = root.path("cSld", "spTree") ?: return null
            val sb = StringBuilder()
            for (sp in tree.children) {
                if (sp.name != "sp") continue
                if (sp.path("nvSpPr", "nvPr", "ph")?.attr("type") != "body") continue
                val body = sp.child("txBody") ?: continue
                for (p in body.all("p")) {
                    if (sb.isNotEmpty()) sb.append('\n')
                    for (r in p.children) if (r.name == "r" || r.name == "fld") sb.append(r.child("t")?.text.orEmpty())
                }
            }
            sb.toString().trim().ifEmpty { null }
        } catch (e: IOException) {
            null
        }
    }

    /** The title of slide [index] without working out the whole slide, or null if it has none. */
    @Synchronized
    override fun title(index: Int): String? {
        if (index !in slideParts.indices) return null
        return try {
            val root = pkg.xml(slideParts[index]) ?: return null
            val tree = root.path("cSld", "spTree") ?: return null
            for (sp in tree.children) {
                if (sp.name != "sp") continue
                val type = sp.path("nvSpPr", "nvPr", "ph")?.attr("type") ?: continue
                if (type != "title" && type != "ctrTitle") continue
                val body = sp.child("txBody") ?: continue
                val text = body.all("p").joinToString(" ") { p ->
                    p.children.joinToString("") { c -> if (c.name == "r" || c.name == "fld") c.child("t")?.text.orEmpty() else if (c.name == "br") " " else "" }
                }.trim()
                if (text.isNotEmpty()) return text
            }
            null
        } catch (e: IOException) {
            null
        }
    }

    private fun backgroundOf(bg: XmlNode?, colors: ColorResolver, rels: Relationships, env: SlideEnv): Fill? {
        if (bg == null) return null
        val properties = bg.child("bgPr")
        if (properties != null) {
            val element = fillElementOf(properties) ?: return null
            return FillReader(env.theme, colors, rels).fill(element, null)
        }
        val ref = bg.child("bgRef") ?: return null
        return FillReader(env.theme, colors, rels).styleFill(ref)
    }

    override fun properties(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        result.add("Slides" to slideCount.toString())
        result.add("Slide size" to "%.1f × %.1f in".format(width / 914400.0, height / 914400.0))
        return result
    }

    companion object {
        fun open(pkg: OpcPackage, presets: PresetLibrary): PptxReader {
            val main = pkg.mainPart() ?: throw PptxException("This isn't a PowerPoint presentation.")
            val root = try {
                pkg.xml(main)
            } catch (e: XmlException) {
                throw PptxException("This presentation is damaged.")
            } ?: throw PptxException("This presentation is damaged.")
            if (root.name != "presentation") throw PptxException("This isn't a PowerPoint presentation.")
            val rels = pkg.relationships(main)
            val size = root.child("sldSz")
            var width = size?.double("cx") ?: 9144000.0
            var height = size?.double("cy") ?: 6858000.0
            if (width < 12700.0 || height < 12700.0 || width > 6.0e8 || height > 6.0e8) {
                width = 9144000.0
                height = 6858000.0
            }
            val parts = ArrayList<String>()
            root.child("sldIdLst")?.let { list ->
                for (id in list.all("sldId")) {
                    val rel = rels[id.attr("r:id")] ?: continue
                    if (!rel.external && pkg.has(rel.target)) parts.add(rel.target)
                }
            }
            if (parts.isEmpty()) throw PptxException("This presentation has no slides.")
            return PptxReader(
                pkg, presets, parts, width, height,
                root.child("defaultTextStyle"), root.int("firstSlideNum") ?: 1, rels,
            )
        }
    }
}

/** What the parser of one slide needs to know about its surroundings. */
internal class SlideEnv(
    val reader: PptxReader,
    val theme: Theme,
    val master: MasterData,
    val layout: LayoutData?,
    val defaultTextStyle: XmlNode?,
    val slideIndex: Int,
    val slideNumber: Int,
    val unsupported: MutableSet<String>,
)
