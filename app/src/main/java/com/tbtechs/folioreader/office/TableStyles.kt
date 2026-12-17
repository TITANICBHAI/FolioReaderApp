package com.tbtechs.folioreader.office

/** One part of a table style (whole table, header row, banded rows...), with colours already resolved. */
internal class StylePart(
    val bold: Boolean?,
    val italic: Boolean?,
    val textColor: Int?,
    val fill: Fill?,
    /** Keyed by "left", "right", "top", "bottom", "insideH", "insideV"; a null value means "no line". */
    val borders: Map<String, LineStyle?>,
)

internal class TableStyle(val parts: Map<String, StylePart>) {
    fun part(name: String): StylePart? = parts[name]

    companion object {
        val NONE = TableStyle(emptyMap())
    }
}

internal object TableStyles {
    private const val NS = "http://schemas.openxmlformats.org/drawingml/2006/main"

    // The identifiers PowerPoint gives its built in styles; files need not define them.
    private val mediumStyle2 = mapOf(
        "{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}" to "accent1",
        "{21E4AEA4-8DFA-4A89-87EB-49C32662AFE0}" to "accent2",
        "{F5AB1C69-6EDB-4FF4-983F-18BD219EF322}" to "accent3",
        "{00A15C55-8517-42AA-B614-E9B94910E393}" to "accent4",
        "{7DF18680-E054-41AD-8BC1-D1AEF772440D}" to "accent5",
        "{93296810-A885-4BE3-A3E7-6D5BEEA58F35}" to "accent6",
        "{073A0DAA-6AF3-43AB-8588-CEC1D06C72B9}" to "dk1",
    )

    const val NO_STYLE_NO_GRID = "{2D5ABB26-0587-4C30-8999-92F81FD0307C}"
    const val NO_STYLE_GRID = "{5940675A-B579-460E-94D1-54222C63F5DA}"

    /** The definition of a built in style, or null if [id] is not one we know. */
    fun builtin(id: String): XmlNode? {
        val accent = mediumStyle2[id]
        val xml = when {
            accent != null -> medium2(accent)
            id == NO_STYLE_NO_GRID -> "<a:tblStyle xmlns:a=\"$NS\"><a:wholeTbl><a:tcTxStyle><a:schemeClr val=\"tx1\"/></a:tcTxStyle><a:tcStyle><a:tcBdr/></a:tcStyle></a:wholeTbl></a:tblStyle>"
            id == NO_STYLE_GRID -> {
                val line = "<a:ln w=\"12700\" cmpd=\"sng\"><a:solidFill><a:schemeClr val=\"tx1\"/></a:solidFill></a:ln>"
                "<a:tblStyle xmlns:a=\"$NS\"><a:wholeTbl><a:tcTxStyle><a:schemeClr val=\"tx1\"/></a:tcTxStyle><a:tcStyle><a:tcBdr>" +
                    "<a:left>$line</a:left><a:right>$line</a:right><a:top>$line</a:top><a:bottom>$line</a:bottom>" +
                    "<a:insideH>$line</a:insideH><a:insideV>$line</a:insideV></a:tcBdr></a:tcStyle></a:wholeTbl></a:tblStyle>"
            }
            else -> return null
        }
        return Xml.parse(xml)
    }

    private fun medium2(accent: String): String {
        fun border(w: Int) = "<a:ln w=\"$w\" cmpd=\"sng\"><a:solidFill><a:schemeClr val=\"lt1\"/></a:solidFill></a:ln>"
        val thin = border(12700)
        val thick = border(38100)
        fun fill(tint: Int?) = if (tint == null) {
            "<a:fill><a:solidFill><a:schemeClr val=\"$accent\"/></a:solidFill></a:fill>"
        } else {
            "<a:fill><a:solidFill><a:schemeClr val=\"$accent\"><a:tint val=\"$tint\"/></a:schemeClr></a:solidFill></a:fill>"
        }
        val dark = "<a:tcTxStyle b=\"on\"><a:schemeClr val=\"lt1\"/></a:tcTxStyle>"
        return "<a:tblStyle xmlns:a=\"$NS\">" +
            "<a:wholeTbl><a:tcTxStyle><a:schemeClr val=\"dk1\"/></a:tcTxStyle><a:tcStyle><a:tcBdr>" +
            "<a:left>$thin</a:left><a:right>$thin</a:right><a:top>$thin</a:top><a:bottom>$thin</a:bottom>" +
            "<a:insideH>$thin</a:insideH><a:insideV>$thin</a:insideV></a:tcBdr>${fill(20000)}</a:tcStyle></a:wholeTbl>" +
            "<a:band1H><a:tcStyle><a:tcBdr/>${fill(40000)}</a:tcStyle></a:band1H>" +
            "<a:band1V><a:tcStyle><a:tcBdr/>${fill(40000)}</a:tcStyle></a:band1V>" +
            "<a:lastCol>$dark<a:tcStyle><a:tcBdr/>${fill(null)}</a:tcStyle></a:lastCol>" +
            "<a:firstCol>$dark<a:tcStyle><a:tcBdr/>${fill(null)}</a:tcStyle></a:firstCol>" +
            "<a:lastRow>$dark<a:tcStyle><a:tcBdr><a:top>$thick</a:top></a:tcBdr>${fill(null)}</a:tcStyle></a:lastRow>" +
            "<a:firstRow>$dark<a:tcStyle><a:tcBdr><a:bottom>$thick</a:bottom></a:tcBdr>${fill(null)}</a:tcStyle></a:firstRow>" +
            "</a:tblStyle>"
    }
}
