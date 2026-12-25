package com.tbtechs.folioreader.office.docx

import com.tbtechs.folioreader.office.OpcPackage
import com.tbtechs.folioreader.office.TestFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reads small documents written out by hand, so that each rule of the format is checked on its own. */
class DocxReaderTest {
    private val ns = "xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\" " +
        "xmlns:r=\"${TestFiles.NS_R}\""
    private val relsNs = "http://schemas.openxmlformats.org/package/2006/relationships"

    private fun rel(id: String, type: String, target: String, external: Boolean = false): String {
        val mode = if (external) " TargetMode=\"External\"" else ""
        return "<Relationship Id=\"$id\" Type=\"${TestFiles.REL}/$type\" Target=\"$target\"$mode/>"
    }

    private fun read(body: String, parts: Map<String, String> = emptyMap(), extraRels: String = ""): WordFile {
        val rels = StringBuilder(extraRels)
        if ("word/styles.xml" in parts) rels.append(rel("s", "styles", "styles.xml"))
        if ("word/numbering.xml" in parts) rels.append(rel("n", "numbering", "numbering.xml"))
        if ("word/footnotes.xml" in parts) rels.append(rel("f", "footnotes", "footnotes.xml"))
        val entries = LinkedHashMap<String, ByteArray>()
        entries["_rels/.rels"] =
            "<Relationships xmlns=\"$relsNs\">${rel("d", "officeDocument", "word/document.xml")}</Relationships>".toByteArray()
        entries["word/document.xml"] = "<w:document $ns><w:body>$body</w:body></w:document>".toByteArray()
        entries["word/_rels/document.xml.rels"] = "<Relationships xmlns=\"$relsNs\">$rels</Relationships>".toByteArray()
        for ((name, xml) in parts) entries[name] = xml.toByteArray()
        return OpcPackage.open(TestFiles.zip(entries)).use { DocxReader.read(it) }
    }

    private fun run(text: String, properties: String = "") = "<w:r><w:rPr>$properties</w:rPr><w:t xml:space=\"preserve\">$text</w:t></w:r>"

    private fun p(content: String, properties: String = "") = "<w:p><w:pPr>$properties</w:pPr>$content</w:p>"

    private fun paragraphs(file: WordFile) = file.sections.flatMap { it.blocks }.filterIsInstance<Paragraph>()

    private fun Paragraph.texts() = pieces.filterIsInstance<TextPiece>()

    @Test
    fun stylesPassDownThroughTheOnesTheyAreBasedOn() {
        val styles = "<w:styles $ns>" +
            "<w:docDefaults><w:rPrDefault><w:rPr><w:sz w:val=\"22\"/></w:rPr></w:rPrDefault></w:docDefaults>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Base\"><w:name w:val=\"Base\"/><w:rPr><w:b/><w:color w:val=\"C00000\"/></w:rPr>" +
            "<w:pPr><w:spacing w:after=\"200\"/></w:pPr></w:style>" +
            "<w:style w:type=\"paragraph\" w:styleId=\"Heading2\"><w:name w:val=\"heading 2\"/><w:basedOn w:val=\"Base\"/>" +
            "<w:rPr><w:sz w:val=\"32\"/></w:rPr></w:style></w:styles>"
        val file = read(
            p(run("Title") + run(" plain", "<w:b w:val=\"0\"/>"), "<w:pStyle w:val=\"Heading2\"/><w:jc w:val=\"center\"/>") +
                p(run("body")),
            mapOf("word/styles.xml" to styles),
        )
        val (heading, body) = paragraphs(file)
        val first = heading.texts()[0].style
        assertEquals(16f, first.size, 0f)
        assertTrue(first.bold)
        assertEquals(0xFFC00000.toInt(), first.color)
        assertTrue(!heading.texts()[1].style.bold)
        assertEquals(1, heading.format.outlineLevel)
        assertEquals(Align.CENTER, heading.format.align)
        assertEquals(10f, heading.format.spaceAfter, 0.01f)
        assertEquals(11f, body.texts()[0].style.size, 0f)
        assertEquals(-1, body.format.outlineLevel)
    }

