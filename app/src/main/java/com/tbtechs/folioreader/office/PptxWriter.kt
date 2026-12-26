package com.tbtechs.folioreader.office

import java.io.OutputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val PRESENTATION_NS = "http://schemas.openxmlformats.org/presentationml/2006/main"
private const val CONTENT = "application/vnd.openxmlformats-officedocument"

/** The sizes PowerPoint allows for a slide, in EMU. */
private const val MIN_SLIDE = 914400L
private const val MAX_SLIDE = 51206400L

private const val NAMESPACES = "xmlns:a=\"$DRAWING_NS\" xmlns:r=\"$OFFICE_RELS\" xmlns:p=\"$PRESENTATION_NS\""
private const val EMPTY_TREE =
    "<p:nvGrpSpPr><p:cNvPr id=\"1\" name=\"\"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>"

/**
 * Writes a presentation slide by slide into [output]. All slides of a presentation have one size, taken
 * from the first page; pages of another shape are centred on it.
 */
class PptxWriter(output: OutputStream, firstWidth: Float, firstHeight: Float) {
    private val zip = ZipOutputStream(output)
    private val slideWidth = (firstWidth * EMU_PER_POINT).roundToLong().coerceIn(MIN_SLIDE, MAX_SLIDE)
    private val slideHeight = (firstHeight * EMU_PER_POINT).roundToLong().coerceIn(MIN_SLIDE, MAX_SLIDE)
    private var slides = 0

    /** Where a page of the given size goes on a slide: its scale in EMU per point and its corner. */
    private inner class Place(width: Float, height: Float) {
        val scale = minOf(slideWidth / width.toDouble(), slideHeight / height.toDouble())
        val left = ((slideWidth - width * scale) / 2).roundToLong()
        val top = ((slideHeight - height * scale) / 2).roundToLong()

        fun x(points: Float) = left + (points * scale).roundToLong()
        fun y(points: Float) = top + (points * scale).roundToLong()
        fun length(points: Float) = (points * scale).roundToLong().coerceAtLeast(0)

        /** A length on the page, in points on the slide. */
        fun points(length: Float) = (length * scale / EMU_PER_POINT).toFloat()
    }

    /** A slide that shows one page as a picture. */
    fun pictureSlide(bytes: ByteArray, jpeg: Boolean, width: Float, height: Float) {
        val place = Place(width, height)
        val number = slides + 1
        val name = "image$number." + if (jpeg) "jpg" else "png"
        zip.part("ppt/media/$name", bytes)
        val shape = "<p:pic><p:nvPicPr><p:cNvPr id=\"2\" name=\"Page $number\"/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>" +
            "<p:blipFill><a:blip r:embed=\"rId2\"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>" +
            "<p:spPr>${transform(place.left, place.top, place.length(width), place.length(height))}" +
            "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></p:spPr></p:pic>"
        slide(shape, relationship("rId2", "image", "../media/$name"))
    }

    /** A slide with the words of a page in text boxes where they were. */
    fun textSlide(boxes: List<TextBox>, width: Float, height: Float) {
        val place = Place(width, height)
        val shapes = StringBuilder()
        for ((index, box) in boxes.withIndex()) {
            val id = index + 2
            val size = (place.points(box.size) * 100f).roundToInt().coerceIn(100, 400000)
            val pitch = (place.points(box.pitch) * 100f).roundToInt().coerceIn(100, 158400)
            val direction = if (box.rightToLeft) " rtl=\"1\" algn=\"r\"" else ""
            shapes.append("<p:sp><p:nvSpPr><p:cNvPr id=\"$id\" name=\"Text ${index + 1}\"/><p:cNvSpPr txBox=\"1\"/><p:nvPr/></p:nvSpPr>")
            shapes.append("<p:spPr>${transform(place.x(box.left), place.y(box.top), place.length(box.width), place.length(box.height))}")
            shapes.append("<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom><a:noFill/></p:spPr>")
            // No wrapping: the lines break where they did, even if another font runs a little wider.
            shapes.append("<p:txBody><a:bodyPr wrap=\"none\" lIns=\"0\" tIns=\"0\" rIns=\"0\" bIns=\"0\"><a:noAutofit/></a:bodyPr><a:lstStyle/>")
            for (line in box.lines) {
                shapes.append("<a:p><a:pPr$direction><a:lnSpc><a:spcPts val=\"$pitch\"/></a:lnSpc></a:pPr>")
                shapes.append("<a:r><a:rPr sz=\"$size\"/><a:t>${escapeXml(line)}</a:t></a:r></a:p>")
            }
            shapes.append("</p:txBody></p:sp>")
        }
        slide(shapes.toString(), "")
    }

    private fun transform(x: Long, y: Long, width: Long, height: Long) =
        "<a:xfrm><a:off x=\"$x\" y=\"$y\"/><a:ext cx=\"$width\" cy=\"$height\"/></a:xfrm>"

    private fun slide(shapes: String, more: String) {
        slides++
        zip.part(
            "ppt/slides/slide$slides.xml",
            "<p:sld $NAMESPACES><p:cSld><p:spTree>$EMPTY_TREE$shapes</p:spTree></p:cSld>" +
                "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>",
        )
        zip.part(
            "ppt/slides/_rels/slide$slides.xml.rels",
            relationships(relationship("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml") + more),
        )
    }

