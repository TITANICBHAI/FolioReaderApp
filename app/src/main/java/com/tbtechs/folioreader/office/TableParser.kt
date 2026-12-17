package com.tbtechs.folioreader.office

private const val MAX_CELLS = 20000

private val PART_NAMES = arrayOf(
    "wholeTbl", "band1H", "band2H", "band1V", "band2V", "lastCol", "firstCol", "lastRow", "firstRow",
    "seCell", "swCell", "neCell", "nwCell",
)

private val SIDES = arrayOf("left", "right", "top", "bottom", "insideH", "insideV")

/** Reads a table: grid, rows, cells, and what the table style makes of each cell. */
internal class TableParser(
    private val env: SlideEnv,
    private val colors: ColorResolver,
    private val fills: FillReader,
    private val texts: TextParser,
) {
    private class Flags(
        val firstRow: Boolean, val lastRow: Boolean, val firstCol: Boolean, val lastCol: Boolean,
        val bandRow: Boolean, val bandCol: Boolean,
    )

    fun parse(tbl: XmlNode, xf: Xfrm, name: String): TableShape? {
        val columns = ArrayList<Double>()
        tbl.child("tblGrid")?.let { grid ->
            for (c in grid.all("gridCol")) columns.add((c.double("w") ?: 0.0).coerceIn(0.0, 1.0e10))
        }
        val rowNodes = tbl.all("tr")
        if (columns.isEmpty() || rowNodes.isEmpty() || columns.size.toLong() * rowNodes.size > MAX_CELLS) return null

        val pr = tbl.child("tblPr")
        val flags = Flags(
            pr != null && pr.bool("firstRow"), pr != null && pr.bool("lastRow"),
            pr != null && pr.bool("firstCol"), pr != null && pr.bool("lastCol"),
            pr != null && pr.bool("bandRow"), pr != null && pr.bool("bandCol"),
        )
        val style = styleFor(pr?.child("tableStyleId")?.text?.trim())

        val rows = ArrayList<TableRow>(rowNodes.size)
        for ((r, tr) in rowNodes.withIndex()) {
            val tcs = tr.all("tc")
            val cells = ArrayList<TableCell>(columns.size)
            for (c in columns.indices) {
                cells.add(cell(tcs.getOrNull(c), r, c, rowNodes.size, columns.size, flags, style))
            }
            rows.add(TableRow((tr.double("h") ?: 0.0).coerceIn(0.0, 1.0e10), cells))
        }
        return TableShape(xf, name, columns, rows)
    }

    private fun styleFor(id: String?): TableStyle {
        if (id.isNullOrEmpty()) return TableStyle.NONE
        val node = env.reader.tableStyles()[id] ?: TableStyles.builtin(id) ?: return TableStyle.NONE
        val parts = HashMap<String, StylePart>()
        for (name in PART_NAMES) {
            val el = node.child(name) ?: continue
            parts[name] = part(el)
        }
        return TableStyle(parts)
    }

    private fun part(el: XmlNode): StylePart {
        var bold: Boolean? = null
        var italic: Boolean? = null
        var textColor: Int? = null
        val tx = el.child("tcTxStyle")
        if (tx != null) {
            bold = when (tx.attr("b")) {
                "on" -> true
                "off" -> false
                else -> null
            }
            italic = when (tx.attr("i")) {
                "on" -> true
                "off" -> false
                else -> null
            }
            textColor = colors.resolveChild(tx) ?: colors.resolveChild(tx.child("fontRef"))
        }
        val borders = HashMap<String, LineStyle?>()
        var fill: Fill? = null
        val cell = el.child("tcStyle")
        if (cell != null) {
            val edges = cell.child("tcBdr")
            if (edges != null) {
                for (side in SIDES) {
                    val edge = edges.child(side) ?: continue
                    val ln = edge.child("ln")
                    val ref = edge.child("lnRef")
                    borders[side] = when {
                        ln != null -> fills.line(listOf(ln), null)
                        ref != null -> fills.line(emptyList(), ref)
                        else -> null
                    }
                }
            }
            val wrapper = cell.child("fill")
            if (wrapper != null) {
                val element = fillElementOf(wrapper)
                if (element != null) fill = fills.fill(element, null)
            } else {
                val ref = cell.child("fillRef")
                if (ref != null) fill = fills.styleFill(ref)
            }
        }
        return StylePart(bold, italic, textColor, fill, borders)
    }

    /** The style parts that apply to a cell, from the least to the most important. */
    private fun partsFor(r: Int, c: Int, rows: Int, cols: Int, f: Flags): List<String> {
        val names = ArrayList<String>(6)
        names.add("wholeTbl")
        if (f.bandRow) {
            val dataRow = r - (if (f.firstRow) 1 else 0)
            if (dataRow >= 0 && !(f.lastRow && r == rows - 1)) names.add(if (dataRow % 2 == 0) "band1H" else "band2H")
        }
        if (f.bandCol) {
            val dataCol = c - (if (f.firstCol) 1 else 0)
            if (dataCol >= 0 && !(f.lastCol && c == cols - 1)) names.add(if (dataCol % 2 == 0) "band1V" else "band2V")
        }
        if (f.lastCol && c == cols - 1) names.add("lastCol")
        if (f.firstCol && c == 0) names.add("firstCol")
        if (f.lastRow && r == rows - 1) names.add("lastRow")
        if (f.firstRow && r == 0) names.add("firstRow")
        if (f.firstRow && f.firstCol && r == 0 && c == 0) names.add("nwCell")
        if (f.firstRow && f.lastCol && r == 0 && c == cols - 1) names.add("neCell")
        if (f.lastRow && f.firstCol && r == rows - 1 && c == 0) names.add("swCell")
        if (f.lastRow && f.lastCol && r == rows - 1 && c == cols - 1) names.add("seCell")
        return names
    }

    private fun cell(tc: XmlNode?, r: Int, c: Int, rows: Int, cols: Int, flags: Flags, style: TableStyle): TableCell {
        val names = partsFor(r, c, rows, cols, flags)
        var bold: Boolean? = null
        var italic: Boolean? = null
        var textColor: Int? = null
        var styleFill: Fill? = null
        var haveFill = false
        for (i in names.indices.reversed()) {
            val part = style.part(names[i]) ?: continue
            if (bold == null) bold = part.bold
            if (italic == null) italic = part.italic
            if (textColor == null) textColor = part.textColor
            if (!haveFill && part.fill != null) {
                styleFill = part.fill
                haveFill = true
            }
        }
        val pr = tc?.child("tcPr")

        var text: TextBody? = null
        val tx = tc?.child("txBody")
        if (tx != null) {
            val parsed = texts.parse(tx, null, null, null, TextDefaults(null, textColor, bold, italic))
            if (!parsed.isEmpty) text = parsed
        }

        val ownFill = fillElementOf(pr)
        val fill = if (ownFill != null && ownFill.name != "grpFill") fills.fill(ownFill, null) else styleFill

        fun border(own: XmlNode?, side: String): LineStyle? {
            if (own != null && fillElementOf(own) != null) return fills.line(listOf(own), null)
            for (i in names.indices.reversed()) {
                val part = style.part(names[i]) ?: continue
                if (part.borders.containsKey(side)) return part.borders[side]
            }
            return null
        }

        val borders = arrayOf<LineStyle?>(
            border(pr?.child("lnL"), if (c == 0) "left" else "insideV"),
            border(pr?.child("lnR"), if (c == cols - 1) "right" else "insideV"),
            border(pr?.child("lnT"), if (r == 0) "top" else "insideH"),
            border(pr?.child("lnB"), if (r == rows - 1) "bottom" else "insideH"),
        )
        fun margin(key: String, default: Double): Float = ((pr?.double(key) ?: default) / 12700.0).toFloat()
        val anchor = when (pr?.attr("anchor")) {
            "ctr" -> 1
            "b" -> 2
            else -> 0
        }
        return TableCell(
            text,
            (tc?.int("gridSpan") ?: 1).coerceIn(1, 1000),
            (tc?.int("rowSpan") ?: 1).coerceIn(1, 1000),
            tc != null && (tc.bool("hMerge") || tc.bool("vMerge")),
            fill, borders,
            margin("marL", 91440.0), margin("marR", 91440.0), margin("marT", 45720.0), margin("marB", 45720.0),
            anchor,
        )
    }
}
