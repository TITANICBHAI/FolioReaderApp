package com.tbtechs.folioreader.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * How a presentation becomes slides: the slide size, which shapes are kept, what a slide takes from its layout
 * and master, backgrounds, pictures, frames (charts, SmartArt, embedded objects), tables, groups, fills, lines,
 * shadows, and the limits that keep a hostile file harmless. Every file is built from a few lines of XML, so the
 * expected result can be checked against what the test says.
 */
class PptxStructureTest {
    private val chartUri = "http://schemas.openxmlformats.org/drawingml/2006/chart"
    private val tableUri = "http://schemas.openxmlformats.org/drawingml/2006/table"
    private val diagramNs = "http://schemas.openxmlformats.org/drawingml/2006/diagram"
    private val drawingNs = "http://schemas.microsoft.com/office/drawing/2008/diagram"
    private val frameXml = """<a:xfrm><a:off x="100" y="200"/><a:ext cx="300" cy="400"/></a:xfrm>"""
    private val imageRel = """<Relationship Id="rIdPic" Type="${TestFiles.REL}/image" Target="../media/pic.png"/>"""

    private val redBackground =
        """<p:bg><p:bgPr><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>"""
    private val greenBackground =
        """<p:bg><p:bgPr><a:solidFill><a:srgbClr val="00FF00"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>"""
    private val blueBackground =
        """<p:bg><p:bgPr><a:solidFill><a:srgbClr val="0000FF"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>"""

    private val smartRels =
        """<Relationship Id="rIdDm" Type="${TestFiles.REL}/diagramData" Target="../diagrams/data1.xml"/>""" +
            """<Relationship Id="rIdDraw" Type="http://schemas.microsoft.com/office/2007/relationships/diagramDrawing" Target="../diagrams/drawing1.xml"/>"""
    private val smartIds =
        """<dgm:relIds xmlns:dgm="$diagramNs" r:dm="rIdDm" r:lo="rIdLo" r:qs="rIdQs" r:cs="rIdCs"/>"""
    private val smartData =
        """<dgm:dataModel xmlns:dgm="$diagramNs" xmlns:a="${TestFiles.NS_A}"><dgm:ptLst/><dgm:extLst>""" +
            """<a:ext uri="http://schemas.microsoft.com/office/drawing/2008/diagram"><dsp:dataModelExt xmlns:dsp="$drawingNs" relId="rIdDraw" minVer="$diagramNs"/></a:ext>""" +
            """</dgm:extLst></dgm:dataModel>"""
    private val smartNode =
        """<dsp:sp modelId="{1}"><dsp:nvSpPr><dsp:cNvPr id="0" name="Node 1"/><dsp:cNvSpPr/></dsp:nvSpPr><dsp:spPr>""" +
            """<a:xfrm><a:off x="0" y="0"/><a:ext cx="1000000" cy="500000"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom>""" +
            """<a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></dsp:spPr></dsp:sp>"""

    // ---------------------------------------------------------------- helpers

    private fun withHidden(shape: String, value: String): String =
        shape.replaceFirst("<p:cNvPr ", "<p:cNvPr hidden=\"$value\" ")

    private fun connector(name: String, hidden: Boolean = false): String {
        val hide = if (hidden) " hidden=\"1\"" else ""
        return """<p:cxnSp><p:nvCxnSpPr><p:cNvPr id="4" name="$name"$hide/><p:cNvCxnSpPr/><p:nvPr/></p:nvCxnSpPr>""" +
            """<p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="100" cy="100"/></a:xfrm><a:prstGeom prst="line"><a:avLst/></a:prstGeom></p:spPr></p:cxnSp>"""
    }

    private fun picture(
        name: String,
        embed: String,
        inner: String = "",
        hidden: Boolean = false,
        ph: String = "",
        frame: String = frameXml,
    ): String {
        val hide = if (hidden) " hidden=\"1\"" else ""
        return """<p:pic><p:nvPicPr><p:cNvPr id="5" name="$name"$hide/><p:cNvPicPr/><p:nvPr>$ph</p:nvPr></p:nvPicPr>""" +
            """<p:blipFill><a:blip r:embed="$embed">$inner</a:blip><a:stretch><a:fillRect/></a:stretch></p:blipFill>""" +
            """<p:spPr>$frame<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>"""
    }

    private fun frame(
        name: String,
        data: String,
        uri: String,
        x: Long = 1000,
        y: Long = 2000,
        w: Long = 3000000,
        h: Long = 2000000,
    ): String =
        """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="6" name="$name"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>""" +
            """<p:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></p:xfrm>""" +
            """<a:graphic><a:graphicData uri="$uri">$data</a:graphicData></a:graphic></p:graphicFrame>"""

    private fun table(widths: List<Long>, rows: String, props: String = "<a:tblPr/>"): String {
        val grid = widths.joinToString("") { """<a:gridCol w="$it"/>""" }
        return frame("Table", "<a:tbl>$props<a:tblGrid>$grid</a:tblGrid>$rows</a:tbl>", tableUri)
    }

    private fun row(height: Long, vararg cells: String): String {
        val joined = cells.joinToString("")
        return """<a:tr h="$height">$joined</a:tr>"""
    }

    private fun cell(text: String?, attrs: String = "", props: String = ""): String {
        val body = if (text == null) "" else "<a:txBody><a:bodyPr/><a:lstStyle/>${TestFiles.para(text)}</a:txBody>"
        return "<a:tc$attrs>$body$props</a:tc>"
    }

    private fun tableOf(slide: Slide): TableShape = slide.shapes.single() as TableShape

    private fun frameOf(shape: SlideShape, x: Double, y: Double, w: Double, h: Double) {
        assertEquals("x of ${shape.name}", x, shape.xf.x, 0.01)
        assertEquals("y of ${shape.name}", y, shape.xf.y, 0.01)
        assertEquals("width of ${shape.name}", w, shape.xf.w, 0.01)
        assertEquals("height of ${shape.name}", h, shape.xf.h, 0.01)
    }

    /** A slide that has a layout (and a master) with the given shapes. [rels] are further relationships of the slide. */
    private fun withLayout(
        master: String,
        layout: String,
        slide: String,
        layoutAttrs: String = "",
        masterExtra: String = "",
        rels: String = "",
        editSlide: (String) -> String = { it },
    ): Slide {
        val parts = TestFiles.layoutParts(layout, layoutAttrs) +
            ("ppt/slideMasters/slideMaster1.xml" to TestFiles.masterXml(master, masterExtra).toByteArray())
        val file = TestFiles.deck(
            listOf(editSlide(TestFiles.slideXml(slide))),
            extraParts = parts,
            slideRels = mapOf(1 to (TestFiles.LAYOUT_REL + rels)),
        )
        return TestFiles.reader(file).slide(0)
    }

