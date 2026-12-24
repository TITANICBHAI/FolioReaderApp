package com.tbtechs.folioreader.office.docx

import com.tbtechs.folioreader.office.ColorMath
import com.tbtechs.folioreader.office.Theme
import com.tbtechs.folioreader.office.XmlNode

private const val MAX_STYLE_CHAIN = 16

internal fun twips(value: String?): Float? = measure(value, 20f)

/** A length that is usually a whole number of some fraction of a point, but may carry its unit ("2.5cm"). */
internal fun measure(value: String?, perPoint: Float): Float? {
    if (value == null) return null
    value.toFloatOrNull()?.takeIf { it.isFinite() }?.let { return it / perPoint }
    if (value.length < 3) return null
    val number = value.dropLast(2).toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
    return when (value.takeLast(2)) {
        "pt" -> number
        "in" -> number * 72f
        "cm" -> number * 72f / 2.54f
        "mm" -> number * 72f / 25.4f
        "pc", "pi" -> number * 12f
        else -> null
    }
}

/** An on/off element such as `<w:b/>`: present means on unless it says otherwise. */
internal fun XmlNode.on(name: String): Boolean? {
    val node = child(name) ?: return null
    return when (node.attr("val")) {
        "0", "false", "off", "none" -> false
        else -> true
    }
}

internal fun XmlNode.value(name: String): String? = child(name)?.attr("val")

internal fun hexColor(text: String?): Int? = if (text == null || text == "auto") null else ColorMath.parseHex(text)

/** The fill of a `<w:shd>` element, or null for none. */
internal fun shadeOf(node: XmlNode?): Int? {
    if (node == null) return null
    val pattern = node.attr("val")
    if (pattern == "solid") return hexColor(node.attr("color")) ?: 0xFF000000.toInt()
    return hexColor(node.attr("fill"))
}

private val HIGHLIGHTS = mapOf(
    "yellow" to 0xFFFFFF00.toInt(), "green" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(), "magenta" to 0xFFFF00FF.toInt(),
    "blue" to 0xFF0000FF.toInt(), "red" to 0xFFFF0000.toInt(), "darkBlue" to 0xFF00008B.toInt(), "darkCyan" to 0xFF008B8B.toInt(),
    "darkGreen" to 0xFF006400.toInt(), "darkMagenta" to 0xFF8B008B.toInt(), "darkRed" to 0xFF8B0000.toInt(),
    "darkYellow" to 0xFF808000.toInt(), "darkGray" to 0xFFA9A9A9.toInt(), "lightGray" to 0xFFD3D3D3.toInt(),
    "black" to 0xFF000000.toInt(), "white" to 0xFFFFFFFF.toInt(),
)

/** Character formatting being worked out: each `<w:rPr>` applied overrides what is already there. */
internal class RunProperties(private val theme: Theme) {
    var font = "Times New Roman"
    var size = 10f
    var bold = false
    var italic = false
    var underline = false
    var strike = false
    var color: Int? = null
    var highlight: Int? = null
    var shade: Int? = null
    var shift = 0
    var caps = false
    var smallCaps = false
    var hidden = false
    var rightToLeft = false

    fun apply(rPr: XmlNode?) {
        if (rPr == null) return
        rPr.child("rFonts")?.let { fonts ->
            val named = fonts.attr("ascii") ?: fonts.attr("hAnsi")
            val themed = fonts.attr("asciiTheme") ?: fonts.attr("hAnsiTheme")
            val fromTheme = themed?.let { if (it.startsWith("major")) theme.major.latin else theme.minor.latin }
            (fromTheme?.takeIf { it.isNotEmpty() } ?: named ?: fonts.attr("cs") ?: fonts.attr("eastAsia"))?.let { font = it }
        }
        rPr.value("sz")?.let { v -> measure(v, 2f)?.let { size = it.coerceIn(1f, 1638f) } }
        rPr.on("b")?.let { bold = it }
        rPr.on("i")?.let { italic = it }
        rPr.child("u")?.let { underline = it.attr("val") != "none" }
        rPr.on("strike")?.let { strike = it }
        rPr.on("dstrike")?.let { if (it) strike = true }
        rPr.child("color")?.let { color = hexColor(it.attr("val")) }
        rPr.value("highlight")?.let { highlight = HIGHLIGHTS[it] }
        rPr.child("shd")?.let { shade = shadeOf(it) }
        rPr.value("vertAlign")?.let { shift = if (it == "superscript") 1 else if (it == "subscript") -1 else 0 }
        rPr.on("caps")?.let { caps = it }
        rPr.on("smallCaps")?.let { smallCaps = it }
        rPr.on("vanish")?.let { hidden = it }
        rPr.on("rtl")?.let { rightToLeft = it }
    }

    fun style(): CharStyle = CharStyle(
        font, size, bold, italic, underline, strike, color, highlight ?: shade, shift, caps, smallCaps,
    )
}

/** Paragraph formatting being worked out, the same way. */
internal class ParagraphProperties {
    var align = Align.START
    var indentStart = 0f
    var indentEnd = 0f
    var firstLine = 0f
    var spaceBefore = 0f
    var spaceAfter = 0f
    var lineMultiple = 1f
    var lineExact = 0f
    var lineAtLeast = 0f
    var keepNext = false
    var keepLines = false
    var widowControl = true
    var pageBreakBefore = false
    var shade: Int? = null
    var borderTop: Line? = null
    var borderLeft: Line? = null
    var borderBottom: Line? = null
    var borderRight: Line? = null
    val tabs = ArrayList<TabStop>()
    var outlineLevel = -1
    var rightToLeft = false
    var contextualSpacing = false
    var numberingId: String? = null
    var level = 0

