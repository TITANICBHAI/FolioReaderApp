package com.tbtechs.folioreader.office.docx

/*
 * A Word document as the reader hands it to the page layout. All lengths are in points and all colours
 * are ARGB. Nothing here depends on Android, so the reading can be tested on its own.
 */

/** How one stretch of text looks. A null colour means "automatic", which is drawn as black. */
data class CharStyle(
    val font: String,
    val size: Float,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strike: Boolean = false,
    val color: Int? = null,
    val background: Int? = null,
    /** 1 for superscript, -1 for subscript. */
    val shift: Int = 0,
    val caps: Boolean = false,
    val smallCaps: Boolean = false,
)

/** Where a tap goes: a web or mail address, or a bookmark inside the document. */
data class WordLink(val uri: String?, val anchor: String?)

sealed interface Piece

class TextPiece(val text: String, val style: CharStyle, val link: WordLink? = null) : Piece

/** A picture that sits in the line of text. [part] is null for a picture that can't be shown. */
class ImagePiece(val part: String?, val width: Float, val height: Float, val style: CharStyle) : Piece

/** A page number that is only known once the pages are: [total] asks for the number of pages. */
class PageField(val total: Boolean, val style: CharStyle) : Piece

/** A footnote or endnote mark; [blocks] is the note's own text. */
class NotePiece(val label: String, val style: CharStyle, val blocks: List<Block>) : Piece

/** What follows starts on a new page, or in the next column. */
class BreakPiece(val column: Boolean) : Piece

class Line(val width: Float, val color: Int)

class Borders(val top: Line? = null, val left: Line? = null, val bottom: Line? = null, val right: Line? = null) {
    val any: Boolean get() = top != null || left != null || bottom != null || right != null
}

class TabStop(val position: Float, val kind: Int, val dots: Boolean) {
    companion object {
        const val LEFT = 0
        const val CENTER = 1
        const val RIGHT = 2
    }
}

object Align {
    const val START = 0
    const val CENTER = 1
    const val END = 2
    const val JUSTIFY = 3
}

class ParagraphFormat(
    val align: Int = Align.START,
    /** Room kept free before the text on the side where lines begin. */
    val indentStart: Float = 0f,
    val indentEnd: Float = 0f,
    /** How much further in the first line starts; negative for a hanging indent. */
    val firstLine: Float = 0f,
    val spaceBefore: Float = 0f,
    val spaceAfter: Float = 0f,
    /** A share of the natural line height, used when [lineExact] and [lineAtLeast] are zero. */
    val lineMultiple: Float = 1f,
    val lineExact: Float = 0f,
    val lineAtLeast: Float = 0f,
    val keepNext: Boolean = false,
    val keepLines: Boolean = false,
    val widowControl: Boolean = true,
    val pageBreakBefore: Boolean = false,
    val shade: Int? = null,
    val borders: Borders = Borders(),
    val tabs: List<TabStop> = emptyList(),
    /** 0 for a first level heading, -1 for body text. */
    val outlineLevel: Int = -1,
    val rightToLeft: Boolean = false,
    val contextualSpacing: Boolean = false,
    val style: String = "",
)

/** The number or bullet in front of a list paragraph. */
class Marker(val text: String, val style: CharStyle)

sealed interface Block

class Paragraph(
    val format: ParagraphFormat,
    val marker: Marker?,
    val pieces: List<Piece>,
    /** The look of the paragraph mark, which sets the height of an empty line. */
    val mark: CharStyle,
    val bookmarks: List<String> = emptyList(),
) : Block {
    fun plainText(): String = buildString { for (p in pieces) if (p is TextPiece) append(p.text) }
}

class Cell(
    /** The grid column the cell starts in and how many it covers. */
    val column: Int,
    val span: Int,
    val blocks: List<Block>,
    val shade: Int?,
    val borders: Borders,
    /** True when the cell continues the one above it. */
    val merged: Boolean,
    /** 0 top, 1 middle, 2 bottom. */
    val verticalAlign: Int,
    val marginLeft: Float,
    val marginRight: Float,
    val marginTop: Float,
    val marginBottom: Float,
)

class Row(
    val cells: List<Cell>,
    val height: Float,
    val exactHeight: Boolean,
    /** Repeated at the top of every page the table runs on to. */
    val header: Boolean,
)

class Table(
    val columns: FloatArray,
    val rows: List<Row>,
    val align: Int,
    val indent: Float,
) : Block

class PageSetup(
    val width: Float,
    val height: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val left: Float,
    val headerDistance: Float,
    val footerDistance: Float,
    val columns: Int,
    val columnGap: Float,
)

class Section(
    val setup: PageSetup,
    val blocks: List<Block>,
    val header: List<Block>,
    val footer: List<Block>,
    /** Used for the first page of the section when it is set up to differ; null when it isn't. */
    val firstHeader: List<Block>?,
    val firstFooter: List<Block>?,
    /** Starts on the same page as the section before it. */
    val continuous: Boolean,
    val firstPageNumber: Int?,
)

class WordFile(
    val sections: List<Section>,
    /** Things in the file that will not be shown, in words ("charts"). */
    val missing: List<String>,
    val properties: List<Pair<String, String>>,
)