    /** Writes what ties the slides together. The stream is finished but left open. */
    fun finish() {
        val ids = StringBuilder()
        val links = StringBuilder(relationship("rId1", "slideMaster", "slideMasters/slideMaster1.xml"))
        links.append(relationship("rId2", "theme", "theme/theme1.xml"))
        val types = StringBuilder()
        for (number in 1..slides) {
            ids.append("<p:sldId id=\"${255 + number}\" r:id=\"rIdS$number\"/>")
            links.append(relationship("rIdS$number", "slide", "slides/slide$number.xml"))
            types.append(override("/ppt/slides/slide$number.xml", "presentationml.slide+xml"))
        }
        zip.part(
            "ppt/presentation.xml",
            "<p:presentation $NAMESPACES><p:sldMasterIdLst><p:sldMasterId id=\"2147483648\" r:id=\"rId1\"/></p:sldMasterIdLst>" +
                (if (slides > 0) "<p:sldIdLst>$ids</p:sldIdLst>" else "") +
                "<p:sldSz cx=\"$slideWidth\" cy=\"$slideHeight\"/><p:notesSz cx=\"6858000\" cy=\"9144000\"/></p:presentation>",
        )
        zip.part("ppt/_rels/presentation.xml.rels", relationships(links.toString()))
        zip.part(
            "ppt/slideMasters/slideMaster1.xml",
            "<p:sldMaster $NAMESPACES><p:cSld><p:bg><p:bgPr><a:solidFill><a:srgbClr val=\"FFFFFF\"/></a:solidFill>" +
                "<a:effectLst/></p:bgPr></p:bg><p:spTree>$EMPTY_TREE</p:spTree></p:cSld>" +
                "<p:clrMap bg1=\"lt1\" tx1=\"dk1\" bg2=\"lt2\" tx2=\"dk2\" accent1=\"accent1\" accent2=\"accent2\" " +
                "accent3=\"accent3\" accent4=\"accent4\" accent5=\"accent5\" accent6=\"accent6\" hlink=\"hlink\" folHlink=\"folHlink\"/>" +
                "<p:sldLayoutIdLst><p:sldLayoutId id=\"2147483649\" r:id=\"rId1\"/></p:sldLayoutIdLst></p:sldMaster>",
        )
        zip.part(
            "ppt/slideMasters/_rels/slideMaster1.xml.rels",
            relationships(
                relationship("rId1", "slideLayout", "../slideLayouts/slideLayout1.xml") +
                    relationship("rId2", "theme", "../theme/theme1.xml"),
            ),
        )
        zip.part(
            "ppt/slideLayouts/slideLayout1.xml",
            "<p:sldLayout $NAMESPACES type=\"blank\" preserve=\"1\"><p:cSld name=\"Blank\"><p:spTree>$EMPTY_TREE</p:spTree></p:cSld>" +
                "<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>",
        )
        zip.part(
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels",
            relationships(relationship("rId1", "slideMaster", "../slideMasters/slideMaster1.xml")),
        )
        zip.part("ppt/theme/theme1.xml", theme())
        zip.part("_rels/.rels", relationships(relationship("rId1", "officeDocument", "ppt/presentation.xml")))
        zip.part(
            "[Content_Types].xml",
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">$PICTURE_DEFAULTS" +
                override("/ppt/presentation.xml", "presentationml.presentation.main+xml") +
                override("/ppt/slideMasters/slideMaster1.xml", "presentationml.slideMaster+xml") +
                override("/ppt/slideLayouts/slideLayout1.xml", "presentationml.slideLayout+xml") +
                override("/ppt/theme/theme1.xml", "theme+xml") + types + "</Types>",
        )
        zip.finish()
    }

    private fun override(part: String, type: String) = "<Override PartName=\"$part\" ContentType=\"$CONTENT.$type\"/>"

    /** The plain theme every presentation must carry: colours, fonts and line and fill styles. */
    private fun theme(): String {
        val colours = listOf(
            "dk1" to "000000", "lt1" to "FFFFFF", "dk2" to "44546A", "lt2" to "E7E6E6",
            "accent1" to "4472C4", "accent2" to "ED7D31", "accent3" to "A5A5A5", "accent4" to "FFC000",
            "accent5" to "5B9BD5", "accent6" to "70AD47", "hlink" to "0563C1", "folHlink" to "954F72",
        ).joinToString("") { (name, value) -> "<a:$name><a:srgbClr val=\"$value\"/></a:$name>" }
        val font = "<a:latin typeface=\"Calibri\"/><a:ea typeface=\"\"/><a:cs typeface=\"\"/>"
        val fill = "<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>"
        val line = "<a:ln w=\"6350\">$fill</a:ln>"
        val effect = "<a:effectStyle><a:effectLst/></a:effectStyle>"
        return "<a:theme xmlns:a=\"$DRAWING_NS\" name=\"Plain\"><a:themeElements>" +
            "<a:clrScheme name=\"Plain\">$colours</a:clrScheme>" +
            "<a:fontScheme name=\"Plain\"><a:majorFont>$font</a:majorFont><a:minorFont>$font</a:minorFont></a:fontScheme>" +
            "<a:fmtScheme name=\"Plain\"><a:fillStyleLst>$fill$fill$fill</a:fillStyleLst>" +
            "<a:lnStyleLst>$line$line$line</a:lnStyleLst><a:effectStyleLst>$effect$effect$effect</a:effectStyleLst>" +
            "<a:bgFillStyleLst>$fill$fill$fill</a:bgFillStyleLst></a:fmtScheme>" +
            "</a:themeElements></a:theme>"
    }
}