    fun apply(pPr: XmlNode?) {
        if (pPr == null) return
        pPr.value("jc")?.let {
            align = when (it) {
                "center" -> Align.CENTER
                "right", "end" -> Align.END
                "both", "distribute", "lowKashida", "mediumKashida", "highKashida", "thaiDistribute" -> Align.JUSTIFY
                else -> Align.START
            }
        }
        pPr.child("ind")?.let(::applyIndent)
        pPr.child("spacing")?.let { s ->
            twips(s.attr("before"))?.let { spaceBefore = it.coerceIn(0f, 1584f) }
            twips(s.attr("after"))?.let { spaceAfter = it.coerceIn(0f, 1584f) }
            if (s.bool("beforeAutospacing")) spaceBefore = 14f
            if (s.bool("afterAutospacing")) spaceAfter = 14f
            val line = s.float("line")
            if (line != null && line > 0f) {
                lineMultiple = 1f
                lineExact = 0f
                lineAtLeast = 0f
                when (s.attr("lineRule")) {
                    "exact" -> lineExact = line / 20f
                    "atLeast" -> lineAtLeast = line / 20f
                    else -> lineMultiple = (line / 240f).coerceIn(0.2f, 10f)
                }
            }
        }
        pPr.on("keepNext")?.let { keepNext = it }
        pPr.on("keepLines")?.let { keepLines = it }
        pPr.on("widowControl")?.let { widowControl = it }
        pPr.on("pageBreakBefore")?.let { pageBreakBefore = it }
        pPr.child("shd")?.let { shade = shadeOf(it) }
        pPr.child("pBdr")?.let { b ->
            b.child("top")?.let { borderTop = lineOf(it) }
            b.child("left")?.let { borderLeft = lineOf(it) }
            b.child("start")?.let { borderLeft = lineOf(it) }
            b.child("bottom")?.let { borderBottom = lineOf(it) }
            b.child("right")?.let { borderRight = lineOf(it) }
            b.child("end")?.let { borderRight = lineOf(it) }
        }
        pPr.child("tabs")?.let { list ->
            for (tab in list.all("tab")) {
                val position = twips(tab.attr("pos")) ?: continue
                val kind = tab.attr("val")
                tabs.removeAll { kotlin.math.abs(it.position - position) < 0.5f }
                if (kind == "clear" || kind == "bar" || tabs.size >= 64) continue
                val type = when (kind) {
                    "center" -> TabStop.CENTER
                    "right", "end", "decimal" -> TabStop.RIGHT
                    else -> TabStop.LEFT
                }
                tabs.add(TabStop(position, type, tab.attr("leader").let { it != null && it != "none" }))
            }
            tabs.sortBy { it.position }
        }
        pPr.value("outlineLvl")?.toIntOrNull()?.let { outlineLevel = if (it in 0..8) it else -1 }
        pPr.on("bidi")?.let { rightToLeft = it }
        pPr.on("contextualSpacing")?.let { contextualSpacing = it }
        pPr.child("numPr")?.let { n ->
            n.value("numId")?.let { numberingId = it }
            n.value("ilvl")?.toIntOrNull()?.let { level = it.coerceIn(0, 8) }
        }
    }

    fun applyIndent(ind: XmlNode) {
        twips(ind.attr("start") ?: ind.attr("left"))?.let { indentStart = it.coerceIn(-720f, 1440f) }
        twips(ind.attr("end") ?: ind.attr("right"))?.let { indentEnd = it.coerceIn(-720f, 1440f) }
        twips(ind.attr("firstLine"))?.let { firstLine = it.coerceIn(-720f, 720f) }
        twips(ind.attr("hanging"))?.let { firstLine = -it.coerceIn(-720f, 720f) }
    }

    fun format(style: String): ParagraphFormat = ParagraphFormat(
        align, indentStart, indentEnd, firstLine, spaceBefore, spaceAfter, lineMultiple, lineExact, lineAtLeast,
        keepNext, keepLines, widowControl, pageBreakBefore, shade,
        Borders(borderTop, borderLeft, borderBottom, borderRight), ArrayList(tabs), outlineLevel, rightToLeft,
        contextualSpacing, style,
    )
}

/** A border element, or null when it says there is no line. */
internal fun lineOf(node: XmlNode): Line? {
    val kind = node.attr("val")
    if (kind == null || kind == "nil" || kind == "none") return null
    val width = ((node.float("sz") ?: 4f) / 8f).coerceIn(0.25f, 12f)
    return Line(width, hexColor(node.attr("color")) ?: 0xFF000000.toInt())
}

/** The named styles of the document (`styles.xml`). */
internal class Styles(root: XmlNode?) {
    private val byId = HashMap<String, XmlNode>()
    var defaultParagraph: String? = null
        private set
    var defaultTable: String? = null
        private set
    val defaultRun: XmlNode? = root?.path("docDefaults", "rPrDefault", "rPr")
    val defaultParagraphProperties: XmlNode? = root?.path("docDefaults", "pPrDefault", "pPr")

    init {
        for (style in root?.all("style").orEmpty()) {
            val id = style.attr("styleId") ?: continue
            byId[id] = style
            if (style.bool("default")) {
                when (style.attr("type")) {
                    "paragraph" -> defaultParagraph = id
                    "table" -> defaultTable = id
                }
            }
        }
    }

    /** The style [id] and the styles it is based on, the most basic first. */
    fun chain(id: String?): List<XmlNode> {
        var current = id
        val seen = HashSet<String>()
        val result = ArrayList<XmlNode>()
        while (current != null && seen.add(current) && result.size < MAX_STYLE_CHAIN) {
            val style = byId[current] ?: break
            result.add(style)
            current = style.value("basedOn")
        }
        result.reverse()
        return result
    }

    fun name(id: String?): String = id?.let { byId[it]?.value("name") } ?: ""
}