    private fun pageOf(cx: String, cy: String): Pair<Double, Double> {
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml("")), size = """<p:sldSz cx="$cx" cy="$cy"/>"""))
        return reader.width to reader.height
    }

    private fun background(bg: String, rels: String? = null, extraParts: Map<String, ByteArray> = emptyMap()): Fill? {
        val xml = TestFiles.slideXml("").replace("<p:cSld>", "<p:cSld>$bg")
        val slideRels: Map<Int, String> = if (rels == null) emptyMap() else mapOf(1 to rels)
        return TestFiles.reader(TestFiles.deck(listOf(xml), extraParts = extraParts, slideRels = slideRels)).slide(0).background
    }

    /** A shape of 1000 by 1000 whose shape properties end with [extra]. */
    private fun styled(extra: String): AutoShape = TestFiles.auto(TestFiles.oneSlide(TestFiles.box("S", 0, 0, 1000, 1000, extra = extra)), "S")

    /** Groups inside groups, [levels] deep, each holding one shape called "Level k" next to the group that follows. */
    private fun nested(levels: Int): String {
        var inner = ""
        for (k in levels - 1 downTo 0) {
            inner = TestFiles.group("Group $k", TestFiles.box("Level $k", 0, 0, 10, 10) + inner, 0, 0, 100, 100)
        }
        return inner
    }

    // ---------------------------------------------------------------- opening a file

    @Test
    fun aPresentationWithoutSlidesIsRefused() {
        val file = TestFiles.deck(emptyList())
        val e = assertThrows(PptxException::class.java) { TestFiles.reader(file) }
        assertEquals("This presentation has no slides.", e.message)
    }

    @Test
    fun aPresentationWhoseSlidesAreAllMissingHasNoSlides() {
        val file = TestFiles.deck(listOf(TestFiles.slideXml("")), omitParts = setOf("ppt/slides/slide1.xml"))
        val e = assertThrows(PptxException::class.java) { TestFiles.reader(file) }
        assertEquals("This presentation has no slides.", e.message)
    }

    @Test
    fun otherOfficeFilesAreNotPresentations() {
        val word = TestFiles.zip(
            mapOf(
                "_rels/.rels" to (
                    """<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                        """<Relationship Id="rId1" Type="${TestFiles.REL}/officeDocument" Target="word/document.xml"/></Relationships>"""
                    ).toByteArray(),
                "word/document.xml" to
                    """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body/></w:document>""".toByteArray(),
            ),
        )
        assertEquals("This isn't a PowerPoint presentation.", assertThrows(PptxException::class.java) { TestFiles.reader(word) }.message)

        val nothing = TestFiles.zip(mapOf("readme.txt" to "hello".toByteArray()))
        assertEquals("This isn't a PowerPoint presentation.", assertThrows(PptxException::class.java) { TestFiles.reader(nothing) }.message)
    }

    @Test
    fun aPresentationPartThatIsNotXmlIsReportedAsDamaged() {
        val file = TestFiles.deck(
            listOf(TestFiles.slideXml("")),
            extraParts = mapOf("ppt/presentation.xml" to "not xml at all".toByteArray()),
        )
        val e = assertThrows(PptxException::class.java) { TestFiles.reader(file) }
        assertEquals("This presentation is damaged.", e.message)
    }

    @Test
    fun aDamagedSlideFailsWithAnInputOutputError() {
        val reader = TestFiles.reader(TestFiles.deck(listOf("this is not xml")))
        assertThrows(IOException::class.java) { reader.slide(0) }
        assertNull(reader.title(0))
    }

    @Test
    fun slidesWhosePartIsMissingAreLeftOut() {
        val file = TestFiles.deck(
            listOf(
                TestFiles.slideXml(TestFiles.box("Lost", 0, 0, 100, 100)),
                TestFiles.slideXml(TestFiles.box("Kept", 0, 0, 100, 100)),
            ),
            omitParts = setOf("ppt/slides/slide1.xml"),
        )
        val reader = TestFiles.reader(file)
        assertEquals(1, reader.slideCount)
        assertEquals(listOf("Kept"), TestFiles.names(reader.slide(0)))
    }

    // ---------------------------------------------------------------- slide size

    @Test
    fun theSlideSizeComesFromThePresentation() {
        assertEquals(12192000.0 to 6858000.0, pageOf("12192000", "6858000"))
        // The smallest size that is accepted.
        assertEquals(12700.0 to 12700.0, pageOf("12700", "12700"))
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(""))))
        assertEquals(9144000.0, reader.slide(0).width, 0.001)
        assertEquals(5143500.0, reader.slide(0).height, 0.001)
    }

    @Test
    fun anImpossibleSlideSizeFallsBackToTheStandardSize() {
        val standard = 9144000.0 to 6858000.0
        val impossible = listOf(
            "0" to "0",
            "-5" to "5143500",
            "700000000" to "5143500",
            "1e999" to "1e999",
            "" to "",
            "12699" to "5143500",
        )
        for ((cx, cy) in impossible) assertEquals("cx=$cx cy=$cy", standard, pageOf(cx, cy))
        // A width that is not a number is replaced on its own; the height stays.
        assertEquals(9144000.0 to 5143500.0, pageOf("nonsense", "5143500"))
    }

    @Test
    fun aPresentationWithoutASlideSizeUsesTheStandardSize() {
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml("")), size = ""))
        assertEquals(9144000.0, reader.width, 0.001)
        assertEquals(6858000.0, reader.height, 0.001)
    }

    // ---------------------------------------------------------------- which shapes are kept

    @Test
    fun hiddenShapesAreLeftOut() {
        val slide = TestFiles.oneSlide(
            TestFiles.box("Shown", 0, 0, 100, 100) +
                withHidden(TestFiles.box("Hidden one", 0, 0, 100, 100), "1") +
                withHidden(TestFiles.box("Hidden true", 0, 0, 100, 100), "true") +
                withHidden(TestFiles.box("Not hidden", 0, 0, 100, 100), "0"),
        )
        assertEquals(listOf("Shown", "Not hidden"), TestFiles.names(slide))
    }

    @Test
    fun connectorsAreShapesAndHiddenOnesAreLeftOut() {
        val slide = TestFiles.oneSlide(connector("Wire") + connector("Hidden wire", hidden = true))
        assertEquals(listOf("Wire"), TestFiles.names(slide))
        assertNull(TestFiles.auto(slide, "Wire").text)
        assertEquals("line", TestFiles.auto(slide, "Wire").geometry.preset)
    }

    @Test
    fun shapesWithoutAnyPositionAreLeftOut() {
        val noFrame = """<p:sp><p:nvSpPr><p:cNvPr id="2" name="No frame"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr/></p:sp>"""
        val halfFrame = """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Half frame"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="1" y="1"/></a:xfrm></p:spPr></p:sp>"""
        val slide = TestFiles.oneSlide(
            noFrame + halfFrame +
                TestFiles.unplaced("Placeholder without layout", "<p:ph type=\"body\"/>", TestFiles.para("Text")) +
                TestFiles.box("Placed", 0, 0, 100, 100),
        )
        assertEquals(listOf("Placed"), TestFiles.names(slide))
    }

    @Test
    fun theTitleListIsReadEvenForATitleWithoutPosition() {
        val shape = TestFiles.unplaced("Title", "<p:ph type=\"title\"/>", TestFiles.para("Only text"))
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(shape))))
        assertEquals("Only text", reader.title(0))
        assertTrue(TestFiles.names(reader.slide(0)).isEmpty())
    }

    @Test
    fun aTitleReadsAsOneLineAndEmptyTitlesAreSkipped() {
        val empty = TestFiles.textShape("Empty title", TestFiles.para(""), ph = "<p:ph type=\"ctrTitle\"/>")
        val real = TestFiles.textShape(
            "Real title",
            "<a:p><a:r><a:t>Line one</a:t></a:r><a:br/><a:r><a:t>line two</a:t></a:r></a:p>" + TestFiles.para("Second paragraph"),
            ph = "<p:ph type=\"title\"/>",
        )
        val later = TestFiles.textShape("Later title", TestFiles.para("Not this one"), ph = "<p:ph type=\"title\"/>")
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(empty + real + later))))
        assertEquals("Line one line two Second paragraph", reader.title(0))
        val slide = reader.slide(0)
        assertEquals("Line one line two Second paragraph", slide.title)
        assertTrue(TestFiles.auto(slide, "Real title").isTitle)
        assertTrue(TestFiles.auto(slide, "Later title").isTitle)
    }

    @Test
    fun aSlideWithoutATitleHasNone() {
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(TestFiles.box("Text", 0, 0, 100, 100, "Hello")))))
        assertNull(reader.title(0))
        assertNull(reader.slide(0).title)
    }

    // ---------------------------------------------------------------- master and layout

    private val masterShapes =
        TestFiles.box("Master logo", 0, 0, 100, 100) +
            TestFiles.textShape("Master title", TestFiles.para("Click to edit"), ph = "<p:ph type=\"title\"/>")
    private val layoutShapes =
        TestFiles.box("Layout stripe", 0, 0, 100, 100) +
            TestFiles.textShape("Layout body", TestFiles.para("Text"), ph = "<p:ph type=\"body\" idx=\"1\"/>")

    @Test
    fun masterAndLayoutShapesComeBeforeTheSlidesOwnShapes() {
        val slide = withLayout(masterShapes, layoutShapes, TestFiles.box("Slide box", 0, 0, 100, 100))
        // The placeholders of the master and the layout only say where a slide's placeholders go; they are not drawn.
        assertEquals(listOf("Master logo", "Layout stripe", "Slide box"), TestFiles.names(slide))
    }

    @Test
    fun aSlideCanHideTheShapesOfItsMasterAndLayout() {
        val slide = withLayout(
            masterShapes, layoutShapes, TestFiles.box("Slide box", 0, 0, 100, 100),
            editSlide = { it.replaceFirst("<p:sld ", "<p:sld showMasterSp=\"0\" ") },
        )
        assertEquals(listOf("Slide box"), TestFiles.names(slide))
    }

    @Test
    fun aLayoutCanHideTheShapesOfItsMaster() {
        val slide = withLayout(
            masterShapes, layoutShapes, TestFiles.box("Slide box", 0, 0, 100, 100),
            layoutAttrs = " showMasterSp=\"0\"",
        )
        assertEquals(listOf("Layout stripe", "Slide box"), TestFiles.names(slide))
    }

    private val layoutPlaceholder =
        """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Layout body"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr><p:spPr>""" +
            """<a:xfrm><a:off x="100" y="200"/><a:ext cx="3000000" cy="1000000"/></a:xfrm><a:prstGeom prst="ellipse"><a:avLst/></a:prstGeom>""" +
            """<a:solidFill><a:srgbClr val="00FF00"/></a:solidFill><a:ln w="12700"><a:solidFill><a:srgbClr val="0000FF"/></a:solidFill></a:ln></p:spPr></p:sp>"""

    @Test
    fun aPlaceholderTakesItsPlaceShapeFillAndLineFromTheLayout() {
        val own = """<p:sp><p:nvSpPr><p:cNvPr id="3" name="Own look"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr>""" +
            """<p:spPr><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill><a:ln><a:noFill/></a:ln></p:spPr></p:sp>"""
        val slide = withLayout(
            "", layoutPlaceholder,
            TestFiles.unplaced("Body", "<p:ph type=\"body\" idx=\"1\"/>", TestFiles.para("Hello")) + own,
        )
        assertEquals(listOf("Body", "Own look"), TestFiles.names(slide))

        val body = TestFiles.auto(slide, "Body")
        frameOf(body, 100.0, 200.0, 3000000.0, 1000000.0)
        assertEquals("ellipse", body.geometry.preset)
        assertEquals(0xFF00FF00.toInt(), TestFiles.solid(body.fill))
        assertEquals(12700.0, body.line!!.width, 0.001)
        assertEquals(0xFF0000FF.toInt(), body.line!!.color)

        // What the slide says itself wins: its own fill, and "no line".
        val mine = TestFiles.auto(slide, "Own look")
        frameOf(mine, 100.0, 200.0, 3000000.0, 1000000.0)
        assertEquals(0xFFFF0000.toInt(), TestFiles.solid(mine.fill))
        assertNull(mine.line)
    }

    @Test
    fun aPlaceholderWithoutALayoutUsesTheMaster() {
        val masterBody = """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Master body"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr><p:spPr>""" +
            """<a:xfrm><a:off x="1000" y="2000"/><a:ext cx="3000" cy="4000"/></a:xfrm></p:spPr>""" +
            """<p:txBody><a:bodyPr anchor="b"/><a:lstStyle/><a:p><a:endParaRPr/></a:p></p:txBody></p:sp>"""
        val file = TestFiles.deck(
            listOf(TestFiles.slideXml(TestFiles.unplaced("Body", "<p:ph type=\"body\"/>", TestFiles.para("Hello")))),
            extraParts = mapOf("ppt/slideMasters/slideMaster1.xml" to TestFiles.masterXml(masterBody).toByteArray()),
        )
        val body = TestFiles.auto(TestFiles.reader(file).slide(0), "Body")
        frameOf(body, 1000.0, 2000.0, 3000.0, 4000.0)
        assertEquals("rect", body.geometry.preset)
        assertEquals(2, body.text!!.body.anchor)
    }

    @Test
    fun theLayoutsTextStyleBeatsTheMastersBodyStyle() {
        val layoutBody = """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Layout body"/><p:cNvSpPr/><p:nvPr><p:ph type="body" idx="1"/></p:nvPr></p:nvSpPr><p:spPr>""" +
            """<a:xfrm><a:off x="0" y="0"/><a:ext cx="3000000" cy="1000000"/></a:xfrm></p:spPr>""" +
            """<p:txBody><a:bodyPr/><a:lstStyle><a:lvl1pPr algn="r"><a:defRPr sz="2200"/></a:lvl1pPr></a:lstStyle><a:p><a:endParaRPr/></a:p></p:txBody></p:sp>"""
        val masterStyles = """<p:txStyles><p:bodyStyle><a:lvl1pPr marL="342900"><a:defRPr sz="2000"/></a:lvl1pPr></p:bodyStyle></p:txStyles>"""
        val slide = withLayout(
            "", layoutBody,
            TestFiles.unplaced("Body", "<p:ph type=\"body\" idx=\"1\"/>", TestFiles.para("Hello")),
            masterExtra = masterStyles,
        )
        val paragraph = TestFiles.body(slide, "Body").paragraphs.single()
        assertEquals(2, paragraph.style.align)
        assertEquals(22f, paragraph.runs.single().style.size, 0.001f)
        // Settings the layout does not make come from the master.
        assertEquals(27f, paragraph.style.marginLeft, 0.001f)
    }

    // ---------------------------------------------------------------- backgrounds

    @Test
    fun aSlideCanHaveASolidBackground() {
        assertEquals(0xFFFF0000.toInt(), TestFiles.solid(background(redBackground)))
    }

    @Test
    fun aSlideCanHaveAGradientBackground() {
        val bg = """<p:bg><p:bgPr><a:gradFill><a:gsLst><a:gs pos="0"><a:srgbClr val="000000"/></a:gs><a:gs pos="100000"><a:srgbClr val="FFFFFF"/></a:gs></a:gsLst>""" +
            """<a:lin ang="5400000" scaled="0"/></a:gradFill><a:effectLst/></p:bgPr></p:bg>"""
        val fill = background(bg) as GradientFill
        assertFalse(fill.radial)
        assertEquals(90f, fill.angle, 0.001f)
        assertEquals(2, fill.stops.size)
        assertEquals(0f, fill.stops[0].pos, 0.001f)
        assertEquals(0xFF000000.toInt(), fill.stops[0].color)
        assertEquals(1f, fill.stops[1].pos, 0.001f)
        assertEquals(0xFFFFFFFF.toInt(), fill.stops[1].color)
    }

    @Test
    fun aSlideWithoutABackgroundHasNone() {
        assertNull(TestFiles.oneSlide("").background)
    }

    @Test
    fun theMasterBackgroundShowsWhenTheSlideHasNone() {
        val master = TestFiles.masterXml("").replace("<p:cSld>", "<p:cSld>$blueBackground").toByteArray()
        val parts = mapOf("ppt/slideMasters/slideMaster1.xml" to master)
        assertEquals(0xFF0000FF.toInt(), TestFiles.solid(background("", extraParts = parts)))
        // The slide's own background wins.
        assertEquals(0xFFFF0000.toInt(), TestFiles.solid(background(redBackground, extraParts = parts)))
    }

    @Test
    fun theLayoutBackgroundComesBetweenTheSlideAndTheMaster() {
        val layout = TestFiles.layoutParts("").toMutableMap()
        layout["ppt/slideLayouts/slideLayout1.xml"] =
            String(layout.getValue("ppt/slideLayouts/slideLayout1.xml")).replace("<p:cSld>", "<p:cSld>$greenBackground").toByteArray()
        val master = TestFiles.masterXml("").replace("<p:cSld>", "<p:cSld>$blueBackground").toByteArray()
        val parts = layout + ("ppt/slideMasters/slideMaster1.xml" to master)

        fun backgroundOfSlide(slide: String): Fill? =
            TestFiles.reader(TestFiles.deck(listOf(slide), extraParts = parts, slideRels = mapOf(1 to TestFiles.LAYOUT_REL))).slide(0).background

        assertEquals(0xFF00FF00.toInt(), TestFiles.solid(backgroundOfSlide(TestFiles.slideXml(""))))
        assertEquals(0xFFFF0000.toInt(), TestFiles.solid(backgroundOfSlide(TestFiles.slideXml("").replace("<p:cSld>", "<p:cSld>$redBackground"))))
    }

    @Test
    fun aBackgroundCanBeAThemeColourReference() {
        // There is no theme in this file, so the reference falls back to its colour: the second light colour of the standard theme.
        val bg = """<p:bg><p:bgRef idx="1001"><a:schemeClr val="bg2"/></p:bgRef></p:bg>"""
        assertEquals(0xFFE7E6E6.toInt(), TestFiles.solid(background(bg)))
    }

    @Test
    fun aBackgroundCanBeAPicture() {
        val bg = """<p:bg><p:bgPr><a:blipFill><a:blip r:embed="rIdBg"/><a:stretch><a:fillRect/></a:stretch></a:blipFill><a:effectLst/></p:bgPr></p:bg>"""
        val rel = """<Relationship Id="rIdBg" Type="${TestFiles.REL}/image" Target="../media/bg.png"/>"""
        val fill = background(bg, rels = rel) as PictureFill
        assertEquals("ppt/media/bg.png", fill.part)
        assertEquals(1f, fill.alpha, 0.001f)
        assertFalse(fill.tile)
        assertNull(fill.crop)
    }

    @Test
    fun aBackgroundPictureThatIsNotInTheFileIsIgnored() {
        val missing = """<p:bg><p:bgPr><a:blipFill><a:blip r:embed="rIdNone"/></a:blipFill></p:bgPr></p:bg>"""
        assertNull(background(missing))
        val web = """<p:bg><p:bgPr><a:blipFill><a:blip r:embed="rIdWeb"/></a:blipFill></p:bgPr></p:bg>"""
        val external = """<Relationship Id="rIdWeb" Type="${TestFiles.REL}/image" Target="https://example.com/a.png" TargetMode="External"/>"""
        assertNull(background(web, rels = external))
    }

    // ---------------------------------------------------------------- pictures

    @Test
    fun aPictureKeepsItsPartTransparencyAndGrayscale() {
        val slide = TestFiles.oneSlide(
            picture("Photo", "rIdPic", inner = "<a:alphaModFix amt=\"50000\"/><a:grayscl/>"),
            rels = imageRel,
        )
        val photo = TestFiles.shape(slide, "Photo") as PictureShape
        assertEquals("ppt/media/pic.png", photo.part)
        assertEquals(0.5f, photo.alpha, 0.001f)
        assertTrue(photo.grayscale)
        frameOf(photo, 100.0, 200.0, 300.0, 400.0)
        assertTrue(slide.unsupported.isEmpty())
    }

    @Test
    fun aPictureThatIsNotInTheFileBecomesALabelledBox() {
        val web = """<Relationship Id="rIdWeb" Type="${TestFiles.REL}/image" Target="https://example.com/a.png" TargetMode="External"/>"""
        val slide = TestFiles.oneSlide(picture("Gone", "rIdNone") + picture("Linked", "rIdWeb"), rels = web)
        for (name in listOf("Gone", "Linked")) {
            val box = TestFiles.shape(slide, name) as PlaceholderShape
            assertEquals("Picture is not in the file", box.label)
            frameOf(box, 100.0, 200.0, 300.0, 400.0)
        }
        assertEquals(setOf("linked pictures"), slide.unsupported)
    }

    @Test
    fun aHiddenPictureIsLeftOut() {
        val slide = TestFiles.oneSlide(picture("Shown", "rIdPic") + picture("Hidden", "rIdPic", hidden = true), rels = imageRel)
        assertEquals(listOf("Shown"), TestFiles.names(slide))
    }

    @Test
    fun aPicturePlaceholderTakesItsPlaceFromTheLayout() {
        val layoutPicture = TestFiles.textShape(
            "Layout picture", TestFiles.para("Picture"), ph = "<p:ph type=\"pic\" idx=\"1\"/>", x = 500, y = 600, w = 700, h = 800,
        )
        val slide = withLayout(
            "", layoutPicture, picture("Placed by layout", "rIdPic", ph = "<p:ph type=\"pic\" idx=\"1\"/>", frame = ""),
            rels = imageRel,
        )
        val photo = TestFiles.shape(slide, "Placed by layout") as PictureShape
        frameOf(photo, 500.0, 600.0, 700.0, 800.0)
        assertEquals("ppt/media/pic.png", photo.part)
    }

    // ---------------------------------------------------------------- frames: charts, SmartArt, objects

    @Test
    fun aChartBecomesALabelledBox() {
        val slide = TestFiles.oneSlide(frame("Sales chart", """<c:chart xmlns:c="$chartUri" r:id="rIdChart"/>""", chartUri))
        val chart = TestFiles.shape(slide, "Sales chart") as PlaceholderShape
        assertEquals("Chart", chart.label)
        frameOf(chart, 1000.0, 2000.0, 3000000.0, 2000000.0)
        assertEquals(setOf("charts"), slide.unsupported)
    }

    @Test
    fun contentThatIsNotKnownBecomesALabelledBox() {
        val slide = TestFiles.oneSlide(frame("Mystery", "<x:thing xmlns:x=\"urn:test\"/>", "urn:test"))
        assertEquals("Content that can't be shown", (TestFiles.shape(slide, "Mystery") as PlaceholderShape).label)
        assertEquals(setOf("other content"), slide.unsupported)
    }

    @Test
    fun anEmbeddedObjectShowsItsPicture() {
        val ole = """<p:oleObj name="Worksheet" r:id="rIdOle"><p:embed/><p:pic><p:nvPicPr><p:cNvPr id="0" name=""/><p:cNvPicPr/><p:nvPr/></p:nvPicPr>""" +
            """<p:blipFill><a:blip r:embed="rIdPic"/><a:stretch><a:fillRect/></a:stretch></p:blipFill>""" +
            """<p:spPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="10" cy="10"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic></p:oleObj>"""
        val slide = TestFiles.oneSlide(frame("Object", ole, "http://schemas.openxmlformats.org/presentationml/2006/ole"), rels = imageRel)
        val picture = TestFiles.shape(slide, "Object") as PictureShape
        assertEquals("ppt/media/pic.png", picture.part)
        // The picture is drawn where the frame is, not where the picture inside says.
        frameOf(picture, 1000.0, 2000.0, 3000000.0, 2000000.0)
    }

    @Test
    fun framesWithoutContentOrPositionAreLeftOut() {
        val noGraphic = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="6" name="No graphic"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>""" +
            """<p:xfrm><a:off x="0" y="0"/><a:ext cx="10" cy="10"/></p:xfrm></p:graphicFrame>"""
        val noPosition = """<p:graphicFrame><p:nvGraphicFramePr><p:cNvPr id="6" name="No position"/><p:cNvGraphicFramePr/><p:nvPr/></p:nvGraphicFramePr>""" +
            """<a:graphic><a:graphicData uri="$chartUri"><c:chart xmlns:c="$chartUri" r:id="rIdChart"/></a:graphicData></a:graphic></p:graphicFrame>"""
        val slide = TestFiles.oneSlide(noGraphic + noPosition)
        assertTrue(slide.shapes.isEmpty())
        assertTrue(slide.unsupported.isEmpty())
    }

    @Test
    fun smartArtIsDrawnFromItsSavedDrawing() {
        val parts = mapOf(
            "ppt/diagrams/data1.xml" to smartData.toByteArray(),
            "ppt/diagrams/drawing1.xml" to diagramDrawing(smartNode).toByteArray(),
        )
        val slide = TestFiles.oneSlide(frame("Diagram", smartIds, diagramNs), extraParts = parts, rels = smartRels)
        assertEquals(listOf("Node 1"), TestFiles.names(slide))
        // The drawing starts at the corner of the frame and keeps its own size.
        val node = TestFiles.auto(slide, "Node 1")
        frameOf(node, 1000.0, 2000.0, 1000000.0, 500000.0)
        assertEquals(0xFFFF0000.toInt(), TestFiles.solid(node.fill))
        assertTrue(slide.unsupported.isEmpty())
    }

    private fun diagramDrawing(shapes: String): String =
        """<dsp:drawing xmlns:dsp="$drawingNs" xmlns:a="${TestFiles.NS_A}"><dsp:spTree><dsp:nvGrpSpPr><dsp:cNvPr id="0" name=""/><dsp:cNvGrpSpPr/></dsp:nvGrpSpPr>""" +
            """<dsp:grpSpPr/>$shapes</dsp:spTree></dsp:drawing>"""

    @Test
    fun smartArtWithoutAUsableDrawingBecomesALabelledBox() {
        // No relationships at all.
        var slide = TestFiles.oneSlide(frame("Diagram", smartIds, diagramNs))
        assertEquals("SmartArt graphic", (TestFiles.shape(slide, "Diagram") as PlaceholderShape).label)
        assertEquals(setOf("SmartArt"), slide.unsupported)

        // The data is not XML.
        slide = TestFiles.oneSlide(
            frame("Diagram", smartIds, diagramNs),
            extraParts = mapOf("ppt/diagrams/data1.xml" to "<<not xml".toByteArray()), rels = smartRels,
        )
        assertEquals("SmartArt graphic", (TestFiles.shape(slide, "Diagram") as PlaceholderShape).label)

        // The drawing is missing.
        slide = TestFiles.oneSlide(
            frame("Diagram", smartIds, diagramNs),
            extraParts = mapOf("ppt/diagrams/data1.xml" to smartData.toByteArray()), rels = smartRels,
        )
        assertEquals("SmartArt graphic", (TestFiles.shape(slide, "Diagram") as PlaceholderShape).label)

        // The drawing holds no shapes.
        slide = TestFiles.oneSlide(
            frame("Diagram", smartIds, diagramNs),
            extraParts = mapOf("ppt/diagrams/data1.xml" to smartData.toByteArray(), "ppt/diagrams/drawing1.xml" to diagramDrawing("").toByteArray()),
            rels = smartRels,
        )
        assertEquals("SmartArt graphic", (TestFiles.shape(slide, "Diagram") as PlaceholderShape).label)
        assertEquals(setOf("SmartArt"), slide.unsupported)
    }

    @Test
    fun alternateContentUsesTheOlderFormWhenThereIsOne() {
        val mc = "xmlns:mc=\"http://schemas.openxmlformats.org/markup-compatibility/2006\""
        val both = "<mc:AlternateContent $mc><mc:Choice Requires=\"p14\">${TestFiles.box("New form", 0, 0, 100, 100)}</mc:Choice>" +
            "<mc:Fallback>${TestFiles.box("Old form", 0, 0, 100, 100)}</mc:Fallback></mc:AlternateContent>"
        assertEquals(listOf("Old form"), TestFiles.names(TestFiles.oneSlide(both)))

        val choiceOnly = "<mc:AlternateContent $mc><mc:Choice Requires=\"p14\">${TestFiles.box("Only form", 0, 0, 100, 100)}</mc:Choice></mc:AlternateContent>"
        assertEquals(listOf("Only form"), TestFiles.names(TestFiles.oneSlide(choiceOnly)))
    }

    @Test
    fun handwritingIsReportedAsNotShown() {
        val slide = TestFiles.oneSlide("""<p:contentPart r:id="rId7"/>""" + TestFiles.box("Text", 0, 0, 100, 100))
        assertEquals(listOf("Text"), TestFiles.names(slide))
        assertEquals(setOf("handwriting"), slide.unsupported)
    }

    // ---------------------------------------------------------------- tables

    @Test
    fun aTableHasItsColumnsRowsAndCells() {
        val slide = TestFiles.oneSlide(
            table(
                listOf(1000000, 2000000, 3000000),
                row(400000, cell("A"), cell("B"), cell("C")) +
                    row(500000, cell("D"), cell("E")) +
                    row(600000, cell("F"), cell("G"), cell("H"), cell("I")),
            ),
        )
        val t = tableOf(slide)
        assertEquals("Table", t.name)
        frameOf(t, 1000.0, 2000.0, 3000000.0, 2000000.0)
        assertEquals(listOf(1000000.0, 2000000.0, 3000000.0), t.columns)
        assertEquals(listOf(400000.0, 500000.0, 600000.0), t.rows.map { it.height })
        assertEquals(listOf("A", "B", "C"), t.rows[0].cells.map { TestFiles.lines(it.text!!).single() })
        // A short row is made up to the full width with empty cells; cells beyond the grid are ignored.
        assertEquals(3, t.rows[1].cells.size)
        assertNull(t.rows[1].cells[2].text)
        assertFalse(t.rows[1].cells[2].merged)
        assertEquals(1, t.rows[1].cells[2].gridSpan)
        assertEquals(listOf("F", "G", "H"), t.rows[2].cells.map { TestFiles.lines(it.text!!).single() })
    }

    @Test
    fun aTableWithoutGridOrRowsIsLeftOut() {
        val noGrid = frame("No grid", "<a:tbl><a:tblPr/><a:tblGrid/>${row(100, cell("A"))}</a:tbl>", tableUri)
        val noRows = frame("No rows", "<a:tbl><a:tblPr/><a:tblGrid><a:gridCol w=\"100\"/></a:tblGrid></a:tbl>", tableUri)
        val slide = TestFiles.oneSlide(noGrid + noRows)
        assertTrue(slide.shapes.isEmpty())
        assertTrue(slide.unsupported.isEmpty())
    }

    @Test
    fun aTableWithTooManyCellsIsLeftOut() {
        val rows = (1..100).joinToString("") { row(100) }
        val allowed = TestFiles.oneSlide(table(List(200) { 100L }, rows))
        val t = tableOf(allowed)
        assertEquals(200, t.columns.size)
        assertEquals(100, t.rows.size)
        assertEquals(200, t.rows[99].cells.size)

        val tooMany = TestFiles.oneSlide(table(List(201) { 100L }, rows))
        assertTrue(tooMany.shapes.isEmpty())
    }

    @Test
    fun cellsCanSpanColumnsAndRows() {
        val slide = TestFiles.oneSlide(
            table(
                listOf(100, 100, 100),
                row(100, cell("Wide", " gridSpan=\"2\""), cell(null, " hMerge=\"1\""), cell("Tall", " rowSpan=\"2\"")) +
                    row(100, cell("x"), cell("y"), cell(null, " vMerge=\"1\"")),
            ),
        )
        val t = tableOf(slide)
        assertEquals(2, t.rows[0].cells[0].gridSpan)
        assertEquals(1, t.rows[0].cells[0].rowSpan)
        assertFalse(t.rows[0].cells[0].merged)
        assertTrue(t.rows[0].cells[1].merged)
        assertNull(t.rows[0].cells[1].text)
        assertEquals(2, t.rows[0].cells[2].rowSpan)
        assertTrue(t.rows[1].cells[2].merged)
        assertFalse(t.rows[1].cells[0].merged)
    }

    @Test
    fun spanNumbersAreKeptInRange() {
        val slide = TestFiles.oneSlide(
            table(
                listOf(100, 100, 100, 100),
                row(100, cell("a", " gridSpan=\"0\""), cell("b", " gridSpan=\"99999\""), cell("c", " rowSpan=\"-3\""), cell("d", " rowSpan=\"x\"")),
            ),
        )
        val cells = tableOf(slide).rows[0].cells
        assertEquals(listOf(1, 1000, 1, 1), cells.map { it.gridSpan })
        assertEquals(listOf(1, 1, 1, 1), cells.map { it.rowSpan })
    }

    @Test
    fun aCellKeepsItsMarginsAnchorFillAndBorders() {
        val props = """<a:tcPr marL="127000" marR="254000" marT="0" marB="63500" anchor="ctr">""" +
            """<a:lnL w="25400"><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill></a:lnL><a:lnR><a:noFill/></a:lnR>""" +
            """<a:solidFill><a:srgbClr val="00FF00"/></a:solidFill></a:tcPr>"""
        val slide = TestFiles.oneSlide(table(listOf(100), row(100, cell("Styled", props = props))))
        val c = tableOf(slide).rows[0].cells[0]
        assertEquals(10f, c.marginLeft, 0.001f)
        assertEquals(20f, c.marginRight, 0.001f)
        assertEquals(0f, c.marginTop, 0.001f)
        assertEquals(5f, c.marginBottom, 0.001f)
        assertEquals(1, c.anchor)
        assertEquals(0xFF00FF00.toInt(), TestFiles.solid(c.fill))
        assertEquals(25400.0, c.borders[0]!!.width, 0.001)
        assertEquals(0xFFFF0000.toInt(), c.borders[0]!!.color)
        assertNull(c.borders[1])
        assertNull(c.borders[2])
        assertNull(c.borders[3])
    }

    @Test
    fun aCellWithoutPropertiesUsesTheStandardMargins() {
        val c = tableOf(TestFiles.oneSlide(table(listOf(100), row(100, cell("Plain"))))).rows[0].cells[0]
        assertEquals(7.2f, c.marginLeft, 0.001f)
        assertEquals(7.2f, c.marginRight, 0.001f)
        assertEquals(3.6f, c.marginTop, 0.001f)
        assertEquals(3.6f, c.marginBottom, 0.001f)
        assertEquals(0, c.anchor)
        assertNull(c.fill)
    }

    @Test
    fun aBuiltInTableStyleColoursHeaderAndBands() {
        val accent = 0xFF4472C4.toInt()
        val props = """<a:tblPr firstRow="1" bandRow="1"><a:tableStyleId>{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}</a:tableStyleId></a:tblPr>"""
        val slide = TestFiles.oneSlide(
            table(
                listOf(100, 100),
                row(100, cell("Head"), cell("Head 2")) + row(100, cell("a"), cell("b")) + row(100, cell("c"), cell("d")),
                props,
            ),
        )
        val t = tableOf(slide)
        // The header: the accent colour, bold white text.
        val head = t.rows[0].cells[0]
        assertEquals(accent, TestFiles.solid(head.fill))
        val headRun = head.text!!.paragraphs.single().runs.single().style
        assertTrue(headRun.bold)
        assertEquals(0xFFFFFFFF.toInt(), headRun.color)
        // The first band is a stronger tint than the plain table, and both are lighter than the header.
        val band = t.rows[1].cells[0]
        val plain = t.rows[2].cells[0]
        assertTrue(ColorMath.distance(ColorMath.tint(accent, 0.4f), TestFiles.solid(band.fill)) <= 2)
        assertTrue(ColorMath.distance(ColorMath.tint(accent, 0.2f), TestFiles.solid(plain.fill)) <= 2)
        val bandRun = band.text!!.paragraphs.single().runs.single().style
        assertFalse(bandRun.bold)
        assertEquals(0xFF000000.toInt(), bandRun.color)
        // The outer and inner lines are white and thin.
        assertEquals(12700.0, band.borders[0]!!.width, 0.001)
        assertEquals(0xFFFFFFFF.toInt(), band.borders[0]!!.color)
    }

    @Test
    fun firstColumnAndLastRowFlagsUseTheirStyleParts() {
        val accent = 0xFF4472C4.toInt()
        val props = """<a:tblPr firstCol="1" lastRow="1"><a:tableStyleId>{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}</a:tableStyleId></a:tblPr>"""
        val slide = TestFiles.oneSlide(
            table(
                listOf(100, 100),
                row(100, cell("a"), cell("b")) + row(100, cell("c"), cell("d")) + row(100, cell("e"), cell("f")),
                props,
            ),
        )
        val t = tableOf(slide)
        assertEquals(accent, TestFiles.solid(t.rows[1].cells[0].fill))
        assertTrue(t.rows[1].cells[0].text!!.paragraphs.single().runs.single().style.bold)
        assertEquals(accent, TestFiles.solid(t.rows[2].cells[1].fill))
        assertEquals(accent, TestFiles.solid(t.rows[2].cells[0].fill))
        // No header row was asked for, so the top row is an ordinary row.
        assertFalse(t.rows[0].cells[1].text!!.paragraphs.single().runs.single().style.bold)
        assertTrue(ColorMath.distance(ColorMath.tint(accent, 0.2f), TestFiles.solid(t.rows[1].cells[1].fill)) <= 2)
    }

    @Test
    fun theTableGridStyleDrawsBlackLinesAroundEveryCell() {
        val props = """<a:tblPr><a:tableStyleId>{5940675A-B579-460E-94D1-54222C63F5DA}</a:tableStyleId></a:tblPr>"""
        val slide = TestFiles.oneSlide(
            table(listOf(100, 100), row(100, cell("a"), cell("b")) + row(100, cell("c"), cell("d")), props),
        )
        for (r in tableOf(slide).rows) {
            for (c in r.cells) {
                for (b in c.borders) {
                    assertEquals(12700.0, b!!.width, 0.001)
                    assertEquals(0xFF000000.toInt(), b.color)
                }
            }
        }
    }

    @Test
    fun aCellsOwnLineBeatsTheTableStyle() {
        val props = """<a:tblPr><a:tableStyleId>{5940675A-B579-460E-94D1-54222C63F5DA}</a:tableStyleId></a:tblPr>"""
        val noLeft = """<a:tcPr><a:lnL><a:noFill/></a:lnL></a:tcPr>"""
        val slide = TestFiles.oneSlide(table(listOf(100), row(100, cell("a", props = noLeft)), props))
        val borders = tableOf(slide).rows[0].cells[0].borders
        assertNull(borders[0])
        for (side in 1..3) assertEquals(12700.0, borders[side]!!.width, 0.001)
    }

    @Test
    fun anUnknownOrPlainTableStyleDrawsNothing() {
        for (id in listOf("{00000000-0000-0000-0000-000000000000}", "{2D5ABB26-0587-4C30-8999-92F81FD0307C}")) {
            val props = "<a:tblPr firstRow=\"1\"><a:tableStyleId>$id</a:tableStyleId></a:tblPr>"
            val slide = TestFiles.oneSlide(table(listOf(100), row(100, cell("a")) + row(100, cell("b")), props))
            for (r in tableOf(slide).rows) {
                val c = r.cells[0]
                assertNull(id, c.fill)
                assertTrue(id, c.borders.all { it == null })
                assertFalse(id, c.text!!.paragraphs.single().runs.single().style.bold)
            }
        }
    }

    // ---------------------------------------------------------------- groups

    @Test
    fun aGroupScalesItsChildren() {
        val group = TestFiles.group(
            "G", TestFiles.box("Child", 100, 50, 200, 100), 1000, 2000, 2000000, 1000000, chX = 0, chY = 0, chW = 1000, chH = 500,
        )
        val child = TestFiles.shape(TestFiles.oneSlide(group), "Child")
        frameOf(child, 201000.0, 102000.0, 400000.0, 200000.0)
    }

    @Test
    fun aMirroredGroupMirrorsItsChildren() {
        val group = TestFiles.group(
            "G", TestFiles.box("Child", 100, 50, 200, 100), 1000, 2000, 2000000, 1000000,
            chX = 0, chY = 0, chW = 1000, chH = 500, attrs = " flipH=\"1\"",
        )
        val child = TestFiles.shape(TestFiles.oneSlide(group), "Child")
        frameOf(child, 1401000.0, 102000.0, 400000.0, 200000.0)
        assertTrue(child.xf.flipH)
        assertFalse(child.xf.flipV)
        assertEquals(0.0, child.xf.rot, 0.001)
    }

    @Test
    fun aTurnedGroupTurnsItsChildren() {
        val group = TestFiles.group(
            "G", TestFiles.box("Child", 100, 50, 200, 100), 1000, 2000, 2000000, 1000000,
            chX = 0, chY = 0, chW = 1000, chH = 500, attrs = " rot=\"5400000\"",
        )
        val child = TestFiles.shape(TestFiles.oneSlide(group), "Child")
        frameOf(child, 1101000.0, -198000.0, 400000.0, 200000.0)
        assertEquals(90.0, child.xf.rot, 0.001)
    }

    @Test
    fun groupsInsideGroupsMultiplyTheirScales() {
        val inner = TestFiles.group("Inner", TestFiles.box("Deep", 1, 1, 2, 2), 10, 10, 20, 20, chX = 0, chY = 0, chW = 10, chH = 10)
        val outer = TestFiles.group("Outer", inner, 0, 0, 1000, 1000, chX = 0, chY = 0, chW = 100, chH = 100)
        frameOf(TestFiles.shape(TestFiles.oneSlide(outer), "Deep"), 120.0, 120.0, 40.0, 40.0)
    }

    @Test
    fun aGroupWithoutAFrameKeepsItsChildrensCoordinates() {
        val bare = """<p:grpSp><p:nvGrpSpPr><p:cNvPr id="3" name="Bare"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>""" +
            TestFiles.box("Loose", 111, 222, 333, 444) + "</p:grpSp>"
        frameOf(TestFiles.shape(TestFiles.oneSlide(bare), "Loose"), 111.0, 222.0, 333.0, 444.0)
    }

    @Test
    fun aHiddenGroupHidesEverythingInIt() {
        val group = withHidden(TestFiles.group("G", TestFiles.box("Hidden child", 0, 0, 10, 10), 0, 0, 100, 100), "1")
        val slide = TestFiles.oneSlide(group + TestFiles.box("Shown", 0, 0, 10, 10))
        assertEquals(listOf("Shown"), TestFiles.names(slide))
    }

    @Test
    fun groupsNestedTooDeeplyAreCutOff() {
        val slide = TestFiles.oneSlide(nested(30))
        assertEquals((0..19).map { "Level $it" }, TestFiles.names(slide))
    }

    @Test
    fun aFileNestedBeyondWhatTheXmlReaderAllowsFailsToOpenTheSlide() {
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(nested(130)))))
        assertThrows(IOException::class.java) { reader.slide(0) }
        assertNull(reader.title(0))
    }

    @Test
    fun aSlideKeepsAtMostFourThousandShapes() {
        val shapes = buildString { for (i in 0 until 4001) append(TestFiles.box("S$i", 0, 0, 10, 10)) }
        val slide = TestFiles.oneSlide(shapes)
        assertEquals(4000, slide.shapes.size)
        assertEquals("S0", slide.shapes.first().name)
        assertEquals("S3999", slide.shapes.last().name)
    }

    // ---------------------------------------------------------------- positions, geometry, fills, lines, shadows

    @Test
    fun absurdPositionsAndSizesStayFinite() {
        val absurd = """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Absurd"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>""" +
            """<a:xfrm rot="1e999"><a:off x="1e999" y="NaN"/><a:ext cx="99999999999999999999" cy="-5"/></a:xfrm>""" +
            """<a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:sp>"""
        val shape = TestFiles.shape(TestFiles.oneSlide(absurd), "Absurd")
        assertEquals(0.0, shape.xf.x, 0.0)
        assertEquals(0.0, shape.xf.y, 0.0)
        assertEquals(1.0e10, shape.xf.w, 1.0)
        assertEquals(-5.0, shape.xf.h, 0.0)
        assertEquals(0.0, shape.xf.rot, 0.0)
    }

    @Test
    fun aShapeCanHaveACustomOutline() {
        val custom = """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Custom"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>""" +
            """<a:xfrm><a:off x="0" y="0"/><a:ext cx="100" cy="100"/></a:xfrm>""" +
            """<a:custGeom><a:avLst/><a:gdLst/><a:ahLst/><a:cxnLst/><a:rect l="0" t="0" r="r" b="b"/><a:pathLst><a:path w="100" h="100">""" +
            """<a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="100" y="100"/></a:lnTo><a:close/></a:path></a:pathLst></a:custGeom></p:spPr></p:sp>"""
        val geometry = TestFiles.auto(TestFiles.oneSlide(custom), "Custom").geometry
        assertNull(geometry.preset)
        assertTrue(geometry.custom != null)
    }

    @Test
    fun patternFillsKeepTheirPresetAndColours() {
        val fill = styled(
            """<a:pattFill prst="ltUpDiag"><a:fgClr><a:srgbClr val="FF0000"/></a:fgClr><a:bgClr><a:srgbClr val="FFFFFF"/></a:bgClr></a:pattFill>""",
        ).fill as PatternFill
        assertEquals("ltUpDiag", fill.preset)
        assertEquals(0xFFFF0000.toInt(), fill.foreground)
        assertEquals(0xFFFFFFFF.toInt(), fill.background)
    }

    @Test
    fun gradientStopsAreSortedAndTheAngleIsInDegrees() {
        val fill = styled(
            """<a:gradFill><a:gsLst><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs>""" +
                """<a:gs pos="50000"><a:srgbClr val="00FF00"/></a:gs></a:gsLst><a:lin ang="2700000" scaled="0"/></a:gradFill>""",
        ).fill as GradientFill
        assertFalse(fill.radial)
        assertEquals(45f, fill.angle, 0.001f)
        assertEquals(listOf(0f, 0.5f, 1f), fill.stops.map { it.pos })
        assertEquals(listOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt()), fill.stops.map { it.color })
    }

    @Test
    fun radialGradientsKnowTheirCentre() {
        val stops = """<a:gsLst><a:gs pos="0"><a:srgbClr val="FFFFFF"/></a:gs><a:gs pos="100000"><a:srgbClr val="000000"/></a:gs></a:gsLst>"""
        val corner = styled("""<a:gradFill>$stops<a:path path="circle"><a:fillToRect l="0" t="0" r="100000" b="100000"/></a:path></a:gradFill>""").fill as GradientFill
        assertTrue(corner.radial)
        assertEquals(0f, corner.cx, 0.001f)
        assertEquals(0f, corner.cy, 0.001f)
        val middle = styled("""<a:gradFill>$stops<a:path path="circle"/></a:gradFill>""").fill as GradientFill
        assertTrue(middle.radial)
        assertEquals(0.5f, middle.cx, 0.001f)
        assertEquals(0.5f, middle.cy, 0.001f)
    }

    @Test
    fun gradientsWithOneOrNoStopAreSolidOrNothing() {
        val one = styled("""<a:gradFill><a:gsLst><a:gs pos="0"><a:srgbClr val="123456"/></a:gs></a:gsLst></a:gradFill>""").fill
        assertEquals(0xFF123456.toInt(), TestFiles.solid(one))
        assertNull(styled("""<a:gradFill><a:gsLst/></a:gradFill>""").fill)
    }

    @Test
    fun solidFillsKeepTransparencyAndIgnoreUnknownColours() {
        val half = TestFiles.solid(styled("""<a:solidFill><a:srgbClr val="FF0000"><a:alpha val="50000"/></a:srgbClr></a:solidFill>""").fill)
        assertEquals(0xFF0000, half and 0xFFFFFF)
        assertTrue(ColorMath.alphaOf(half) in 127..128)
        assertNull(styled("""<a:solidFill><a:schemeClr val="bogus"/></a:solidFill>""").fill)
        assertTrue(styled("<a:noFill/>").fill is NoFill)
        assertNull(styled("").fill)
    }

    @Test
    fun aStyleSuppliesTheFillAndLineWhenTheShapeHasNone() {
        val style = """<p:style><a:lnRef idx="2"><a:srgbClr val="112233"/></a:lnRef><a:fillRef idx="1"><a:srgbClr val="FF8800"/></a:fillRef>""" +
            """<a:effectRef idx="0"><a:srgbClr val="000000"/></a:effectRef><a:fontRef idx="minor"><a:srgbClr val="FFFFFF"/></a:fontRef></p:style>"""
        val shape = TestFiles.auto(TestFiles.oneSlide(TestFiles.textShape("Styled", TestFiles.para("X"), style = style)), "Styled")
        // The theme has no definitions for these entries, so the colours alone are used.
        assertEquals(0xFFFF8800.toInt(), TestFiles.solid(shape.fill))
        val line = shape.line!!
        assertEquals(9525.0, line.width, 0.001)
        assertEquals(0xFF112233.toInt(), line.color)
        assertEquals("solid", line.dash)
        assertEquals("flat", line.cap)
        assertEquals("round", line.join)
        // The font reference gives the text its colour.
        assertEquals(0xFFFFFFFF.toInt(), shape.text!!.paragraphs.single().runs.single().style.color)
    }

    @Test
    fun aStyleWithoutALineMeansNoLine() {
        val style = """<p:style><a:lnRef idx="0"><a:srgbClr val="000000"/></a:lnRef><a:fillRef idx="0"><a:srgbClr val="000000"/></a:fillRef>""" +
            """<a:effectRef idx="0"><a:srgbClr val="000000"/></a:effectRef><a:fontRef idx="minor"/></p:style>"""
        val shape = TestFiles.auto(TestFiles.oneSlide(TestFiles.textShape("Styled", TestFiles.para("X"), style = style)), "Styled")
        assertNull(shape.line)
        assertNull(shape.fill)
    }

    @Test
    fun linesKeepWidthDashCapJoinAndArrowHeads() {
        val line = styled(
            """<a:ln w="12700" cap="rnd"><a:solidFill><a:srgbClr val="0000FF"/></a:solidFill><a:prstDash val="sysDot"/><a:miter lim="800000"/>""" +
                """<a:headEnd type="oval" w="lg" len="sm"/><a:tailEnd type="arrow" w="sm" len="lg"/></a:ln>""",
        ).line!!
        assertEquals(12700.0, line.width, 0.001)
        assertEquals(0xFF0000FF.toInt(), line.color)
        assertEquals("sysDot", line.dash)
        assertEquals("rnd", line.cap)
        assertEquals("miter", line.join)
        assertEquals("oval", line.head!!.type)
        assertEquals(2, line.head!!.size)
        assertEquals(0, line.head!!.length)
        assertEquals("arrow", line.tail!!.type)
        assertEquals(0, line.tail!!.size)
        assertEquals(2, line.tail!!.length)
    }

    @Test
    fun lineVariantsAreRead() {
        val fill = """<a:solidFill><a:srgbClr val="000000"/></a:solidFill>"""
        assertNull(styled("""<a:ln><a:headEnd type="none"/>$fill</a:ln>""").line!!.head)
        assertEquals("dash", styled("""<a:ln>$fill<a:custDash><a:ds d="100000" sp="100000"/></a:custDash></a:ln>""").line!!.dash)
        // A line that names a width but no colour is not drawn, and neither is one that is switched off.
        assertNull(styled("""<a:ln w="12700"/>""").line)
        assertNull(styled("""<a:ln><a:noFill/></a:ln>""").line)
        // A gradient line is drawn in the colour of its first stop.
        val gradient = """<a:ln><a:gradFill><a:gsLst><a:gs pos="0"><a:srgbClr val="FF0000"/></a:gs><a:gs pos="100000"><a:srgbClr val="0000FF"/></a:gs></a:gsLst></a:gradFill></a:ln>"""
        assertEquals(0xFFFF0000.toInt(), styled(gradient).line!!.color)
    }

    @Test
    fun anOuterShadowIsReadInEmu() {
        val shadow = styled(
            """<a:effectLst><a:outerShdw blurRad="50800" dist="38100" dir="2700000" algn="tl" rotWithShape="0">""" +
                """<a:srgbClr val="000000"><a:alpha val="40000"/></a:srgbClr></a:outerShdw></a:effectLst>""",
        ).shadow!!
        // 38100 EMU at 45 degrees.
        assertEquals(26940.77, shadow.dx, 0.01)
        assertEquals(26940.77, shadow.dy, 0.01)
        assertEquals(50800.0, shadow.blur, 0.001)
        assertEquals(0, shadow.color and 0xFFFFFF)
        assertTrue(ColorMath.alphaOf(shadow.color) in 101..103)
        assertNull(styled("").shadow)
    }
}
