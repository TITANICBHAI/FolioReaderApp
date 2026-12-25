package com.tbtechs.folioreader.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The three sample presentations in src/test/resources/pptx. basic.pptx and special.pptx were made with
 * python-pptx (Office 2007 theme, 16:9 page, shapes that take their place and style from the master);
 * roundtrip.pptx is basic.pptx saved again by LibreOffice, which writes everything out explicitly.
 */
class PptxSamplesTest {
    private val white = 0xFFFFFFFF.toInt()
    private val black = 0xFF000000.toInt()

    private fun assertFrame(shape: SlideShape, x: Double, y: Double, w: Double, h: Double) {
        val f = shape.xf
        assertEquals("x of ${shape.name}", x, f.x, 0.5)
        assertEquals("y of ${shape.name}", y, f.y, 0.5)
        assertEquals("width of ${shape.name}", w, f.w, 0.5)
        assertEquals("height of ${shape.name}", h, f.h, 0.5)
    }

    // ---- basic.pptx ----

    @Test
    fun basicDeckHasThreeSlidesOfTheRightSize() {
        val reader = TestFiles.reader("basic.pptx")
        assertEquals(3, reader.slideCount)
        assertEquals(9144000.0, reader.width, 0.0)
        assertEquals(5143500.0, reader.height, 0.0)
        val properties = reader.properties().toMap()
        assertEquals("3", properties["Slides"])
        assertNotNull(properties["Slide size"])
        assertNull(reader.title(3))
        assertNull(reader.title(-1))
        assertThrows(IndexOutOfBoundsException::class.java) { reader.slide(3) }
        assertThrows(IndexOutOfBoundsException::class.java) { reader.slide(-1) }
    }

    @Test
    fun titleSlideTakesPlaceAndStyleFromItsLayout() {
        val reader = TestFiles.reader("basic.pptx")
        val slide = reader.slide(0)
        assertEquals(0, slide.index)
        assertEquals(9144000.0, slide.width, 0.0)
        assertEquals(5143500.0, slide.height, 0.0)
        assertEquals(listOf("Title 1", "Subtitle 2"), TestFiles.names(slide))
        assertEquals("Quarterly Review", slide.title)
        assertEquals("Quarterly Review", reader.title(0))
        assertNull(slide.notes)
        assertTrue(slide.unsupported.isEmpty())
        // The master says the page is white (through the theme's background styles).
        assertEquals(white, TestFiles.solid(slide.background))

        val title = TestFiles.auto(slide, "Title 1")
        assertTrue(title.isTitle)
        assertFrame(title, 685800.0, 2130425.0, 7772400.0, 1470025.0)
        val titleParagraph = TestFiles.body(slide, "Title 1").paragraphs.single()
        assertEquals("Quarterly Review", titleParagraph.runs.single().text)
        assertEquals(1, titleParagraph.style.align)
        assertEquals(0, titleParagraph.style.bullet.kind)
        assertEquals(44f, titleParagraph.runs[0].style.size, 0f)

        val subtitle = TestFiles.auto(slide, "Subtitle 2")
        assertFalse(subtitle.isTitle)
        assertFrame(subtitle, 1371600.0, 3886200.0, 6400800.0, 1752600.0)
        val paragraph = TestFiles.body(slide, "Subtitle 2").paragraphs.single()
        assertEquals("Prepared by Folio", paragraph.runs.single().text)
        assertEquals(1, paragraph.style.align)
        assertEquals(0, paragraph.style.bullet.kind)
        assertEquals(0f, paragraph.style.marginLeft, 0f)
        assertEquals(0f, paragraph.style.indent, 0f)
        assertEquals(32f, paragraph.runs[0].style.size, 0f)
        // The layout asks for the text colour lightened by a quarter: a grey.
        val grey = paragraph.runs[0].style.color
        assertEquals(255, ColorMath.alphaOf(grey))
        assertEquals(ColorMath.redOf(grey), ColorMath.greenOf(grey))
        assertEquals(ColorMath.greenOf(grey), ColorMath.blueOf(grey))
        assertTrue("grey was ${ColorMath.redOf(grey)}", ColorMath.redOf(grey) in 120..150)
    }