    @Test
    fun listsAreNumberedAndRestartBelowANewItem() {
        fun level(index: Int, format: String, text: String) = "<w:lvl w:ilvl=\"$index\"><w:start w:val=\"1\"/>" +
            "<w:numFmt w:val=\"$format\"/><w:lvlText w:val=\"$text\"/>" +
            "<w:pPr><w:ind w:left=\"${720 * (index + 1)}\" w:hanging=\"360\"/></w:pPr></w:lvl>"
        val numbering = "<w:numbering $ns><w:abstractNum w:abstractNumId=\"0\">" +
            level(0, "decimal", "%1.") + level(1, "lowerLetter", "%1%2)") +
            "</w:abstractNum><w:num w:numId=\"1\"><w:abstractNumId w:val=\"0\"/></w:num></w:numbering>"
        fun item(level: Int) = p(run("x"), "<w:numPr><w:ilvl w:val=\"$level\"/><w:numId w:val=\"1\"/></w:numPr>")
        val file = read(item(0) + item(1) + item(1) + item(0) + item(1), mapOf("word/numbering.xml" to numbering))
        val markers = paragraphs(file).map { it.marker?.text }
        assertEquals(listOf("1.", "1a)", "1b)", "2.", "2a)"), markers)
        val format = paragraphs(file)[1].format
        assertEquals(72f, format.indentStart, 0.01f)
        assertEquals(-18f, format.firstLine, 0.01f)
    }

    @Test
    fun romanAndLetterNumbersCountAsWordDoes() {
        assertEquals("XIV", Numbering.number(14, "upperRoman"))
        assertEquals("aa", Numbering.number(27, "lowerLetter"))
        assertEquals("22nd", Numbering.number(22, "ordinal"))
        assertEquals("13th", Numbering.number(13, "ordinal"))
    }

    @Test
    fun deletedAndHiddenTextIsLeftOutAndInsertedTextKept() {
        val file = read(
            p(
                run("a") + "<w:del><w:r><w:delText>gone</w:delText></w:r></w:del>" + "<w:ins>${run("b")}</w:ins>" +
                    run("secret", "<w:vanish/>") + "<w:sdt><w:sdtContent>${run("c")}</w:sdtContent></w:sdt>",
            ),
        )
        assertEquals("abc", paragraphs(file).single().plainText())
    }

    @Test
    fun linksAndPageNumbersAreRecognised() {
        val field = { kind: String -> "<w:r><w:fldChar w:fldCharType=\"$kind\"/></w:r>" }
        val body = p(
            "<w:hyperlink r:id=\"h\">${run("site")}</w:hyperlink>" + "<w:hyperlink w:anchor=\"here\">${run("jump")}</w:hyperlink>" +
                field("begin") + "<w:r><w:instrText> PAGE </w:instrText></w:r>" + field("separate") + run("7") + field("end") +
                "<w:fldSimple w:instr=\" NUMPAGES \">${run("9")}</w:fldSimple>" + "<w:bookmarkStart w:id=\"0\" w:name=\"here\"/>",
        )
        val file = read(body, extraRels = rel("h", "hyperlink", "https://example.com/", external = true))
        val paragraph = paragraphs(file).single()
        assertEquals("https://example.com/", paragraph.texts()[0].link?.uri)
        assertEquals("here", paragraph.texts()[1].link?.anchor)
        assertEquals(listOf(false, true), paragraph.pieces.filterIsInstance<PageField>().map { it.total })
        // The numbers the fields last showed are replaced, not repeated.
        assertEquals("sitejump", paragraph.plainText())
        assertEquals(listOf("here"), paragraph.bookmarks)
    }

    @Test
    fun aLinkWrittenAsAFieldIsALink() {
        val field = { kind: String -> "<w:r><w:fldChar w:fldCharType=\"$kind\"/></w:r>" }
        val file = read(
            p(
                field("begin") + "<w:r><w:instrText> HYPERLINK \"http://example.org/x\" </w:instrText></w:r>" + field("separate") +
                    run("here") + field("end") + run("after"),
            ),
        )
        val texts = paragraphs(file).single().texts()
        assertEquals("http://example.org/x", texts[0].link?.uri)
        assertNull(texts[1].link)
    }

