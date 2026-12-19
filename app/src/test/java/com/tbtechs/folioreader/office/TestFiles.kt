package com.tbtechs.folioreader.office

import org.junit.Assert.assertTrue
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Shared helpers for the tests of the Office readers: bundled test files and small presentations built on the spot. */
internal object TestFiles {
    private fun presetText(): String {
        // The unit tests run in the app module's folder; the other spelling is for running them from the repository root.
        val file = listOf("src/main/assets/presets.txt", "app/src/main/assets/presets.txt").map { File(it) }.firstOrNull { it.isFile }
            ?: error("presets.txt was not found from ${File(".").absolutePath}")
        return file.readText()
    }

    val presetsText: String by lazy { presetText() }

    fun presets(): PresetLibrary = PresetLibrary(presetsText)

    /** A copy of a bundled test presentation as a real file, which is what [OpcPackage] opens. */
    fun fixture(name: String): File {
        val stream = TestFiles::class.java.getResourceAsStream("/pptx/$name") ?: error("The test file $name is missing")
        val file = File.createTempFile("folio-test-", ".pptx")
        file.deleteOnExit()
        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    fun reader(name: String): PptxReader = PptxReader.open(OpcPackage.open(fixture(name)), presets())

    /** Writes a zip file with the given entries, in order. */
    fun zip(entries: Map<String, ByteArray>): File {
        val file = File.createTempFile("folio-test-", ".zip")
        file.deleteOnExit()
        ZipOutputStream(file.outputStream()).use { out ->
            for ((name, bytes) in entries) {
                out.putNextEntry(ZipEntry(name))
                out.write(bytes)
                out.closeEntry()
            }
        }
        return file
    }

    const val NS_A = "http://schemas.openxmlformats.org/drawingml/2006/main"
    const val NS_P = "http://schemas.openxmlformats.org/presentationml/2006/main"
    const val NS_R = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private const val RELS_NS = "http://schemas.openxmlformats.org/package/2006/relationships"

    /** The relationship that joins slide 1 of a [deck] to the layout made by [layoutParts]. */
    const val LAYOUT_REL = """<Relationship Id="rIdL" Type="$REL/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>"""

    /** The XML of a slide whose shape tree holds [shapes]. */
    fun slideXml(shapes: String): String =
        """<p:sld xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"><p:cSld><p:spTree>""" +
            """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>$shapes</p:spTree></p:cSld></p:sld>"""

    /** The XML of a slide master (with the usual colour map) whose shape tree holds [shapes] and which has [extra] after the tree. */
    fun masterXml(shapes: String, extra: String = ""): String =
        """<p:sldMaster xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"><p:cSld><p:spTree>""" +
            """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>$shapes</p:spTree></p:cSld>""" +
            """<p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>$extra</p:sldMaster>"""

    /**
     * The two parts of a slide layout (named slideLayout1, on the deck's one master) whose shape tree holds
     * [shapes]. [attrs] go on the layout element, with a space in front.
     */
    fun layoutParts(shapes: String, attrs: String = ""): Map<String, ByteArray> = mapOf(
        "ppt/slideLayouts/slideLayout1.xml" to (
            """<p:sldLayout xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"$attrs><p:cSld><p:spTree>""" +
                """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr/>$shapes</p:spTree></p:cSld></p:sldLayout>"""
            ).toByteArray(),
        "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to (
            """<Relationships xmlns="$RELS_NS"><Relationship Id="rId1" Type="$REL/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>"""
            ).toByteArray(),
    )

    /** A shape with a position and size in EMU and, optionally, a line of text. */
    fun box(name: String, x: Long, y: Long, w: Long, h: Long, text: String? = null, extra: String = ""): String {
        val body = if (text == null) "" else """<p:txBody><a:bodyPr/><a:lstStyle/><a:p><a:r><a:t>$text</a:t></a:r></a:p></p:txBody>"""
        return """<p:sp><p:nvSpPr><p:cNvPr id="2" name="$name"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr><p:spPr>""" +
            """<a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom>$extra</p:spPr>$body</p:sp>"""
    }

    /** The same shape marked as hidden in the file. */
    fun hidden(shape: String): String = shape.replaceFirst("<p:cNvPr ", "<p:cNvPr hidden=\"1\" ")

    /** A paragraph holding one run. [pPr] and [rPr] are whole elements (a:pPr, a:rPr), or empty. */
    fun para(text: String, pPr: String = "", rPr: String = ""): String = "<a:p>$pPr<a:r>$rPr<a:t>$text</a:t></a:r></a:p>"

    /**
     * A shape holding the paragraphs [paragraphs] (a:p elements). [ph] is a placeholder element (p:ph) if the shape
     * is one, [style] a p:style element, [lstStyle] the inside of the shape's list style.
     */
    fun textShape(
        name: String,
        paragraphs: String,
        bodyPr: String = "<a:bodyPr/>",
        lstStyle: String = "",
        ph: String = "",
        style: String = "",
        x: Long = 0,
        y: Long = 0,
        w: Long = 6000000,
        h: Long = 2000000,
    ): String =
        """<p:sp><p:nvSpPr><p:cNvPr id="2" name="$name"/><p:cNvSpPr/><p:nvPr>$ph</p:nvPr></p:nvSpPr><p:spPr>""" +
            """<a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr>""" +
            """$style<p:txBody>$bodyPr<a:lstStyle>$lstStyle</a:lstStyle>$paragraphs</p:txBody></p:sp>"""

