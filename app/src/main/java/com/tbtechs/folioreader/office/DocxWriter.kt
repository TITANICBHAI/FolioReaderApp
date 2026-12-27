package com.tbtechs.folioreader.office

import java.io.OutputStream
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private const val WORD_NS = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

/** Word measures pages in twentieths of a point, and takes no page longer than 22 inches. */
private const val MAX_PAGE_POINTS = 1584f
private const val MIN_PAGE_POINTS = 72f

private fun twips(points: Float) = (points * 20f).roundToInt()

/**
 * Writes a Word document page by page into [output]: each page of the source becomes a section of its
 * own size, so pages that lie on their side stay that way.
 */
class DocxWriter(output: OutputStream) {
    private val zip = ZipOutputStream(output)
    private val body = StringBuilder()
    private val links = StringBuilder(relationship("rId1", "styles", "styles.xml"))
    private var pictures = 0

    private class Para(val properties: String, val runs: String)

    /** The page written last, held back until it is known whether another follows. */
    private var held: List<Para> = emptyList()
    private var heldSection = ""

    /** A page that is one picture, edge to edge. [jpeg] says which kind of picture [bytes] are. */
    fun picturePage(bytes: ByteArray, jpeg: Boolean, width: Float, height: Float) {
        val fit = minOf(1f, MAX_PAGE_POINTS / maxOf(width, height))
        val pageWidth = (width * fit).coerceAtLeast(MIN_PAGE_POINTS)
        val pageHeight = (height * fit).coerceAtLeast(MIN_PAGE_POINTS)
        pictures++
        val name = "page$pictures." + if (jpeg) "jpg" else "png"
        zip.part("word/media/$name", bytes)
        links.append(relationship("rIdP$pictures", "image", "media/$name"))
        // A little short of the page, or the empty line the picture sits on runs over onto a second page.
        val shrink = minOf(1f, (pageHeight - 3f) / (height * fit), pageWidth / (width * fit))
        val cx = (width * fit * shrink * EMU_PER_POINT).roundToLong()
        val cy = (height * fit * shrink * EMU_PER_POINT).roundToLong()
        val picture = "<w:r><w:rPr><w:sz w:val=\"2\"/></w:rPr><w:drawing>" +
            "<wp:inline distT=\"0\" distB=\"0\" distL=\"0\" distR=\"0\"><wp:extent cx=\"$cx\" cy=\"$cy\"/>" +
            "<wp:docPr id=\"$pictures\" name=\"Page $pictures\"/>" +
            "<a:graphic xmlns:a=\"$DRAWING_NS\">" +
            "<a:graphicData uri=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:pic xmlns:pic=\"http://schemas.openxmlformats.org/drawingml/2006/picture\">" +
            "<pic:nvPicPr><pic:cNvPr id=\"$pictures\" name=\"$name\"/><pic:cNvPicPr/></pic:nvPicPr>" +
            "<pic:blipFill><a:blip r:embed=\"rIdP$pictures\"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>" +
            "<pic:spPr><a:xfrm><a:off x=\"0\" y=\"0\"/><a:ext cx=\"$cx\" cy=\"$cy\"/></a:xfrm>" +
            "<a:prstGeom prst=\"rect\"><a:avLst/></a:prstGeom></pic:spPr></pic:pic>" +
            "</a:graphicData></a:graphic></wp:inline></w:drawing></w:r>"
        val spacing = "<w:spacing w:before=\"0\" w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/>"
        page(listOf(Para(spacing, picture)), section(pageWidth, pageHeight, 0f, 0f, 0f, 0f))
    }

    /** A page of running text. [left] and [top] are where its text started on the source page. */
    fun textPage(paragraphs: List<TextPara>, width: Float, height: Float, left: Float, top: Float) {
        val fit = minOf(1f, MAX_PAGE_POINTS / maxOf(width, height))
        val pageWidth = (width * fit).coerceAtLeast(MIN_PAGE_POINTS)
        val pageHeight = (height * fit).coerceAtLeast(MIN_PAGE_POINTS)
        val marginX = (left * fit).coerceIn(18f, 72f).coerceAtMost(pageWidth / 4)
        val marginTop = (top * fit).coerceIn(18f, 72f).coerceAtMost(pageHeight / 4)
        val made = paragraphs.map { paragraph(it, fit) }
        page(made.ifEmpty { listOf(Para("", "")) }, section(pageWidth, pageHeight, marginX, marginX, marginTop, 18f))
    }