    @Test
    fun cellsKeepTheirSpansMergesAndBorders() {
        fun cell(properties: String, text: String) = "<w:tc><w:tcPr>$properties</w:tcPr>${p(run(text))}</w:tc>"
        val table = "<w:tbl><w:tblPr><w:tblBorders><w:top w:val=\"single\" w:sz=\"8\"/><w:insideH w:val=\"single\" w:sz=\"4\"/>" +
            "</w:tblBorders></w:tblPr><w:tblGrid><w:gridCol w:w=\"2000\"/><w:gridCol w:w=\"3000\"/></w:tblGrid>" +
            "<w:tr><w:trPr><w:tblHeader/></w:trPr>${cell("<w:gridSpan w:val=\"2\"/><w:shd w:val=\"clear\" w:fill=\"208040\"/>", "top")}</w:tr>" +
            "<w:tr>${cell("<w:vMerge w:val=\"restart\"/>", "a")}${cell("", "b")}</w:tr>" +
            "<w:tr>${cell("<w:vMerge/>", "")}${cell("", "c")}</w:tr></w:tbl>"
        val result = read(table).sections.single().blocks.single() as Table
        assertEquals(2, result.columns.size)
        assertEquals(100f, result.columns[0], 0.01f)
        assertEquals(3, result.rows.size)
        assertTrue(result.rows[0].header)
        val top = result.rows[0].cells.single()
        assertEquals(2, top.span)
        assertEquals(0xFF208040.toInt(), top.shade)
        assertEquals(1f, top.borders.top!!.width, 0.01f)
        assertNotNull(top.borders.bottom)
        assertTrue(result.rows[2].cells[0].merged)
        assertEquals(1, result.rows[2].cells[1].column)
        assertNull(result.rows[2].cells[1].borders.bottom)
    }

    @Test
    fun footnotesAreNumberedAndCarryTheirText() {
        val notes = "<w:footnotes $ns><w:footnote w:type=\"separator\" w:id=\"-1\">${p("")}</w:footnote>" +
            "<w:footnote w:id=\"2\">${p("<w:r><w:footnoteRef/></w:r>" + run(" The note."))}</w:footnote></w:footnotes>"
        val file = read(p(run("Claim") + "<w:r><w:footnoteReference w:id=\"2\"/></w:r>"), mapOf("word/footnotes.xml" to notes))
        val note = paragraphs(file).single().pieces.filterIsInstance<NotePiece>().single()
        assertEquals("1", note.label)
        assertEquals("1 The note.", (note.blocks.single() as Paragraph).plainText())
    }

    @Test
    fun eachSectionHasItsOwnPage() {
        val body = p(run("one"), "<w:sectPr><w:pgSz w:w=\"11906\" w:h=\"16838\"/></w:sectPr>") + p(run("two")) +
            "<w:sectPr><w:pgSz w:w=\"16838\" w:h=\"11906\"/><w:pgMar w:left=\"1440\" w:right=\"720\"/>" +
            "<w:cols w:num=\"2\"/><w:type w:val=\"continuous\"/></w:sectPr>"
        val sections = read(body).sections
        assertEquals(2, sections.size)
        assertEquals(595.3f, sections[0].setup.width, 0.05f)
        assertEquals(1, sections[0].setup.columns)
        assertEquals(841.9f, sections[1].setup.width, 0.05f)
        assertEquals(72f, sections[1].setup.left, 0.01f)
        assertEquals(36f, sections[1].setup.right, 0.01f)
        assertEquals(2, sections[1].setup.columns)
        assertTrue(sections[1].continuous)
    }

    @Test
    fun breaksTabsAndSymbolsBecomeWhatTheyStandFor() {
        val file = read(
            p(
                "<w:r><w:t>a</w:t><w:tab/><w:t>b</w:t><w:br/><w:t>c</w:t><w:noBreakHyphen/>" +
                    "<w:sym w:font=\"Wingdings\" w:char=\"F0FC\"/><w:br w:type=\"page\"/></w:r>",
            ),
        )
        val paragraph = paragraphs(file).single()
        assertEquals("a\tb\nc\u2011\u2713", paragraph.plainText())
        assertEquals(1, paragraph.pieces.filterIsInstance<BreakPiece>().size)
    }
}