    @Test
    fun contentSlideTakesItsFramesFromTheMasterAndHasNotes() {
        val reader = TestFiles.reader("basic.pptx")
        val slide = reader.slide(1)
        assertEquals(listOf("Title 1", "Content Placeholder 2"), TestFiles.names(slide))
        assertEquals("Agenda", slide.title)
        assertEquals("Agenda", reader.title(1))
        assertEquals("Remember to thank the team.", slide.notes)
        assertFrame(TestFiles.auto(slide, "Title 1"), 457200.0, 274638.0, 8229600.0, 1143000.0)
        assertFrame(TestFiles.auto(slide, "Content Placeholder 2"), 457200.0, 1600200.0, 8229600.0, 4525963.0)
        assertEquals(44f, TestFiles.body(slide, "Title 1").paragraphs[0].runs[0].style.size, 0f)
    }

    @Test
    fun bodyTextInheritsBulletsSizesIndentsAndLinks() {
        val slide = TestFiles.reader("basic.pptx").slide(1)
        val body = TestFiles.body(slide, "Content Placeholder 2")
        assertEquals(listOf("Welcome", "Results in detail", "Sub point", "Read the docs"), TestFiles.lines(body))

        val welcome = body.paragraphs[0]
        assertEquals(0, welcome.style.level)
        assertEquals(0, welcome.style.align)
        assertEquals(1, welcome.style.bullet.kind)
        assertEquals("\u2022", welcome.style.bullet.text)
        assertEquals(27f, welcome.style.marginLeft, 0.01f)
        assertEquals(-27f, welcome.style.indent, 0.01f)
        assertEquals(-0.2f, welcome.style.spaceBefore, 1e-6f)
        assertEquals(32f, welcome.runs.single().style.size, 0f)
        assertEquals(black, welcome.runs.single().style.color)

        // Each run says what it changes and takes the rest from the master.
        val results = body.paragraphs[1]
        assertEquals(2, results.runs.size)
        val bold = results.runs[0]
        assertEquals("Results ", bold.text)
        assertTrue(bold.style.bold)
        assertFalse(bold.style.italic)
        assertEquals(24f, bold.style.size, 0f)
        assertEquals(0xFFFF0000.toInt(), bold.style.color)
        val italic = results.runs[1]
        assertEquals("in detail", italic.text)
        assertTrue(italic.style.italic)
        assertFalse(italic.style.bold)
        assertEquals(32f, italic.style.size, 0f)
        assertEquals(black, italic.style.color)

        val sub = body.paragraphs[2]
        assertEquals(1, sub.style.level)
        assertEquals("\u2013", sub.style.bullet.text)
        assertEquals(58.5f, sub.style.marginLeft, 0.01f)
        assertEquals(-22.5f, sub.style.indent, 0.01f)
        assertEquals(28f, sub.runs.single().style.size, 0f)

        val linked = body.paragraphs[3].runs.single()
        val link = linked.link
        assertNotNull(link)
        assertEquals("https://example.com/docs", link!!.uri)
        assertEquals(-1, link.slide)
        assertTrue(linked.style.underline)
        assertEquals(0xFF0000FF.toInt(), linked.style.color)
    }