    /** A placeholder that says nothing about where it goes (it relies on its layout, which may not be there). */
    fun unplaced(name: String, ph: String, paragraphs: String): String =
        """<p:sp><p:nvSpPr><p:cNvPr id="2" name="$name"/><p:cNvSpPr/><p:nvPr>$ph</p:nvPr></p:nvSpPr><p:spPr/>""" +
            """<p:txBody><a:bodyPr/><a:lstStyle/>$paragraphs</p:txBody></p:sp>"""

    /**
     * A group at ([x], [y]) of size [w] by [h] whose children are laid out in a space of [chW] by [chH]
     * starting at ([chX], [chY]); by default the children use the group's own coordinates. [attrs] go on the xfrm.
     */
    fun group(
        name: String,
        children: String,
        x: Long,
        y: Long,
        w: Long,
        h: Long,
        chX: Long = x,
        chY: Long = y,
        chW: Long = w,
        chH: Long = h,
        attrs: String = "",
    ): String =
        """<p:grpSp><p:nvGrpSpPr><p:cNvPr id="3" name="$name"/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr>""" +
            """<a:xfrm$attrs><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/><a:chOff x="$chX" y="$chY"/><a:chExt cx="$chW" cy="$chH"/></a:xfrm>""" +
            """</p:grpSpPr>$children</p:grpSp>"""

    /**
     * A bare presentation: one master (no theme, no layouts) and the given slides. [slideRels] holds extra
     * relationships for slide number n (1 based), as the text between the Relationships tags. [extraParts]
     * adds parts to the file or, under the name of an existing part, replaces it; [omitParts] leaves parts out.
     * [presentationAttrs] is written into the presentation element, with a space in front (for example
     * ` firstSlideNum="5"`).
     */
    fun deck(
        slides: List<String>,
        size: String = """<p:sldSz cx="9144000" cy="5143500"/>""",
        extraParts: Map<String, ByteArray> = emptyMap(),
        slideRels: Map<Int, String> = emptyMap(),
        presentationAttrs: String = "",
        omitParts: Set<String> = emptySet(),
    ): File {
        val parts = LinkedHashMap<String, ByteArray>()
        parts["_rels/.rels"] =
            """<Relationships xmlns="$RELS_NS"><Relationship Id="rId1" Type="$REL/officeDocument" Target="ppt/presentation.xml"/></Relationships>""".toByteArray()
        val ids = StringBuilder()
        val rels = StringBuilder()
        rels.append("""<Relationship Id="rIdM" Type="$REL/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
        for (i in slides.indices) {
            ids.append("""<p:sldId id="${256 + i}" r:id="rIdS$i"/>""")
            rels.append("""<Relationship Id="rIdS$i" Type="$REL/slide" Target="slides/slide${i + 1}.xml"/>""")
        }
        parts["ppt/presentation.xml"] =
            ("""<p:presentation xmlns:a="$NS_A" xmlns:r="$NS_R" xmlns:p="$NS_P"$presentationAttrs><p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rIdM"/></p:sldMasterIdLst>""" +
                """<p:sldIdLst>$ids</p:sldIdLst>$size</p:presentation>""").toByteArray()
        parts["ppt/_rels/presentation.xml.rels"] =
            """<Relationships xmlns="$RELS_NS">$rels</Relationships>""".toByteArray()
        parts["ppt/slideMasters/slideMaster1.xml"] = masterXml("").toByteArray()
        for ((i, xml) in slides.withIndex()) {
            parts["ppt/slides/slide${i + 1}.xml"] = xml.toByteArray()
            val extra = slideRels[i + 1]
            if (extra != null) {
                parts["ppt/slides/_rels/slide${i + 1}.xml.rels"] =
                    """<Relationships xmlns="$RELS_NS">$extra</Relationships>""".toByteArray()
            }
        }
        parts.putAll(extraParts)
        parts.keys.removeAll(omitParts)
        return zip(parts)
    }

    fun reader(file: File): PptxReader = PptxReader.open(OpcPackage.open(file), presets())

    /** Slide 0 of a presentation whose only slide holds [shapes]. [rels] are extra relationships of the slide. */
    fun oneSlide(shapes: String, extraParts: Map<String, ByteArray> = emptyMap(), rels: String? = null): Slide {
        val slideRels = if (rels == null) emptyMap() else mapOf(1 to rels)
        return reader(deck(listOf(slideXml(shapes)), extraParts = extraParts, slideRels = slideRels)).slide(0)
    }

    fun autoShapes(slide: Slide): List<AutoShape> = slide.shapes.filterIsInstance<AutoShape>()

    fun shape(slide: Slide, name: String): SlideShape =
        slide.shapes.firstOrNull { it.name == name } ?: error("No shape named $name; the slide has ${slide.shapes.map { it.name }}")

    fun auto(slide: Slide, name: String): AutoShape = shape(slide, name) as AutoShape

    /** The text of the shape called [name]. */
    fun body(slide: Slide, name: String): TextBody = auto(slide, name).text ?: error("The shape $name has no text")

    /** The text of each paragraph, runs joined (line breaks inside a paragraph stay as newlines). */
    fun lines(text: TextBody): List<String> = text.paragraphs.map { p -> p.runs.joinToString("") { it.text } }

    fun names(slide: Slide): List<String> = slide.shapes.map { it.name }

    /** The colour of a solid fill; fails the test if the fill is anything else. */
    fun solid(fill: Fill?): Int {
        assertTrue("Expected a solid fill but found $fill", fill is SolidFill)
        return (fill as SolidFill).color
    }
}
