package com.tbtechs.folioreader.office

private const val MAX_PARAGRAPHS = 3000

/** A number from a file, or null when it is missing or not an ordinary number ("NaN" and "1e999" parse, but mean nothing). */
private fun number(text: String?): Float? = text?.toFloatOrNull()?.takeIf { it.isFinite() }

private val LEVELS = arrayOf(
    "lvl1pPr", "lvl2pPr", "lvl3pPr", "lvl4pPr", "lvl5pPr", "lvl6pPr", "lvl7pPr", "lvl8pPr", "lvl9pPr",
)

/** What a shape's style (or a table's style) says about its text, below anything the text itself says. */
internal class TextDefaults(val font: String?, val color: Int?, val bold: Boolean?, val italic: Boolean?)

/** Works out where hyperlinks lead. Only web, mail and phone addresses and slides of the file are followed. */
internal class Links(private val env: SlideEnv, private val rels: Relationships) {
    fun of(click: XmlNode?): LinkTarget? {
        if (click == null) return null
        val action = click.attr("action") ?: ""
        val rel = rels[click.attr("r:id")]
        if (action.startsWith("ppaction://hlinksldjump")) {
            if (rel != null && !rel.external) {
                val index = env.reader.slideIndexOf(rel.target)
                if (index >= 0) return LinkTarget(null, index)
            }
            return null
        }
        if (action.startsWith("ppaction://hlinkshowjump")) {
            val count = env.reader.slideCount
            val target = when (action.substringAfter("jump=", "")) {
                "nextslide" -> env.slideIndex + 1
                "previousslide" -> env.slideIndex - 1
                "firstslide" -> 0
                "lastslide" -> count - 1
                else -> -1
            }
            return if (target in 0 until count) LinkTarget(null, target) else null
        }
        if (rel != null && rel.external) {
            val uri = rel.target.trim()
            val lower = uri.lowercase()
            if (lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:") || lower.startsWith("tel:")) {
                return LinkTarget(uri, -1)
            }
        }
        return null
    }
}