    @Test
    fun drawingSlideListsItsShapesInDrawingOrder() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        assertEquals(
            listOf("Rounded box", "Tilted oval", "Table 3", "Test picture", "Autofit box", "Arrow line", "Rectangle 8", "Rectangle 9"),
            TestFiles.names(slide),
        )
        assertTrue(slide.unsupported.isEmpty())
        assertNull(slide.title)
        assertNull(slide.notes)
    }

    @Test
    fun roundedBoxKeepsItsFillLineAndText() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val box = TestFiles.auto(slide, "Rounded box")
        assertFrame(box, 457200.0, 457200.0, 2743200.0, 914400.0)
        assertEquals("roundRect", box.geometry.preset)
        assertEquals(0xFF1F4E9A.toInt(), TestFiles.solid(box.fill))
        val line = box.line
        assertNotNull(line)
        assertEquals(25400.0, line!!.width, 0.0)
        assertEquals(black, line.color)
        assertEquals("solid", line.dash)
        assertNull(line.head)
        assertNull(line.tail)
        assertNull(box.shadow)
        val text = TestFiles.body(slide, "Rounded box")
        assertEquals("Rounded", text.plainText())
        assertEquals(1, text.body.anchor)
        assertEquals(1, text.paragraphs[0].style.align)
        assertEquals(white, text.paragraphs[0].runs[0].style.color)
        assertEquals(18f, text.paragraphs[0].runs[0].style.size, 0f)
        assertEquals(7.2f, text.body.left, 0.001f)
        assertEquals(3.6f, text.body.top, 0.001f)
    }

    @Test
    fun tiltedOvalIsRotatedAndHasNoText() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val oval = TestFiles.auto(slide, "Tilted oval")
        assertFrame(oval, 3657600.0, 457200.0, 1371600.0, 914400.0)
        assertEquals(30.0, oval.xf.rot, 1e-9)
        assertEquals("ellipse", oval.geometry.preset)
        assertEquals(0xFF00A050.toInt(), TestFiles.solid(oval.fill))
        assertNull(oval.text)
        // The line comes from the theme's first line style.
        val line = oval.line
        assertNotNull(line)
        assertEquals(9525.0, line!!.width, 0.0)
    }

    @Test
    fun tableKeepsGridSpansAndStyle() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val table = TestFiles.shape(slide, "Table 3") as TableShape
        assertFrame(table, 457200.0, 1828800.0, 4572000.0, 1371600.0)
        assertEquals(listOf(1524000.0, 1524000.0, 1524000.0), table.columns)
        assertEquals(3, table.rows.size)
        for (row in table.rows) {
            assertEquals(457200.0, row.height, 0.0)
            assertEquals(3, row.cells.size)
        }

        // Header row: the style's accent fill, bold white text; the first cell spans two columns.
        val head = table.rows[0].cells[0]
        assertEquals(2, head.gridSpan)
        assertEquals(1, head.rowSpan)
        assertFalse(head.merged)
        assertEquals("r0c0\nr0c1", head.text!!.plainText())
        val headRun = head.text!!.paragraphs[0].runs[0]
        assertTrue(headRun.style.bold)
        assertEquals(white, headRun.style.color)
        assertEquals(0xFF4F81BD.toInt(), TestFiles.solid(head.fill))

        val covered = table.rows[0].cells[1]
        assertTrue(covered.merged)
        assertNull(covered.text)
        assertEquals("r0c2", table.rows[0].cells[2].text!!.plainText())

        // First banded row: plain black text, a tinted fill and the style's thin white grid.
        val body = table.rows[1].cells[1]
        assertEquals("r1c1", body.text!!.plainText())
        val bodyRun = body.text!!.paragraphs[0].runs[0]
        assertFalse(bodyRun.style.bold)
        assertEquals(black, bodyRun.style.color)
        assertNotNull(body.fill)
        assertEquals(4, body.borders.size)
        for (border in body.borders) {
            assertNotNull(border)
            assertEquals(12700.0, border!!.width, 0.0)
            assertEquals(white, border.color)
        }
        assertEquals(7.2f, body.marginLeft, 0.001f)
        assertEquals(3.6f, body.marginTop, 0.001f)

        // A cell's own fill beats the style.
        assertEquals(0xFFFFE080.toInt(), TestFiles.solid(table.rows[2].cells[2].fill))
    }

    @Test
    fun pictureKeepsItsPartCropAndFrame() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val picture = TestFiles.shape(slide, "Test picture") as PictureShape
        assertFrame(picture, 5486400.0, 1828800.0, 1828800.0, 1371600.0)
        assertEquals("ppt/media/image1.png", picture.part)
        val crop = picture.crop
        assertNotNull(crop)
        assertEquals(0.1f, crop!![0], 1e-6f)
        assertEquals(0f, crop[1], 0f)
        assertEquals(0.2f, crop[2], 1e-6f)
        assertEquals(0f, crop[3], 0f)
        assertEquals(1f, picture.alpha, 0f)
        assertFalse(picture.grayscale)
        assertEquals("rect", picture.geometry.preset)
    }

    @Test
    fun shrinkOnOverflowBoxKeepsItsScale() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val box = TestFiles.auto(slide, "Autofit box")
        assertFrame(box, 5486400.0, 457200.0, 2743200.0, 731520.0)
        assertTrue(box.fill is NoFill)
        assertNull(box.line)
        val text = TestFiles.body(slide, "Autofit box")
        assertEquals("Shrink me when I do not fit in this small box", text.plainText())
        assertEquals(1, text.body.autofit)
        assertEquals(0.625f, text.body.fontScale, 1e-6f)
        assertEquals(0.2f, text.body.lineReduction, 1e-6f)
        assertTrue(text.body.wrap)
    }

    @Test
    fun arrowLineKeepsItsEndAndColour() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val arrow = TestFiles.auto(slide, "Arrow line")
        assertFrame(arrow, 457200.0, 4114800.0, 2286000.0, 457200.0)
        assertEquals("line", arrow.geometry.preset)
        assertNull(arrow.text)
        assertNull(arrow.fill)
        val line = arrow.line
        assertNotNull(line)
        assertEquals(38100.0, line!!.width, 0.0)
        assertEquals(0xFF800080.toInt(), line.color)
        assertEquals("solid", line.dash)
        assertNull(line.head)
        val tail = line.tail
        assertNotNull(tail)
        assertEquals("triangle", tail!!.type)
        assertEquals(1, tail.size)
        assertEquals(1, tail.length)
    }

    @Test
    fun groupedShapesAreFlattenedWithThemeGradientFill() {
        val slide = TestFiles.reader("basic.pptx").slide(2)
        val first = TestFiles.auto(slide, "Rectangle 8")
        val second = TestFiles.auto(slide, "Rectangle 9")
        assertFrame(first, 3657600.0, 3657600.0, 914400.0, 457200.0)
        assertFrame(second, 4754880.0, 3657600.0, 914400.0, 457200.0)
        assertEquals("G1", TestFiles.body(slide, "Rectangle 8").plainText())
        assertEquals("G2", TestFiles.body(slide, "Rectangle 9").plainText())
        // Their fill is the third fill style of the theme (a two stop gradient from the bottom up), text is light.
        val fill = first.fill
        assertTrue("fill was $fill", fill is GradientFill)
        val gradient = fill as GradientFill
        assertEquals(2, gradient.stops.size)
        assertEquals(0f, gradient.stops[0].pos, 0f)
        assertEquals(1f, gradient.stops[1].pos, 0f)
        assertEquals(270f, gradient.angle, 0.01f)
        assertFalse(gradient.radial)
        assertEquals(white, TestFiles.body(slide, "Rectangle 8").paragraphs[0].runs[0].style.color)
    }

    @Test
    fun slidesCanBeReadInAnyOrderAndMoreThanOnce() {
        val reader = TestFiles.reader("basic.pptx")
        val third = TestFiles.names(reader.slide(2))
        val first = TestFiles.names(reader.slide(0))
        val second = reader.slide(1)
        assertEquals(TestFiles.names(reader.slide(2)), third)
        assertEquals(TestFiles.names(reader.slide(0)), first)
        assertEquals("Agenda", reader.slide(1).title)
        assertEquals(TestFiles.names(second), TestFiles.names(reader.slide(1)))
        assertEquals(8, third.size)
        assertEquals(2, first.size)
    }

    // ---- special.pptx ----

    @Test
    fun specialDeckKeepsRightToLeftVerticalAndColumnSettings() {
        val slide = TestFiles.reader("special.pptx").slide(0)
        assertEquals(listOf("TextBox 1", "TextBox 2", "TextBox 3"), TestFiles.names(slide))

        val arabic = TestFiles.body(slide, "TextBox 1")
        assertEquals("\u0645\u0631\u062d\u0628\u0627 \u0628\u0627\u0644\u0639\u0627\u0644\u0645", arabic.plainText())
        assertTrue(arabic.paragraphs[0].style.rtl)
        assertEquals(2, arabic.paragraphs[0].style.align)
        assertFalse(arabic.body.wrap)
        assertEquals(2, arabic.body.autofit)

        val vertical = TestFiles.body(slide, "TextBox 2")
        assertEquals("Vertical", vertical.plainText())
        assertEquals("vert270", vertical.body.vertical)
        assertFalse(vertical.body.wrap)
        assertEquals(2, vertical.body.autofit)

        val columns = TestFiles.body(slide, "TextBox 3")
        assertTrue(columns.plainText().startsWith("Columns of text Columns of text"))
        assertEquals(2, columns.body.columns)
        assertEquals(14.4f, columns.body.columnSpacing, 0.01f)
        assertTrue(columns.body.wrap)
        assertEquals("horz", columns.body.vertical)
        assertFalse(columns.paragraphs[0].style.rtl)
    }

    // ---- roundtrip.pptx (the same deck saved by LibreOffice) ----

    @Test
    fun roundTripDeckKeepsTitlesNotesAndLinks() {
        val reader = TestFiles.reader("roundtrip.pptx")
        assertEquals(3, reader.slideCount)
        assertEquals(9144000.0, reader.width, 0.0)
        assertEquals(5143500.0, reader.height, 0.0)
        assertEquals("Quarterly Review", reader.title(0))
        assertEquals("Agenda", reader.title(1))
        assertNull(reader.title(2))

        val first = reader.slide(0)
        assertEquals("Quarterly Review", first.title)
        assertEquals("Prepared by Folio", TestFiles.body(first, "PlaceHolder 2").plainText())
        assertEquals(white, TestFiles.solid(first.background))

        val second = reader.slide(1)
        assertEquals("Agenda", second.title)
        assertEquals("Remember to thank the team.", second.notes)
        val body = TestFiles.body(second, "PlaceHolder 2")
        assertEquals(listOf("Welcome", "Results in detail", "Sub point", "Read the docs"), TestFiles.lines(body))
        assertEquals(1, body.paragraphs[0].style.bullet.kind)
        assertEquals("\u2022", body.paragraphs[0].style.bullet.text)
        assertEquals(343080f / 12700f, body.paragraphs[0].style.marginLeft, 0.001f)
        assertEquals(1, body.paragraphs[2].style.level)
        assertEquals("\u2013", body.paragraphs[2].style.bullet.text)
        // LibreOffice writes spacing in points where PowerPoint used a percentage.
        assertEquals(6.41f, body.paragraphs[0].style.spaceBefore, 0.001f)

        val results = body.paragraphs[1]
        assertEquals(2, results.runs.size)
        assertTrue(results.runs[0].style.bold)
        assertEquals(24f, results.runs[0].style.size, 0f)
        assertEquals(0xFFFF0000.toInt(), results.runs[0].style.color)
        assertTrue(results.runs[1].style.italic)
        assertFalse(results.runs[1].style.bold)
        assertEquals(32f, results.runs[1].style.size, 0f)

        val linked = body.paragraphs[3].runs.single()
        assertTrue(linked.style.underline)
        val link = linked.link
        assertNotNull(link)
        assertEquals("https://example.com/docs", link!!.uri)
    }

    @Test
    fun roundTripDrawingSlideKeepsShapesShadowsAndStyles() {
        val slide = TestFiles.reader("roundtrip.pptx").slide(2)
        assertEquals(
            listOf("Rounded box", "Tilted oval", "Table 3", "Test picture", "Autofit box", "Arrow line", "Rectangle 8", "Rectangle 9"),
            TestFiles.names(slide),
        )
        assertTrue(slide.unsupported.isEmpty())

        val box = TestFiles.auto(slide, "Rounded box")
        assertFrame(box, 457200.0, 457200.0, 2742840.0, 914040.0)
        assertEquals("roundRect", box.geometry.preset)
        assertEquals("val 16667", box.geometry.adjusts["adj"])
        assertEquals(0xFF1F4E9A.toInt(), TestFiles.solid(box.fill))
        assertEquals(25400.0, box.line!!.width, 0.0)
        val shadow = box.shadow
        assertNotNull(shadow)
        assertEquals(0.0, shadow!!.dx, 0.5)
        assertEquals(23040.0, shadow.dy, 0.5)
        assertEquals(39960.0, shadow.blur, 0.5)
        assertTrue("shadow alpha was ${ColorMath.alphaOf(shadow.color)}", ColorMath.alphaOf(shadow.color) in 88..90)
        assertEquals(0, shadow.color and 0xFFFFFF)
        val text = TestFiles.body(slide, "Rounded box")
        assertEquals("Rounded", text.plainText())
        assertEquals(1, text.body.anchor)
        assertEquals(90000f / 12700f, text.body.left, 0.001f)
        assertEquals(45000f / 12700f, text.body.top, 0.001f)
        assertEquals(white, text.paragraphs[0].runs[0].style.color)

        val oval = TestFiles.auto(slide, "Tilted oval")
        assertFrame(oval, 3657600.0, 457200.0, 1371240.0, 914040.0)
        assertEquals(30.0, oval.xf.rot, 1e-9)
        assertNull(oval.text)
        assertEquals(0xFF4A7EBB.toInt(), oval.line!!.color)
        assertEquals(9525.0, oval.line!!.width, 0.0)

        val table = TestFiles.shape(slide, "Table 3") as TableShape
        assertFrame(table, 457200.0, 1828800.0, 4571640.0, 1564200.0)
        assertEquals(3, table.columns.size)
        for (width in table.columns) assertEquals(1523880.0, width, 0.5)
        assertEquals(3, table.rows.size)
        val head = table.rows[0].cells[0]
        assertEquals(2, head.gridSpan)
        assertEquals("r0c0\nr0c1", head.text!!.plainText())
        assertEquals(0xFF4F81BD.toInt(), TestFiles.solid(head.fill))
        assertEquals(12240.0, head.borders[0]!!.width, 0.0)
        assertTrue(table.rows[0].cells[1].merged)
        assertNull(table.rows[0].cells[1].text)
        assertEquals("r2c2", table.rows[2].cells[2].text!!.plainText())
        assertEquals(0xFFFFE080.toInt(), TestFiles.solid(table.rows[2].cells[2].fill))
        assertEquals(0, head.anchor)
        assertEquals(7.2f, head.marginLeft, 0.001f)

        val picture = TestFiles.shape(slide, "Test picture") as PictureShape
        assertFrame(picture, 5486400.0, 1828800.0, 1828440.0, 1371240.0)
        assertEquals("ppt/media/image1.png", picture.part)
        assertEquals(0.09982f, picture.crop!![0], 1e-5f)
        assertEquals(0.20024f, picture.crop!![2], 1e-5f)

        val autofit = TestFiles.body(slide, "Autofit box")
        assertEquals(1, autofit.body.autofit)
        assertEquals(1f, autofit.body.fontScale, 0f)
        assertTrue(TestFiles.auto(slide, "Autofit box").fill is NoFill)
        assertNull(TestFiles.auto(slide, "Autofit box").line)

        val arrow = TestFiles.auto(slide, "Arrow line")
        assertFrame(arrow, 457200.0, 4114800.0, 2286360.0, 457560.0)
        assertEquals("straightConnector1", arrow.geometry.preset)
        assertEquals(38100.0, arrow.line!!.width, 0.0)
        assertEquals(0xFF800080.toInt(), arrow.line!!.color)
        assertEquals("triangle", arrow.line!!.tail!!.type)
        assertNull(arrow.line!!.head)

        val first = TestFiles.auto(slide, "Rectangle 8")
        val second = TestFiles.auto(slide, "Rectangle 9")
        assertFrame(first, 3657600.0, 3657600.0, 914040.0, 456840.0)
        assertFrame(second, 4754880.0, 3657600.0, 914040.0, 456840.0)
        assertEquals("G1", TestFiles.body(slide, "Rectangle 8").plainText())
        assertEquals("G2", TestFiles.body(slide, "Rectangle 9").plainText())
        val gradient = first.fill as GradientFill
        assertEquals(2, gradient.stops.size)
        assertEquals(0xFF3E7FCC.toInt(), gradient.stops[0].color)
        assertEquals(0xFFA4C1FF.toInt(), gradient.stops[1].color)
        assertEquals(270f, gradient.angle, 0.01f)
    }
}