    private fun paragraph(paragraph: TextPara, fit: Float): Para {
        val properties = StringBuilder()
        if (paragraph.tabs.isNotEmpty()) {
            properties.append("<w:tabs>")
            for (tab in paragraph.tabs) properties.append("<w:tab w:val=\"left\" w:pos=\"${twips(tab * fit)}\"/>")
            properties.append("</w:tabs>")
        }
        if (paragraph.rightToLeft) properties.append("<w:bidi/>")
        properties.append("<w:spacing w:before=\"${twips(paragraph.spaceBefore * fit)}\" w:after=\"0\"/>")
        if (paragraph.indent * fit >= 4f) properties.append("<w:ind w:left=\"${twips(paragraph.indent * fit)}\"/>")
        if (paragraph.centred) properties.append("<w:jc w:val=\"center\"/>")
        val half = (paragraph.size * fit * 2f).roundToInt().coerceIn(8, 400)
        val look = "<w:rPr><w:sz w:val=\"$half\"/><w:szCs w:val=\"$half\"/>" +
            (if (paragraph.rightToLeft) "<w:rtl/>" else "") + "</w:rPr>"
        val runs = paragraph.text.split('\t').mapIndexed { index, piece ->
            val tab = if (index == 0) "" else "<w:tab/>"
            "<w:r>$look$tab<w:t xml:space=\"preserve\">${escapeXml(piece)}</w:t></w:r>"
        }.joinToString("")
        return Para(properties.toString(), runs)
    }

    private fun section(width: Float, height: Float, left: Float, right: Float, top: Float, bottom: Float): String {
        val turned = if (width > height) " w:orient=\"landscape\"" else ""
        return "<w:sectPr><w:pgSz w:w=\"${twips(width)}\" w:h=\"${twips(height)}\"$turned/>" +
            "<w:pgMar w:top=\"${twips(top)}\" w:right=\"${twips(right)}\" w:bottom=\"${twips(bottom)}\" " +
            "w:left=\"${twips(left)}\" w:header=\"0\" w:footer=\"0\" w:gutter=\"0\"/></w:sectPr>"
    }

    private fun page(paragraphs: List<Para>, section: String) {
        release(last = false)
        held = paragraphs
        heldSection = section
    }

    private fun release(last: Boolean) {
        for ((index, para) in held.withIndex()) {
            // A section ends inside its last paragraph, except the last one, which ends the body.
            val end = if (!last && index == held.lastIndex) heldSection else ""
            body.append("<w:p><w:pPr>").append(para.properties).append(end).append("</w:pPr>").append(para.runs).append("</w:p>")
        }
        if (last) body.append(heldSection)
        held = emptyList()
    }

    /** Writes what ties the pages together. The stream is finished but left open. */
    fun finish() {
        release(last = true)
        zip.part(
            "word/document.xml",
            "<w:document xmlns:w=\"$WORD_NS\" xmlns:r=\"$OFFICE_RELS\" " +
                "xmlns:wp=\"http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing\">" +
                "<w:body>$body</w:body></w:document>",
        )
        zip.part("word/_rels/document.xml.rels", relationships(links.toString()))
        zip.part(
            "word/styles.xml",
            "<w:styles xmlns:w=\"$WORD_NS\"><w:docDefaults><w:rPrDefault><w:rPr>" +
                "<w:rFonts w:ascii=\"Calibri\" w:hAnsi=\"Calibri\" w:eastAsia=\"Calibri\" w:cs=\"Arial\"/>" +
                "<w:sz w:val=\"22\"/><w:szCs w:val=\"22\"/></w:rPr></w:rPrDefault>" +
                "<w:pPrDefault><w:pPr><w:spacing w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr></w:pPrDefault>" +
                "</w:docDefaults>" +
                "<w:style w:type=\"paragraph\" w:default=\"1\" w:styleId=\"Normal\"><w:name w:val=\"Normal\"/></w:style>" +
                "</w:styles>",
        )
        zip.part("_rels/.rels", relationships(relationship("rId1", "officeDocument", "word/document.xml")))
        zip.part(
            "[Content_Types].xml",
            "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">$PICTURE_DEFAULTS" +
                "<Override PartName=\"/word/document.xml\" " +
                "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/>" +
                "<Override PartName=\"/word/styles.xml\" " +
                "ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml\"/>" +
                "</Types>",
        )
        zip.finish()
    }
}