/** Turns a `txBody` into paragraphs with every inherited setting filled in. */
internal class TextParser(
    private val env: SlideEnv,
    private val colors: ColorResolver,
    private val links: Links,
) {
    private val theme = env.theme
    private val hyperlinkColor: Int = colors.scheme("hlink", null) ?: 0xFF0563C1.toInt()

    /**
     * [placeholder] is the canonical placeholder type ("title", "body", "dt", ...) or null for text in
     * an ordinary shape. [layoutTx] and [masterTx] are the text bodies of the placeholders behind it.
     */
    fun parse(tx: XmlNode, layoutTx: XmlNode?, masterTx: XmlNode?, placeholder: String?, defaults: TextDefaults?): TextBody {
        val body = bodyStyle(tx, layoutTx, masterTx)
        val chain = ArrayList<XmlNode>(6)
        val ownList = tx.child("lstStyle")
        if (ownList != null) chain.add(ownList)
        layoutTx?.child("lstStyle")?.let { chain.add(it) }
        masterTx?.child("lstStyle")?.let { chain.add(it) }
        val master = env.master
        val styles = when (placeholder) {
            null, "dt", "ftr", "sldNum" -> master.otherStyle
            "title" -> master.titleStyle
            else -> master.bodyStyle
        }
        if (styles != null) chain.add(styles)
        env.defaultTextStyle?.let { chain.add(it) }
        val ownLists = if (ownList != null) 1 else 0

        val paragraphs = ArrayList<TextParagraph>()
        val counters = IntArray(9) { -1 }
        val types = arrayOfNulls<String>(9)
        for (p in tx.all("p")) {
            paragraphs.add(paragraph(p, chain, ownLists, defaults, counters, types))
            if (paragraphs.size >= MAX_PARAGRAPHS) break
        }
        return TextBody(body, paragraphs)
    }

    private fun bodyStyle(tx: XmlNode, layoutTx: XmlNode?, masterTx: XmlNode?): BodyStyle {
        val nodes = ArrayList<XmlNode>(3)
        tx.child("bodyPr")?.let { nodes.add(it) }
        layoutTx?.child("bodyPr")?.let { nodes.add(it) }
        masterTx?.child("bodyPr")?.let { nodes.add(it) }

        fun attr(key: String): String? {
            for (n in nodes) {
                val v = n.attr(key)
                if (v != null) return v
            }
            return null
        }

        fun points(key: String, default: Double): Float =
            (((attr(key)?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: default) / 12700.0).coerceIn(-10000.0, 10000.0)).toFloat()

        var autofit = 0
        var fontScale = 1f
        var lineReduction = 0f
        for ((i, n) in nodes.withIndex()) {
            val shrink = n.child("normAutofit")
            if (shrink != null) {
                autofit = 1
                if (i == 0) {
                    fontScale = (shrink.float("fontScale") ?: 100000f) / 100000f
                    lineReduction = (shrink.float("lnSpcReduction") ?: 0f) / 100000f
                }
                break
            }
            if (n.child("spAutoFit") != null) {
                autofit = 2
                break
            }
            if (n.child("noAutofit") != null) break
        }
        val anchor = when (attr("anchor")) {
            "ctr" -> 1
            "b" -> 2
            else -> 0
        }
        return BodyStyle(
            points("lIns", 91440.0), points("tIns", 45720.0), points("rIns", 91440.0), points("bIns", 45720.0),
            anchor, attr("anchorCtr") == "1", attr("wrap") != "none", attr("vert") ?: "horz",
            (number(attr("rot")) ?: 0f) / 60000f,
            autofit, fontScale.coerceIn(0.1f, 1f), lineReduction.coerceIn(0f, 0.5f),
            (attr("numCol")?.toIntOrNull() ?: 1).coerceIn(1, 16), points("spcCol", 0.0),
        )
    }

    private fun paragraph(
        p: XmlNode,
        chain: List<XmlNode>,
        ownLists: Int,
        defaults: TextDefaults?,
        counters: IntArray,
        types: Array<String?>,
    ): TextParagraph {
        val pPr = p.child("pPr")
        val level = (pPr?.int("lvl") ?: 0).coerceIn(0, 8)
        val levelName = LEVELS[level]
        val pNodes = ArrayList<XmlNode>(chain.size + 1)
        if (pPr != null) pNodes.add(pPr)
        for (c in chain) c.child(levelName)?.let { pNodes.add(it) }
        val defNodes = ArrayList<XmlNode>(chain.size)
        var ownDefs = 0
        for ((i, c) in chain.withIndex()) {
            val d = c.child(levelName)?.child("defRPr") ?: continue
            defNodes.add(d)
            if (i < ownLists) ownDefs++
        }

        val raw = ArrayList<TextRun>()
        for (c in p.children) {
            when (c.name) {
                "r" -> {
                    val text = clean(c.child("t")?.text ?: "")
                    if (text.isEmpty()) continue
                    val rPr = c.child("rPr")
                    val link = links.of(rPr?.child("hlinkClick"))
                    raw.add(TextRun(text, runStyle(rPr, defNodes, ownDefs, defaults, link != null), link))
                }
                "br" -> raw.add(TextRun("\n", runStyle(c.child("rPr"), defNodes, ownDefs, defaults, false), null))
                "fld" -> {
                    val type = c.attr("type") ?: ""
                    var text = c.child("t")?.text ?: ""
                    if (type == "slidenum") text = env.slideNumber.toString()
                    text = clean(text)
                    if (text.isEmpty()) continue
                    val rPr = c.child("rPr")
                    val link = links.of(rPr?.child("hlinkClick"))
                    raw.add(TextRun(text, runStyle(rPr, defNodes, ownDefs, defaults, link != null), link, type))
                }
            }
        }
        val runs = merge(raw)
        val endStyle = runStyle(p.child("endParaRPr"), defNodes, ownDefs, defaults, false)

        // Spacing and indents.
        var lineSpacing = 1f
        var lineSpacingPoints = 0f
        firstChild(pNodes, "lnSpc")?.let { spacing ->
            val percent = spacing.child("spcPct")?.float("val")
            val points = spacing.child("spcPts")?.float("val")
            if (percent != null) {
                lineSpacing = (percent / 100000f).coerceIn(0.1f, 10f)
            } else if (points != null) {
                lineSpacingPoints = (points / 100f).coerceIn(0f, 1584f)
                lineSpacing = 0f
            }
        }
        fun space(name: String): Float {
            val el = firstChild(pNodes, name) ?: return 0f
            val percent = el.child("spcPct")?.float("val")
            if (percent != null) return -((percent / 100000f).coerceIn(0f, 10f))
            val points = el.child("spcPts")?.float("val")
            return if (points != null) (points / 100f).coerceIn(0f, 1584f) else 0f
        }
        fun emu(key: String): Float = ((number(firstAttr(pNodes, key)) ?: 0f) / 12700f).coerceIn(-5000f, 5000f)

        val align = when (firstAttr(pNodes, "algn")) {
            "ctr" -> 1
            "r" -> 2
            "just", "justLow", "dist", "thaiDist" -> 3
            else -> 0
        }

        var bullet = bulletOf(pNodes)
        val hasText = runs.any { it.text.isNotEmpty() && it.text != "\n" }
        if (bullet.kind == 2) {
            if (!hasText) {
                bullet = Bullet(0, "", null, null, 1f, "", 1)
            } else {
                val type = bullet.numbering
                if (counters[level] < 0 || types[level] != type) counters[level] = bullet.startAt else counters[level]++
                types[level] = type
                for (d in level + 1..8) counters[d] = -1
                bullet = Bullet(2, numberLabel(counters[level], type), bullet.font, bullet.color, bullet.size, type, bullet.startAt)
            }
        } else if (hasText) {
            for (d in level..8) counters[d] = -1
        }

        val style = ParaStyle(
            level, emu("marL"), emu("marR"), emu("indent"), align, firstAttr(pNodes, "rtl") == "1",
            lineSpacing, lineSpacingPoints, space("spcBef"), space("spcAft"), bullet,
            ((number(firstAttr(pNodes, "defTabSz")) ?: 914400f) / 12700f).coerceIn(1f, 5000f),
        )
        return TextParagraph(style, runs, endStyle)
    }

    private fun firstAttr(nodes: List<XmlNode>, key: String): String? {
        for (n in nodes) {
            val v = n.attr(key)
            if (v != null) return v
        }
        return null
    }

    private fun firstChild(nodes: List<XmlNode>, name: String): XmlNode? {
        for (n in nodes) {
            val c = n.child(name)
            if (c != null) return c
        }
        return null
    }

    /**
     * Looks [key] up in [nodes] (most specific first). [fallback] belongs between the first [own]
     * nodes, which come from the text's own shape, and the rest, which are inherited.
     */
    private fun attrOf(nodes: List<XmlNode>, own: Int, key: String, fallback: String?): String? {
        for (i in nodes.indices) {
            if (i == own && fallback != null) return fallback
            val v = nodes[i].attr(key)
            if (v != null) return v
        }
        return fallback
    }

    private fun colorOf(nodes: List<XmlNode>, own: Int, fallback: Int?): Int? {
        for (i in nodes.indices) {
            if (i == own && fallback != null) return fallback
            val n = nodes[i]
            if (n.child("noFill") != null) return 0
            val solid = n.child("solidFill")
            if (solid != null) {
                val c = colors.resolveChild(solid)
                if (c != null) return c
            }
            val gradient = n.child("gradFill")
            if (gradient != null) {
                val c = colors.resolveChild(gradient.child("gsLst")?.child("gs"))
                if (c != null) return c
            }
        }
        return fallback
    }

    private fun runStyle(rPr: XmlNode?, defNodes: List<XmlNode>, ownDefs: Int, defaults: TextDefaults?, hyperlink: Boolean): RunStyle {
        val nodes = ArrayList<XmlNode>(defNodes.size + 1)
        var own = ownDefs
        if (rPr != null) {
            nodes.add(rPr)
            own++
        }
        nodes.addAll(defNodes)

        val size = (number(attrOf(nodes, own, "sz", null)) ?: 1800f) / 100f
        val boldValue = attrOf(nodes, own, "b", defaults?.bold?.let { if (it) "1" else "0" })
        val italicValue = attrOf(nodes, own, "i", defaults?.italic?.let { if (it) "1" else "0" })
        val underlineValue = attrOf(nodes, own, "u", null)
        val strikeValue = attrOf(nodes, own, "strike", null)
        var font: String? = null
        for (i in nodes.indices) {
            if (i == own && defaults?.font != null) {
                font = defaults?.font
                break
            }
            val face = nodes[i].child("latin")?.attr("typeface")
            if (!face.isNullOrEmpty()) {
                font = theme.font(face)
                if (!font.isNullOrEmpty()) break
            }
        }
        if (font.isNullOrEmpty()) font = defaults?.font
        if (font.isNullOrEmpty()) font = theme.minor.latin
        var highlight = 0
        for (n in nodes) {
            val h = n.child("highlight")
            if (h != null) {
                highlight = colors.resolveChild(h) ?: 0
                break
            }
        }
        val color = if (hyperlink) hyperlinkColor else (colorOf(nodes, own, defaults?.color) ?: 0xFF000000.toInt())
        return RunStyle(
            size = if (size > 0f) size.coerceAtMost(4000f) else 18f,
            bold = boldValue == "1" || boldValue == "true",
            italic = italicValue == "1" || italicValue == "true",
            underline = hyperlink || (underlineValue != null && underlineValue != "none"),
            strike = strikeValue == "sngStrike" || strikeValue == "dblStrike",
            baseline = ((number(attrOf(nodes, own, "baseline", null)) ?: 0f) / 100000f).coerceIn(-5f, 5f),
            spacing = ((number(attrOf(nodes, own, "spc", null)) ?: 0f) / 100f).coerceIn(-1000f, 1000f),
            color = color,
            font = font ?: "",
            caps = when (attrOf(nodes, own, "cap", null)) {
                "all" -> 1
                "small" -> 2
                else -> 0
            },
            highlight = highlight,
        )
    }

    private fun bulletOf(pNodes: List<XmlNode>): Bullet {
        var kind: XmlNode? = null
        for (n in pNodes) {
            kind = n.child("buNone") ?: n.child("buChar") ?: n.child("buAutoNum") ?: n.child("buBlip")
            if (kind != null) break
        }
        if (kind == null || kind.name == "buNone") return Bullet(0, "", null, null, 1f, "", 1)
        var font: String? = null
        for (n in pNodes) {
            val f = n.child("buFont")
            if (f != null) {
                font = f.attr("typeface")?.let { theme.font(it) }
                break
            }
            if (n.child("buFontTx") != null) break
        }
        var color: Int? = null
        for (n in pNodes) {
            val c = n.child("buClr")
            if (c != null) {
                color = colors.resolveChild(c)
                break
            }
            if (n.child("buClrTx") != null) break
        }
        var size = 1f
        for (n in pNodes) {
            val s = n.child("buSzPct")
            if (s != null) {
                size = ((s.float("val") ?: 100000f) / 100000f).coerceIn(0.25f, 4f)
                break
            }
            if (n.child("buSzPts") != null || n.child("buSzTx") != null) break
        }
        if (kind.name == "buAutoNum") {
            return Bullet(2, "", font, color, size, kind.attr("type") ?: "arabicPeriod", kind.int("startAt") ?: 1)
        }
        return Bullet(1, bulletText(kind.attr("char") ?: "", font), font, color, size, "", 1)
    }

    /** Symbol fonts such as Wingdings are not on Android; their usual bullets are shown with ordinary characters. */
    private fun bulletText(char: String, font: String?): String {
        val f = font?.lowercase() ?: ""
        if (char.isEmpty()) return "\u2022"
        if (!(f.startsWith("wingdings") || f == "symbol" || f.startsWith("webdings"))) return char
        var code = char[0].code
        if (code in 0xF020..0xF0FF) code -= 0xF000
        return when (code.toChar()) {
            '\u00A7' -> "\u25AA"
            '\u00D8' -> "\u27A2"
            '\u00FC' -> "\u2713"
            'q' -> "\u2751"
            'v' -> "\u2756"
            'l' -> "\u25CF"
            'n' -> "\u25A0"
            'o' -> "\u25A1"
            'u' -> "\u25C6"
            '\u00F0' -> "\u2794"
            '\u00FE' -> "\u2611"
            else -> "\u2022"
        }
    }

    private fun numberLabel(n: Int, type: String): String {
        val core = when {
            type.startsWith("alphaLc") -> letters(n, false)
            type.startsWith("alphaUc") -> letters(n, true)
            type.startsWith("romanLc") -> roman(n).lowercase()
            type.startsWith("romanUc") -> roman(n)
            else -> n.toString()
        }
        return when {
            type.endsWith("ParenBoth") -> "($core)"
            type.endsWith("ParenR") -> "$core)"
            type.endsWith("Plain") -> core
            else -> "$core."
        }
    }

    private fun letters(n: Int, upper: Boolean): String {
        val index = (n - 1).coerceAtLeast(0)
        val base = if (upper) 'A' else 'a'
        return (base + index % 26).toString().repeat(index / 26 + 1)
    }

    private fun roman(n: Int): String {
        if (n <= 0 || n >= 4000) return n.toString()
        val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
        val symbols = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
        var rest = n
        val sb = StringBuilder()
        for (i in values.indices) {
            while (rest >= values[i]) {
                sb.append(symbols[i])
                rest -= values[i]
            }
        }
        return sb.toString()
    }

    private fun clean(text: String): String {
        if (text.isEmpty()) return text
        var t = text
        if (t.indexOf("_x") >= 0) t = t.replace("_x000B_", "\n").replace("_x000A_", "\n").replace("_x000D_", "")
        var dirty = false
        for (ch in t) {
            if ((ch < ' ' && ch != '\t' && ch != '\n') || ch == '\u2028') {
                dirty = true
                break
            }
        }
        if (!dirty) return t
        val sb = StringBuilder(t.length)
        for (ch in t) {
            if (ch == '\u000B' || ch == '\u2028') sb.append('\n')
            else if (ch < ' ' && ch != '\t' && ch != '\n') continue
            else sb.append(ch)
        }
        return sb.toString()
    }

    private fun merge(runs: List<TextRun>): List<TextRun> {
        if (runs.size < 2) return runs
        val out = ArrayList<TextRun>(runs.size)
        for (r in runs) {
            val last = out.lastOrNull()
            if (last != null && last.link == null && r.link == null && last.field == null && r.field == null &&
                last.text != "\n" && r.text != "\n" && sameStyle(last.style, r.style)
            ) {
                out[out.size - 1] = TextRun(last.text + r.text, last.style, null)
            } else {
                out.add(r)
            }
        }
        return out
    }

    private fun sameStyle(a: RunStyle, b: RunStyle): Boolean =
        a.size == b.size && a.bold == b.bold && a.italic == b.italic && a.underline == b.underline &&
            a.strike == b.strike && a.baseline == b.baseline && a.spacing == b.spacing && a.color == b.color &&
            a.font == b.font && a.caps == b.caps && a.highlight == b.highlight
}
