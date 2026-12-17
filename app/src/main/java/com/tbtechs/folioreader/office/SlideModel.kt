package com.tbtechs.folioreader.office

/*
 * What a slide looks like once the file's inheritance (theme, master, layout, placeholders, table
 * styles) has been worked out. Nothing here depends on Android, so it can be tested on a plain JVM.
 * Lengths of shapes are in EMU (914400 per inch), text sizes and margins in points, angles in degrees.
 */

const val EMU_PER_POINT = 12700.0

/** Where a shape is: top left corner, size, and rotation (clockwise) and flips about its centre. */
class Xfrm(
    val x: Double, val y: Double, val w: Double, val h: Double,
    val rot: Double = 0.0, val flipH: Boolean = false, val flipV: Boolean = false,
)

sealed class Fill

object NoFill : Fill()

class SolidFill(val color: Int) : Fill()

class GradStop(val pos: Float, val color: Int)

/** [angle] is in degrees clockwise from left to right; [radial] gradients are centred at ([cx], [cy]) of the shape. */
class GradientFill(
    val stops: List<GradStop>, val angle: Float, val radial: Boolean,
    val cx: Float = 0.5f, val cy: Float = 0.5f,
) : Fill()

class PatternFill(val preset: String, val foreground: Int, val background: Int) : Fill()

/** A picture used as a fill. [crop] is left, top, right, bottom as fractions of the picture, or null. */
class PictureFill(val part: String, val alpha: Float, val tile: Boolean, val crop: FloatArray?) : Fill()

/** [size] and [length] are 0 (small), 1 (medium) or 2 (large). */
class ArrowHead(val type: String, val size: Int, val length: Int)

class LineStyle(
    val width: Double,
    val color: Int,
    val dash: String,
    val cap: String,
    val join: String,
    val head: ArrowHead?,
    val tail: ArrowHead?,
)

class Shadow(val dx: Double, val dy: Double, val blur: Double, val color: Int)

/** What a shape is made of: a preset by name or a custom outline, plus its adjust values. */
class GeoSpec(val preset: String?, val custom: GeoDef?, val adjusts: Map<String, String>) {
    companion object {
        val RECT = GeoSpec("rect", null, emptyMap())
    }
}

/** Where a hyperlink leads: a web or mail address, or another slide (zero based). */
class LinkTarget(val uri: String?, val slide: Int)

class RunStyle(
    val size: Float,
    val bold: Boolean,
    val italic: Boolean,
    val underline: Boolean,
    val strike: Boolean,
    /** Fraction of the size the text is raised (negative: lowered). */
    val baseline: Float,
    /** Extra space between letters, in points. */
    val spacing: Float,
    val color: Int,
    val font: String,
    /** 0 as written, 1 all capitals, 2 small capitals. */
    val caps: Int,
    val highlight: Int,
)

/** A piece of text in one style. A run whose [text] is "\n" is a line break inside a paragraph. */
class TextRun(val text: String, val style: RunStyle, val link: LinkTarget?, val field: String? = null)

class Bullet(
    /** 0 none, 1 a character, 2 automatic numbering. */
    val kind: Int,
    val text: String,
    val font: String?,
    val color: Int?,
    /** Bullet size as a fraction of the text size. */
    val size: Float,
    val numbering: String,
    val startAt: Int,
)

class ParaStyle(
    val level: Int,
    val marginLeft: Float,
    val marginRight: Float,
    val indent: Float,
    /** 0 left, 1 centre, 2 right, 3 justified. */
    val align: Int,
    val rtl: Boolean,
    /** Line spacing as a fraction of single spacing; zero when [lineSpacingPoints] applies. */
    val lineSpacing: Float,
    val lineSpacingPoints: Float,
    /** Space before and after in points; negative values are percentages of the line (-0.2 = 20%). */
    val spaceBefore: Float,
    val spaceAfter: Float,
    val bullet: Bullet,
    val tabSize: Float,
)

class TextParagraph(val style: ParaStyle, val runs: List<TextRun>, val endStyle: RunStyle)

class BodyStyle(
    val left: Float, val top: Float, val right: Float, val bottom: Float,
    /** 0 top, 1 middle, 2 bottom. */
    val anchor: Int,
    val anchorCenter: Boolean,
    val wrap: Boolean,
    /** "horz", "vert", "vert270", "eaVert", ... */
    val vertical: String,
    val rotation: Float,
    /** 0 none, 1 shrink text on overflow, 2 grow the shape. */
    val autofit: Int,
    val fontScale: Float,
    val lineReduction: Float,
    val columns: Int,
    val columnSpacing: Float,
)

class TextBody(val body: BodyStyle, val paragraphs: List<TextParagraph>) {
    val isEmpty: Boolean
        get() = paragraphs.all { p -> p.runs.all { it.text.isEmpty() } }

    fun plainText(): String = paragraphs.joinToString("\n") { p -> p.runs.joinToString("") { it.text.replace("\n", " ") } }
}

sealed class SlideShape(val xf: Xfrm, val name: String)

class AutoShape(
    xf: Xfrm, name: String,
    val geometry: GeoSpec,
    val fill: Fill?,
    val line: LineStyle?,
    val shadow: Shadow?,
    val text: TextBody?,
    val link: LinkTarget?,
    val isTitle: Boolean,
) : SlideShape(xf, name)

class PictureShape(
    xf: Xfrm, name: String,
    /** The picture's part name; null when the file did not say. */
    val part: String?,
    val crop: FloatArray?,
    val geometry: GeoSpec,
    val line: LineStyle?,
    val shadow: Shadow?,
    val alpha: Float,
    val grayscale: Boolean,
    val link: LinkTarget?,
) : SlideShape(xf, name)

class TableCell(
    val text: TextBody?,
    val gridSpan: Int,
    val rowSpan: Int,
    /** True for cells that are covered by a merged cell to their left or above. */
    val merged: Boolean,
    val fill: Fill?,
    /** Left, right, top, bottom borders; null means none. */
    val borders: Array<LineStyle?>,
    val marginLeft: Float, val marginRight: Float, val marginTop: Float, val marginBottom: Float,
    val anchor: Int,
)

class TableRow(val height: Double, val cells: List<TableCell>)

class TableShape(xf: Xfrm, name: String, val columns: List<Double>, val rows: List<TableRow>) : SlideShape(xf, name)

/** Something the reader can't draw (a chart, a video, an equation...), shown as a labelled box. */
class PlaceholderShape(xf: Xfrm, name: String, val label: String) : SlideShape(xf, name)

class Slide(
    val index: Int,
    val width: Double,
    val height: Double,
    val background: Fill?,
    val shapes: List<SlideShape>,
    val title: String?,
    /** Short descriptions of content that could not be shown ("charts", "SmartArt"...). */
    val unsupported: Set<String>,
    val notes: String?,
)
