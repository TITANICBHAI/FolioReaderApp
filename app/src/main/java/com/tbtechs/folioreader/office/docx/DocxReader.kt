package com.tbtechs.folioreader.office.docx

import com.tbtechs.folioreader.office.OpcPackage
import com.tbtechs.folioreader.office.Relationships
import com.tbtechs.folioreader.office.Theme
import com.tbtechs.folioreader.office.XmlNode
import com.tbtechs.folioreader.office.bulletText
import java.io.IOException

private const val MAX_MAIN_PART = 48 * 1024 * 1024
private const val MAX_NESTING = 24
private const val MAX_BLOCKS = 40_000
private const val EMU_PER_POINT = 12700f

class DocxException(message: String) : IOException(message)

/** Reads a Word document (.docx, .docm, .dotx) into a [WordFile]. */
class DocxReader private constructor(
    private val pkg: OpcPackage,
    private val theme: Theme,
    private val styles: Styles,
    private val numbering: Numbering,
    private val footnotes: Map<String, XmlNode>,
    private val endnotes: Map<String, XmlNode>,
    private val footnoteRels: Relationships,
    private val endnoteRels: Relationships,
) {
    /** A field such as a page number or a link, written as a code followed by its last result. */
    private class Field {
        val instruction = StringBuilder()
        var inResult = false
        var replaced = false
        var link: WordLink? = null
    }

    /** One of the separate flows of text in the file: the body, a header, a note. */
    private class Story(val rels: Relationships, val depth: Int, val noteLabel: String? = null) {
        val fields = ArrayList<Field>()
        val bookmarks = ArrayList<String>()
        val suppressed: Boolean get() = fields.any { !it.inResult || it.replaced }
    }

    /** What is known about the table a paragraph is in. */
    private class TableText(val paragraph: List<XmlNode>, val run: List<XmlNode>) {
        companion object {
            val NONE = TableText(emptyList(), emptyList())
        }
    }

    private val missing = LinkedHashSet<String>()
    private var blockCount = 0
    private var footnoteNumber = 0
    private var endnoteNumber = 0

    private fun blocks(container: XmlNode, story: Story, table: TableText, out: MutableList<Block>) {
        for (node in container.children) block(node, story, table, out)
    }

    private fun block(node: XmlNode, story: Story, table: TableText, out: MutableList<Block>) {
        if (blockCount >= MAX_BLOCKS) return
        when (node.name) {
            "p" -> paragraph(node, story, table, out)
            "tbl" -> if (story.depth < MAX_NESTING) table(node, story)?.let(out::add)
            "sdt" -> node.child("sdtContent")?.let { blocks(it, story, table, out) }
            "customXml", "smartTag", "ins", "moveTo" -> blocks(node, story, table, out)
            "AlternateContent" -> alternative(node)?.let { blocks(it, story, table, out) }
            "bookmarkStart" -> node.attr("name")?.let(story.bookmarks::add)
            "altChunk" -> missing.add("content in another format")
        }
    }

    private fun alternative(node: XmlNode): XmlNode? = node.child("Fallback") ?: node.child("Choice")

    private fun paragraph(node: XmlNode, story: Story, table: TableText, out: MutableList<Block>) {
        blockCount++
        val direct = node.child("pPr")
        val styleId = direct?.value("pStyle") ?: styles.defaultParagraph
        val chain = styles.chain(styleId)

        // Where the list number comes from decides whose indent wins, so look for that first.
        val probe = ParagraphProperties()
        for (style in chain) probe.apply(style.child("pPr"))
        val directNumber = direct?.child("numPr") != null
        probe.apply(direct)
        val numberingId = probe.numberingId?.takeIf { it != "0" }
        val level = numberingId?.let { numbering.level(it, probe.level) }
        val listIndent = level?.paragraph?.child("ind")

        val properties = ParagraphProperties()
        properties.apply(styles.defaultParagraphProperties)
        for (pPr in table.paragraph) properties.apply(pPr)
        if (!directNumber && listIndent != null) properties.applyIndent(listIndent)
        for (style in chain) properties.apply(style.child("pPr"))
        if (directNumber && listIndent != null) properties.applyIndent(listIndent)
        properties.apply(direct)
        if (properties.outlineLevel < 0) {
            val name = styles.name(styleId)
            if (name.startsWith("heading ", ignoreCase = true)) {
                name.substring(8).trim().toIntOrNull()?.let { if (it in 1..9) properties.outlineLevel = it - 1 }
            }
        }

        val base = baseRun(chain, table)
        direct?.child("rPr")?.let(base::apply)
        val mark = base.style()

        val pieces = ArrayList<Piece>()
        val after = ArrayList<Block>()
        inline(node, story, chain, table, null, pieces, after)

        var marker: Marker? = null
        if (numberingId != null && level != null) {
            val look = baseRun(chain, table)
            direct?.child("rPr")?.let(look::apply)
            look.underline = false
            look.highlight = null
            val font = look.font
            look.apply(level.run)
            // A bullet is usually drawn from a symbol font that this device doesn't have.
            val symbolFont = level.run?.child("rFonts")?.attr("ascii")
            if (level.format == "bullet") look.font = font
            val text = numbering.next(numberingId, probe.level, symbolFont)
            if (!text.isNullOrEmpty()) marker = Marker(text, look.style())
        }

        val bookmarks = ArrayList(story.bookmarks)
        story.bookmarks.clear()
        // A paragraph whose mark and whose text are all hidden takes no room at all.
        if (!base.hidden || pieces.isNotEmpty()) {
            out.add(Paragraph(properties.format(styleId ?: ""), marker, pieces, mark, bookmarks))
        }
        out.addAll(after)
    }

    private fun baseRun(chain: List<XmlNode>, table: TableText): RunProperties {
        val run = RunProperties(theme)
        run.apply(styles.defaultRun)
        for (rPr in table.run) run.apply(rPr)
        for (style in chain) run.apply(style.child("rPr"))
        return run
    }

    private fun inline(
        node: XmlNode, story: Story, chain: List<XmlNode>, table: TableText, link: WordLink?,
        out: MutableList<Piece>, after: MutableList<Block>, depth: Int = 0,
    ) {
        if (depth > MAX_NESTING) return
        for (child in node.children) {
            when (child.name) {
                "r" -> run(child, story, chain, table, link, out, after)
                "hyperlink" -> {
                    val target = child.attr("r:id")?.let { story.rels[it] }?.takeIf { it.external }?.target
                    val anchor = child.attr("anchor")
                    val next = when {
                        target != null && isWebAddress(target) -> WordLink(target, null)
                        target == null && anchor != null -> WordLink(null, anchor)
                        else -> link
                    }
                    inline(child, story, chain, table, next, out, after, depth + 1)
                }
                "ins", "moveTo", "smartTag", "customXml", "dir", "bdo" ->
                    inline(child, story, chain, table, link, out, after, depth + 1)
                "sdt" -> child.child("sdtContent")?.let { inline(it, story, chain, table, link, out, after, depth + 1) }
                "fldSimple" -> {
                    val instruction = child.attr("instr")?.trim()?.substringBefore(' ')?.uppercase()
                    if (instruction == "PAGE" || instruction == "NUMPAGES" || instruction == "SECTIONPAGES") {
                        if (!story.suppressed) {
                            val look = baseRun(chain, table)
                            child.child("r")?.child("rPr")?.let(look::apply)
                            out.add(PageField(instruction != "PAGE", look.style()))
                        }
                    } else {
                        inline(child, story, chain, table, link, out, after, depth + 1)
                    }
                }
                "oMath", "oMathPara" -> {
                    val text = mathText(child)
                    if (text.isNotEmpty() && !story.suppressed) {
                        val look = baseRun(chain, table)
                        look.italic = true
                        out.add(TextPiece(text, look.style(), link))
                    }
                }
                "bookmarkStart" -> child.attr("name")?.let(story.bookmarks::add)
                "AlternateContent" -> alternative(child)?.let { inline(it, story, chain, table, link, out, after, depth + 1) }
            }
        }
    }

    private fun mathText(node: XmlNode): String {
        val out = StringBuilder()
        fun walk(n: XmlNode, depth: Int) {
            if (depth > 60) return
            if (n.name == "t") out.append(n.text) else for (c in n.children) walk(c, depth + 1)
        }
        walk(node, 0)
        return out.toString()
    }

    private fun run(
        node: XmlNode, story: Story, chain: List<XmlNode>, table: TableText, link: WordLink?,
        out: MutableList<Piece>, after: MutableList<Block>,
    ) {
        val rPr = node.child("rPr")
        var properties: RunProperties? = null
        fun look(): RunProperties = properties ?: baseRun(chain, table).also {
            for (style in styles.chain(rPr?.value("rStyle"))) it.apply(style.child("rPr"))
            it.apply(rPr)
            properties = it
        }

        fun text(value: String) {
            if (value.isEmpty() || story.suppressed) return
            val run = look()
            if (run.hidden) return
            out.add(TextPiece(value, run.style(), story.fields.lastOrNull { it.link != null }?.link ?: link))
        }

        for (child in runContent(node)) {
            when (child.name) {
                "t" -> text(child.text.replace('\n', ' ').replace('\r', ' '))
                "tab", "ptab" -> text("\t")
                "br" -> when (child.attr("type")) {
                    "page", "column" -> {
                        if (!story.suppressed) out.add(BreakPiece(child.attr("type") == "column"))
                    }
                    else -> text("\n")
                }
                "cr" -> text("\n")
                "noBreakHyphen" -> text("\u2011")
                "softHyphen" -> text("\u00AD")
                "sym" -> {
                    val code = child.attr("char")?.toIntOrNull(16)
                    if (code != null && code in 0x20..0xFFFF) text(bulletText(code.toChar().toString(), child.attr("font")))
                }
                "ruby" -> child.child("rubyBase")?.children?.forEach { if (it.name == "r") run(it, story, chain, table, link, out, after) }
                "fldChar" -> fieldChar(child.attr("fldCharType"), story, ::look, out)
                "instrText" -> story.fields.lastOrNull()?.takeIf { !it.inResult && it.instruction.length < 2000 }?.instruction?.append(child.text)
                "drawing" -> if (!story.suppressed) drawing(child, story, look().style(), out, after)
                "pict", "object" -> if (!story.suppressed) vml(child, story, look().style(), out, after)
                "footnoteReference" -> if (!story.suppressed) {
                    note(child, footnotes, footnoteRels, story, (++footnoteNumber).toString(), look().style())?.let(out::add)
                }
                "endnoteReference" -> if (!story.suppressed) {
                    val label = Numbering.number(++endnoteNumber, "lowerRoman")
                    note(child, endnotes, endnoteRels, story, label, look().style())?.let(out::add)
                }
                "footnoteRef", "endnoteRef" -> story.noteLabel?.let { out.add(TextPiece(it, look().style().copy(shift = 1))) }
            }
        }
    }

    /** The children of a run, with alternative representations already chosen. */
    private fun runContent(node: XmlNode): List<XmlNode> {
        if (node.children.none { it.name == "AlternateContent" }) return node.children
        return node.children.flatMap { if (it.name == "AlternateContent") alternative(it)?.children.orEmpty() else listOf(it) }
    }

    private fun fieldChar(type: String?, story: Story, look: () -> RunProperties, out: MutableList<Piece>) {
        when (type) {
            "begin" -> if (story.fields.size < 32) story.fields.add(Field())
            "separate" -> story.fields.lastOrNull()?.let { field -> resolve(field, story, look, out) }
            "end" -> {
                val field = story.fields.lastOrNull() ?: return
                if (!field.inResult) resolve(field, story, look, out)
                story.fields.removeAt(story.fields.size - 1)
            }
        }
    }

    private fun resolve(field: Field, story: Story, look: () -> RunProperties, out: MutableList<Piece>) {
        val outerHidden = story.fields.any { it !== field && (!it.inResult || it.replaced) }
        field.inResult = true
        val instruction = field.instruction.toString().trim()
        when (instruction.substringBefore(' ').uppercase()) {
            "PAGE", "NUMPAGES", "SECTIONPAGES" -> {
                field.replaced = true
                if (!outerHidden) out.add(PageField(!instruction.uppercase().startsWith("PAGE"), look().style()))
            }
            "HYPERLINK" -> {
                val quoted = Regex("\"([^\"]*)\"").find(instruction)?.groupValues?.get(1)
                if (quoted != null) {
                    field.link = if (instruction.contains("\\l")) WordLink(null, quoted) else if (isWebAddress(quoted)) WordLink(quoted, null) else null
                }
            }
        }
    }

    private fun isWebAddress(address: String): Boolean {
        val lower = address.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:") || lower.startsWith("tel:")
    }

    private fun note(
        reference: XmlNode, notes: Map<String, XmlNode>, rels: Relationships, story: Story, label: String, look: CharStyle,
    ): NotePiece? {
        val node = notes[reference.attr("id")] ?: return null
        if (story.noteLabel != null || story.depth >= MAX_NESTING) return null
        val inside = ArrayList<Block>()
        blocks(node, Story(rels, story.depth + 1, label), TableText.NONE, inside)
        return NotePiece(label, look.copy(shift = 1), inside)
    }

    private fun picturePart(story: Story, id: String?): String? {
        val relation = story.rels[id]?.takeIf { !it.external } ?: return null
        val part = relation.target
        val ending = part.substringAfterLast('.').lowercase()
        if (ending == "emf" || ending == "wmf" || ending == "svg" || ending == "tif" || ending == "tiff") {
            missing.add("some picture formats")
            return null
        }
        return part.takeIf { pkg.has(it) }
    }

    private fun textBoxes(node: XmlNode, story: Story, after: MutableList<Block>) {
        if (story.depth >= MAX_NESTING) return
        val content = node.firstDescendant("txbxContent") ?: return
        blocks(content, Story(story.rels, story.depth + 1, story.noteLabel), TableText.NONE, after)
    }

    private fun drawing(node: XmlNode, story: Story, look: CharStyle, out: MutableList<Piece>, after: MutableList<Block>) {
        val frame = node.child("inline") ?: node.child("anchor") ?: return
        val extent = frame.child("extent")
        val width = ((extent?.float("cx") ?: 0f) / EMU_PER_POINT).coerceIn(0f, 2000f)
        val height = ((extent?.float("cy") ?: 0f) / EMU_PER_POINT).coerceIn(0f, 2000f)
        val kind = frame.path("graphic", "graphicData")?.attr("uri").orEmpty()
        when {
            kind.endsWith("/chart") || kind.endsWith("/chartex") -> missing.add("charts")
            kind.endsWith("/diagram") -> missing.add("SmartArt graphics")
        }
        val blip = frame.firstDescendant("blip")
        if (blip != null && width > 0f && height > 0f) {
            out.add(ImagePiece(picturePart(story, blip.attr("r:embed")), width, height, look))
        }
        textBoxes(frame, story, after)
    }

    /** Pictures and text boxes written the older way. */
    private fun vml(node: XmlNode, story: Story, look: CharStyle, out: MutableList<Piece>, after: MutableList<Block>) {
        val picture = node.firstDescendant("imagedata")
        if (picture != null) {
            val shape = node.firstDescendant("shape") ?: node.firstDescendant("rect")
            val sizes = shape?.attr("style").orEmpty().split(';').associate {
                it.substringBefore(':').trim().lowercase() to it.substringAfter(':', "").trim()
            }
            val width = (measure(sizes["width"], 1f) ?: 0f).coerceIn(0f, 2000f)
            val height = (measure(sizes["height"], 1f) ?: 0f).coerceIn(0f, 2000f)
            if (width > 0f && height > 0f) out.add(ImagePiece(picturePart(story, picture.attr("r:id")), width, height, look))
        }
        textBoxes(node, story, after)
    }

    // ---------------------------------------------------------------------------------------- tables

    private class TableLook(
        var top: Line? = null, var left: Line? = null, var bottom: Line? = null, var right: Line? = null,
        var insideH: Line? = null, var insideV: Line? = null,
        var marginLeft: Float = 5.4f, var marginRight: Float = 5.4f, var marginTop: Float = 0f, var marginBottom: Float = 0f,
        var align: Int = Align.START, var indent: Float = 0f,
    ) {
        fun apply(tblPr: XmlNode?) {
            if (tblPr == null) return
            tblPr.child("tblBorders")?.let { b ->
                b.child("top")?.let { top = lineOf(it) }
                (b.child("start") ?: b.child("left"))?.let { left = lineOf(it) }
                b.child("bottom")?.let { bottom = lineOf(it) }
                (b.child("end") ?: b.child("right"))?.let { right = lineOf(it) }
                b.child("insideH")?.let { insideH = lineOf(it) }
                b.child("insideV")?.let { insideV = lineOf(it) }
            }
            tblPr.child("tblCellMar")?.let { m ->
                twips((m.child("start") ?: m.child("left"))?.attr("w"))?.let { marginLeft = it.coerceIn(0f, 144f) }
                twips((m.child("end") ?: m.child("right"))?.attr("w"))?.let { marginRight = it.coerceIn(0f, 144f) }
                twips(m.child("top")?.attr("w"))?.let { marginTop = it.coerceIn(0f, 144f) }
                twips(m.child("bottom")?.attr("w"))?.let { marginBottom = it.coerceIn(0f, 144f) }
            }
            tblPr.value("jc")?.let { align = if (it == "center") Align.CENTER else if (it == "right" || it == "end") Align.END else Align.START }
            tblPr.child("tblInd")?.let { i -> twips(i.attr("w"))?.let { indent = it.coerceIn(-144f, 720f) } }
        }
    }

    /** The rows or cells of [node], looking through the wrappers that may surround them. */
    private fun unwrap(node: XmlNode, name: String, depth: Int = 0): List<XmlNode> {
        if (depth > 8) return emptyList()
        return node.children.flatMap { child ->
            when (child.name) {
                name -> listOf(child)
                "sdt" -> child.child("sdtContent")?.let { unwrap(it, name, depth + 1) }.orEmpty()
                "customXml", "ins", "moveTo", "smartTag" -> unwrap(child, name, depth + 1)
                else -> emptyList()
            }
        }
    }

    private class ReadCell(val column: Int, val span: Int, val node: XmlNode)

    private fun table(node: XmlNode, story: Story): Table? {
        blockCount++
        val tblPr = node.child("tblPr")
        val chain = styles.chain(tblPr?.value("tblStyle") ?: styles.defaultTable)
        val look = TableLook()
        for (style in chain) look.apply(style.child("tblPr"))
        look.apply(tblPr)

        val useFirstRow = tblPr?.child("tblLook")?.let { it.attr("firstRow") == "1" || ((it.attr("val")?.toIntOrNull(16) ?: 0) and 0x20) != 0 } ?: false
        val useBands = tblPr?.child("tblLook")?.let { it.attr("noHBand") == "0" || (it.has("val") && ((it.attr("val")?.toIntOrNull(16) ?: 0) and 0x200) == 0) } ?: false
        fun conditional(type: String): List<XmlNode> = chain.flatMap { style -> style.all("tblStylePr").filter { it.attr("type") == type } }
        val firstRowStyle = if (useFirstRow) conditional("firstRow") else emptyList()
        val bandStyle = if (useBands) conditional("band1Horz") else emptyList()

        val columns = ArrayList<Float>()
        node.child("tblGrid")?.all("gridCol")?.forEach { if (columns.size < 63) columns.add((twips(it.attr("w")) ?: 0f).coerceIn(0f, 1584f)) }

        val rows = ArrayList<XmlNode>()
        rows.addAll(unwrap(node, "tr"))
        val cellsByRow = rows.map { row ->
            var column = row.child("trPr")?.value("gridBefore")?.toIntOrNull()?.coerceIn(0, 62) ?: 0
            unwrap(row, "tc").mapNotNull { cell ->
                if (column >= 63) return@mapNotNull null
                val span = (cell.child("tcPr")?.value("gridSpan")?.toIntOrNull() ?: 1).coerceIn(1, 63 - column)
                ReadCell(column, span, cell).also { column += span }
            }
        }
        val count = maxOf(columns.size, cellsByRow.maxOfOrNull { row -> row.lastOrNull()?.let { it.column + it.span } ?: 0 } ?: 0)
        if (count == 0 || rows.isEmpty()) return null
        while (columns.size < count) columns.add(if (columns.isEmpty()) 0f else columns.average().toFloat())

        val result = ArrayList<Row>(rows.size)
        for ((r, row) in rows.withIndex()) {
            val trPr = row.child("trPr")
            val header = trPr?.on("tblHeader") == true
            val heightNode = trPr?.child("trHeight")
            val height = (twips(heightNode?.attr("val")) ?: 0f).coerceIn(0f, 1584f)
            val rowStyle = when {
                r == 0 && firstRowStyle.isNotEmpty() -> firstRowStyle
                bandStyle.isNotEmpty() && (if (firstRowStyle.isNotEmpty()) r % 2 == 1 else r % 2 == 0) -> bandStyle
                else -> emptyList()
            }
            val text = TableText(
                chain.mapNotNull { it.child("pPr") } + rowStyle.mapNotNull { it.child("pPr") },
                chain.mapNotNull { it.child("rPr") } + rowStyle.mapNotNull { it.child("rPr") },
            )
            val cells = ArrayList<Cell>(cellsByRow[r].size)
            for (read in cellsByRow[r]) {
                val tcPr = read.node.child("tcPr")
                val merge = tcPr?.child("vMerge")
                val merged = merge != null && merge.attr("val") != "restart"
                val own = tcPr?.child("tcBorders")
                fun edge(name: String, other: String, fallback: Line?): Line? {
                    val set = own?.child(name) ?: own?.child(other)
                    return if (set != null) lineOf(set) else fallback
                }
                val borders = Borders(
                    edge("top", "top", if (r == 0) look.top else look.insideH),
                    edge("start", "left", if (read.column == 0) look.left else look.insideV),
                    edge("bottom", "bottom", if (r == rows.size - 1) look.bottom else look.insideH),
                    edge("end", "right", if (read.column + read.span >= count) look.right else look.insideV),
                )
                val shade = tcPr?.child("shd")?.let(::shadeOf)
                    ?: rowStyle.mapNotNull { it.child("tcPr")?.child("shd") }.lastOrNull()?.let(::shadeOf)
                    ?: chain.mapNotNull { it.child("tcPr")?.child("shd") }.lastOrNull()?.let(::shadeOf)
                val margins = tcPr?.child("tcMar")
                val inside = ArrayList<Block>()
                if (!merged) blocks(read.node, Story(story.rels, story.depth + 1, story.noteLabel), text, inside)
                cells.add(
                    Cell(
                        read.column, read.span, inside, shade, borders, merged,
                        when (tcPr?.value("vAlign")) {
                            "center" -> 1
                            "bottom" -> 2
                            else -> 0
                        },
                        twips((margins?.child("start") ?: margins?.child("left"))?.attr("w"))?.coerceIn(0f, 144f) ?: look.marginLeft,
                        twips((margins?.child("end") ?: margins?.child("right"))?.attr("w"))?.coerceIn(0f, 144f) ?: look.marginRight,
                        twips(margins?.child("top")?.attr("w"))?.coerceIn(0f, 144f) ?: look.marginTop,
                        twips(margins?.child("bottom")?.attr("w"))?.coerceIn(0f, 144f) ?: look.marginBottom,
                    ),
                )
            }
            result.add(Row(cells, height, heightNode?.attr("hRule") == "exact", header))
        }
        return Table(columns.toFloatArray(), result, look.align, look.indent)
    }

    // ---------------------------------------------------------------------------------------- sections

    private class SectionNotes {
        var header: List<Block> = emptyList()
        var footer: List<Block> = emptyList()
        var firstHeader: List<Block> = emptyList()
        var firstFooter: List<Block> = emptyList()
    }

    /** The header or footer part a section refers to, or null when it doesn't name one of this [type]. */
    private fun furniture(sectPr: XmlNode, element: String, type: String, rels: Relationships): List<Block>? {
        val reference = sectPr.all(element).firstOrNull { (it.attr("type") ?: "default") == type } ?: return null
        val relation = rels[reference.attr("r:id")]?.takeIf { !it.external } ?: return null
        val root = try {
            pkg.xml(relation.target)
        } catch (e: IOException) {
            null
        } ?: return null
        val out = ArrayList<Block>()
        blocks(root, Story(pkg.relationships(relation.target), 0), TableText.NONE, out)
        return out
    }

    private fun setup(sectPr: XmlNode?): PageSetup {
        val size = sectPr?.child("pgSz")
        val margins = sectPr?.child("pgMar")
        val columns = sectPr?.child("cols")
        val width = (twips(size?.attr("w")) ?: 612f).coerceIn(144f, 1584f)
        val height = (twips(size?.attr("h")) ?: 792f).coerceIn(144f, 1584f)
        fun margin(name: String, default: Float, limit: Float): Float =
            kotlin.math.abs(twips(margins?.attr(name)) ?: default).coerceIn(0f, limit)
        var left = margin("left", 72f, width * 0.4f)
        if (margins?.has("start") == true) left = margin("start", 72f, width * 0.4f)
        val right = margin(if (margins?.has("end") == true) "end" else "right", 72f, width * 0.4f)
        val gutter = margin("gutter", 0f, width * 0.1f)
        return PageSetup(
            width, height,
            margin("top", 72f, height * 0.4f), right, margin("bottom", 72f, height * 0.4f), left + gutter,
            margin("header", 36f, height * 0.4f), margin("footer", 36f, height * 0.4f),
            (columns?.attr("num")?.toIntOrNull() ?: 1).coerceIn(1, 4),
            (twips(columns?.attr("space")) ?: 36f).coerceIn(0f, 144f),
        )
    }

    private fun sections(body: XmlNode, rels: Relationships): List<Section> {
        val story = Story(rels, 0)
        val result = ArrayList<Section>()
        var current = ArrayList<Block>()
        val carried = SectionNotes()

        fun finish(sectPr: XmlNode?) {
            // A section that names no header of its own keeps the one before it.
            if (sectPr != null) {
                furniture(sectPr, "headerReference", "default", rels)?.let { carried.header = it }
                furniture(sectPr, "footerReference", "default", rels)?.let { carried.footer = it }
                furniture(sectPr, "headerReference", "first", rels)?.let { carried.firstHeader = it }
                furniture(sectPr, "footerReference", "first", rels)?.let { carried.firstFooter = it }
            }
            val titlePage = sectPr?.on("titlePg") == true
            result.add(
                Section(
                    setup(sectPr), current, carried.header, carried.footer,
                    if (titlePage) carried.firstHeader else null,
                    if (titlePage) carried.firstFooter else null,
                    sectPr?.value("type") == "continuous",
                    sectPr?.child("pgNumType")?.attr("start")?.toIntOrNull()?.coerceIn(0, 100_000),
                ),
            )
            current = ArrayList()
        }

        fun walk(container: XmlNode, depth: Int) {
            for (node in container.children) {
                when (node.name) {
                    "sectPr" -> {}
                    "sdt" -> {
                        if (depth < MAX_NESTING) node.child("sdtContent")?.let { walk(it, depth + 1) }
                    }
                    else -> {
                        block(node, story, TableText.NONE, current)
                        if (node.name == "p") node.path("pPr", "sectPr")?.let { finish(it) }
                    }
                }
            }
        }
        walk(body, 0)
        finish(body.child("sectPr"))
        if (blockCount >= MAX_BLOCKS) missing.add("a last part that is left out because the document is so long")
        return result
    }

    companion object {
        fun read(pkg: OpcPackage): WordFile {
            val main = pkg.mainPart() ?: throw DocxException("This document is damaged (its main part is missing).")
            val root = pkg.bytes(main, MAX_MAIN_PART)?.let { com.tbtechs.folioreader.office.Xml.parse(it) }
                ?: throw DocxException("This document is damaged (its main part is missing).")
            val body = root.child("body") ?: throw DocxException("This document is damaged and can't be opened.")
            val rels = pkg.relationships(main)

            fun part(kind: String): String? = rels.first(kind)?.takeIf { !it.external }?.target
            fun optional(kind: String): XmlNode? = try {
                part(kind)?.let { pkg.xml(it) }
            } catch (e: IOException) {
                // A damaged side part only costs what it described.
                null
            }

            fun notes(kind: String, element: String): Map<String, XmlNode> =
                optional(kind)?.all(element).orEmpty()
                    .filter { it.attr("type").let { type -> type == null || type == "normal" } }
                    .mapNotNull { node -> node.attr("id")?.let { it to node } }
                    .toMap()

            val theme = optional("theme")?.let { Theme.parse(it) } ?: Theme.DEFAULT
            val reader = DocxReader(
                pkg, theme, Styles(optional("styles")), Numbering(optional("numbering")),
                notes("footnotes", "footnote"), notes("endnotes", "endnote"),
                part("footnotes")?.let { pkg.relationships(it) } ?: Relationships.EMPTY,
                part("endnotes")?.let { pkg.relationships(it) } ?: Relationships.EMPTY,
            )
            val sections = reader.sections(body, rels)
            return WordFile(sections, reader.missing.toList(), properties(pkg))
        }

        private fun properties(pkg: OpcPackage): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            try {
                val part = pkg.relationships("").first("core-properties")?.target ?: "docProps/core.xml"
                val root = pkg.xml(part) ?: return out
                fun text(name: String): String? = root.child(name)?.text?.trim()?.takeIf { it.isNotEmpty() }
                fun date(name: String): String? = text(name)?.let { if (it.length >= 10) it.substring(0, 10) else it }
                text("title")?.let { out.add("Title" to it) }
                text("creator")?.let { out.add("Author" to it) }
                date("created")?.let { out.add("Created" to it) }
                date("modified")?.let { out.add("Modified" to it) }
            } catch (e: IOException) {
                // The file information is a courtesy; leave it out if it can't be read.
            }
            return out
        }
    }
}
