package com.tbtechs.folioreader.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How the text of a slide is read: text box settings, paragraph and run properties, numbering and bullets,
 * what text inherits from layouts, masters and the presentation, hyperlinks, fields, colour maps and the limits
 * that keep a hostile file harmless. Every file is built from a few lines of XML.
 */
class PptxTextTest {
    private val hyperlinkType = "${TestFiles.REL}/hyperlink"
    private val relationshipsNs = "http://schemas.openxmlformats.org/package/2006/relationships"

    // ---------------------------------------------------------------- helpers

    /** The text of a shape of one slide with the given paragraphs; there is no theme, layout or master style. */
    private fun textOf(paragraphs: String, bodyPr: String = "<a:bodyPr/>", lstStyle: String = ""): TextBody =
        TestFiles.body(TestFiles.oneSlide(TestFiles.textShape("T", paragraphs, bodyPr, lstStyle)), "T")

    private fun bodyOf(bodyPr: String): BodyStyle = textOf(TestFiles.para("Text"), bodyPr = bodyPr).body

    private fun paragraphOf(pPr: String): ParaStyle = textOf(TestFiles.para("Text", pPr = pPr)).paragraphs.single().style

    private fun styleOf(rPr: String): RunStyle = textOf(TestFiles.para("Text", rPr = rPr)).paragraphs.single().runs.single().style

    private fun labels(text: TextBody): List<String> = text.paragraphs.map { it.style.bullet.text }

    private fun kinds(text: TextBody): List<Int> = text.paragraphs.map { it.style.bullet.kind }

    private fun numbered(text: String, type: String = "arabicPeriod", level: Int = 0, startAt: Int? = null): String {
        val start = if (startAt == null) "" else " startAt=\"$startAt\""
        return TestFiles.para(text, pPr = "<a:pPr lvl=\"$level\"><a:buAutoNum type=\"$type\"$start/></a:pPr>")
    }

    private fun bulleted(char: String, font: String? = null, extra: String = ""): String {
        val face = if (font == null) "" else "<a:buFont typeface=\"$font\"/>"
        return TestFiles.para("Item", pPr = "<a:pPr>$extra$face<a:buChar char=\"$char\"/></a:pPr>")
    }

    private fun bulletOf(paragraph: String): Bullet = textOf(paragraph).paragraphs.single().style.bullet

    private fun hyperlinkRel(id: String, target: String, external: Boolean = true): String {
        val mode = if (external) " TargetMode=\"External\"" else ""
        return "<Relationship Id=\"$id\" Type=\"$hyperlinkType\" Target=\"$target\"$mode/>"
    }

    private fun linkRun(text: String, rid: String, action: String = ""): String {
        val id = if (rid.isEmpty()) "" else " r:id=\"$rid\""
        val act = if (action.isEmpty()) "" else " action=\"$action\""
        return "<a:r><a:rPr><a:hlinkClick$id$act/></a:rPr><a:t>$text</a:t></a:r>"
    }

    /** Slide [index] of a presentation of three slides that all hold [shapes] and the relationships [rels]. */
    private fun threeSlides(shapes: String, rels: String, index: Int): Slide {
        val file = TestFiles.deck(
            listOf(TestFiles.slideXml(shapes), TestFiles.slideXml(shapes), TestFiles.slideXml(shapes)),
            slideRels = mapOf(1 to rels, 2 to rels, 3 to rels),
        )
        return TestFiles.reader(file).slide(index)
    }

    /** A slide with the given master text styles (the part of the master after its colour map). */
    private fun withMasterStyles(styles: String, shapes: String, presentation: String? = null): Slide {
        val parts = HashMap<String, ByteArray>()
        parts["ppt/slideMasters/slideMaster1.xml"] = TestFiles.masterXml("", styles).toByteArray()
        if (presentation != null) parts["ppt/presentation.xml"] = presentation.toByteArray()
        return TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(shapes)), extraParts = parts)).slide(0)
    }

    private fun firstRun(slide: Slide, name: String): RunStyle = TestFiles.body(slide, name).paragraphs.first().runs.first().style

    // ---------------------------------------------------------------- defaults

    @Test
    fun textWithoutAnyStyleUsesTheStandardDefaults() {
        val text = textOf(TestFiles.para("Hello"))
        val body = text.body
        assertEquals(7.2f, body.left, 0.001f)
        assertEquals(3.6f, body.top, 0.001f)
        assertEquals(7.2f, body.right, 0.001f)
        assertEquals(3.6f, body.bottom, 0.001f)
        assertEquals(0, body.anchor)
        assertFalse(body.anchorCenter)
        assertTrue(body.wrap)
        assertEquals("horz", body.vertical)
        assertEquals(0f, body.rotation, 0.001f)
        assertEquals(0, body.autofit)
        assertEquals(1f, body.fontScale, 0.001f)
        assertEquals(0f, body.lineReduction, 0.001f)
        assertEquals(1, body.columns)
        assertEquals(0f, body.columnSpacing, 0.001f)

        val paragraph = text.paragraphs.single()
        val p = paragraph.style
        assertEquals(0, p.level)
        assertEquals(0f, p.marginLeft, 0.001f)
        assertEquals(0f, p.marginRight, 0.001f)
        assertEquals(0f, p.indent, 0.001f)
        assertEquals(0, p.align)
        assertFalse(p.rtl)
        assertEquals(1f, p.lineSpacing, 0.001f)
        assertEquals(0f, p.lineSpacingPoints, 0.001f)
        assertEquals(0f, p.spaceBefore, 0.001f)
        assertEquals(0f, p.spaceAfter, 0.001f)
        assertEquals(0, p.bullet.kind)
        assertEquals(72f, p.tabSize, 0.001f)

        val r = paragraph.runs.single().style
        assertEquals("Hello", paragraph.runs.single().text)
        assertEquals(18f, r.size, 0.001f)
        assertEquals(0xFF000000.toInt(), r.color)
        assertEquals("Calibri", r.font)
        assertFalse(r.bold)
        assertFalse(r.italic)
        assertFalse(r.underline)
        assertFalse(r.strike)
        assertEquals(0f, r.baseline, 0.001f)
        assertEquals(0f, r.spacing, 0.001f)
        assertEquals(0, r.caps)
        assertEquals(0, r.highlight)
    }

    // ---------------------------------------------------------------- text box settings

    @Test
    fun textBoxSettingsAreRead() {
        val body = bodyOf(
            """<a:bodyPr lIns="0" tIns="12700" rIns="25400" bIns="38100" anchor="b" anchorCtr="1" wrap="none" vert="eaVert" rot="5400000" numCol="3" spcCol="127000">""" +
                """<a:normAutofit fontScale="70000" lnSpcReduction="10000"/></a:bodyPr>""",
        )
        assertEquals(0f, body.left, 0.001f)
        assertEquals(1f, body.top, 0.001f)
        assertEquals(2f, body.right, 0.001f)
        assertEquals(3f, body.bottom, 0.001f)
        assertEquals(2, body.anchor)
        assertTrue(body.anchorCenter)
        assertFalse(body.wrap)
        assertEquals("eaVert", body.vertical)
        assertEquals(90f, body.rotation, 0.001f)
        assertEquals(3, body.columns)
        assertEquals(10f, body.columnSpacing, 0.001f)
        assertEquals(1, body.autofit)
        assertEquals(0.7f, body.fontScale, 0.001f)
        assertEquals(0.1f, body.lineReduction, 0.001f)
    }

    @Test
    fun anchorsAndAutofitModesAreRead() {
        assertEquals(1, bodyOf("""<a:bodyPr anchor="ctr"/>""").anchor)
        assertEquals(0, bodyOf("""<a:bodyPr anchor="t"/>""").anchor)
        assertEquals(0, bodyOf("""<a:bodyPr anchor="nonsense"/>""").anchor)
        assertEquals(0, bodyOf("<a:bodyPr><a:noAutofit/></a:bodyPr>").autofit)
        assertEquals(2, bodyOf("<a:bodyPr><a:spAutoFit/></a:bodyPr>").autofit)
        val shrink = bodyOf("<a:bodyPr><a:normAutofit/></a:bodyPr>")
        assertEquals(1, shrink.autofit)
        assertEquals(1f, shrink.fontScale, 0.001f)
    }

    @Test
    fun columnCountAndShrinkSettingsAreKeptInRange() {
        assertEquals(16, bodyOf("""<a:bodyPr numCol="99"/>""").columns)
        assertEquals(1, bodyOf("""<a:bodyPr numCol="0"/>""").columns)
        assertEquals(1, bodyOf("""<a:bodyPr numCol="abc"/>""").columns)
        val tiny = bodyOf("""<a:bodyPr><a:normAutofit fontScale="5000" lnSpcReduction="90000"/></a:bodyPr>""")
        assertEquals(0.1f, tiny.fontScale, 0.001f)
        assertEquals(0.5f, tiny.lineReduction, 0.001f)
    }

    @Test
    fun absurdTextBoxNumbersNeverBecomeInfiniteOrNotANumber() {
        val body = bodyOf("""<a:bodyPr lIns="1e999" tIns="NaN" rIns="99999999999" bIns="-99999999999" rot="NaN" spcCol="1e999"/>""")
        assertEquals(7.2f, body.left, 0.001f)
        assertEquals(3.6f, body.top, 0.001f)
        assertEquals(10000f, body.right, 0.001f)
        assertEquals(-10000f, body.bottom, 0.001f)
        assertEquals(0f, body.rotation, 0.001f)
        assertEquals(0f, body.columnSpacing, 0.001f)
    }

    @Test
    fun theLayoutSuppliesAutofitAndAnchorUnlessTheShapeSaysOtherwise() {
        val layoutBody = TestFiles.textShape(
            "Layout body", TestFiles.para("x"), bodyPr = """<a:bodyPr anchor="ctr"><a:normAutofit/></a:bodyPr>""", ph = "<p:ph type=\"body\" idx=\"1\"/>",
        )

        fun bodyWith(bodyPr: String): BodyStyle {
            val shape = TestFiles.textShape("Body", TestFiles.para("Hello"), bodyPr = bodyPr, ph = "<p:ph type=\"body\" idx=\"1\"/>")
            val file = TestFiles.deck(
                listOf(TestFiles.slideXml(shape)),
                extraParts = TestFiles.layoutParts(layoutBody),
                slideRels = mapOf(1 to TestFiles.LAYOUT_REL),
            )
            return TestFiles.body(TestFiles.reader(file).slide(0), "Body").body
        }

        val inherited = bodyWith("<a:bodyPr/>")
        assertEquals(1, inherited.autofit)
        assertEquals(1f, inherited.fontScale, 0.001f)
        assertEquals(1, inherited.anchor)

        assertEquals(0, bodyWith("<a:bodyPr><a:noAutofit/></a:bodyPr>").autofit)
        assertEquals(2, bodyWith("<a:bodyPr><a:spAutoFit/></a:bodyPr>").autofit)
        val own = bodyWith("""<a:bodyPr anchor="t"><a:normAutofit fontScale="50000"/></a:bodyPr>""")
        assertEquals(0.5f, own.fontScale, 0.001f)
        assertEquals(0, own.anchor)
    }

    // ---------------------------------------------------------------- paragraphs

    @Test
    fun paragraphSpacingAndIndentsAreRead() {
        val p = paragraphOf(
            """<a:pPr marL="635000" marR="127000" indent="-254000" algn="just" defTabSz="457200"><a:lnSpc><a:spcPct val="150000"/></a:lnSpc>""" +
                """<a:spcBef><a:spcPts val="1200"/></a:spcBef><a:spcAft><a:spcPct val="20000"/></a:spcAft></a:pPr>""",
        )
        assertEquals(50f, p.marginLeft, 0.001f)
        assertEquals(10f, p.marginRight, 0.001f)
        assertEquals(-20f, p.indent, 0.001f)
        assertEquals(3, p.align)
        assertEquals(36f, p.tabSize, 0.001f)
        assertEquals(1.5f, p.lineSpacing, 0.001f)
        assertEquals(0f, p.lineSpacingPoints, 0.001f)
        // Space in points is positive; space as a share of the line is negative (-0.2 means 20 percent).
        assertEquals(12f, p.spaceBefore, 0.001f)
        assertEquals(-0.2f, p.spaceAfter, 0.001f)
    }

    @Test
    fun lineSpacingInPointsReplacesTheShare() {
        val p = paragraphOf("""<a:pPr><a:lnSpc><a:spcPts val="2400"/></a:lnSpc></a:pPr>""")
        assertEquals(24f, p.lineSpacingPoints, 0.001f)
        assertEquals(0f, p.lineSpacing, 0.001f)
    }

    @Test
    fun alignmentAndDirectionAreRead() {
        val aligns = listOf("l" to 0, "ctr" to 1, "r" to 2, "just" to 3, "justLow" to 3, "dist" to 3, "thaiDist" to 3, "other" to 0)
        for ((name, expected) in aligns) assertEquals(name, expected, paragraphOf("<a:pPr algn=\"$name\"/>").align)
        assertEquals(0, paragraphOf("<a:pPr/>").align)
        val rtl = paragraphOf("""<a:pPr rtl="1" algn="r"/>""")
        assertTrue(rtl.rtl)
        assertEquals(2, rtl.align)
    }

    @Test
    fun levelsAreKeptInRange() {
        assertEquals(8, paragraphOf("""<a:pPr lvl="12"/>""").level)
        assertEquals(0, paragraphOf("""<a:pPr lvl="-3"/>""").level)
        assertEquals(3, paragraphOf("""<a:pPr lvl="3"/>""").level)
    }

    @Test
    fun absurdParagraphNumbersStayUsable() {
        val p = paragraphOf(
            """<a:pPr marL="NaN" marR="1e999" indent="99999999999" defTabSz="0"><a:lnSpc><a:spcPct val="0"/></a:lnSpc>""" +
                """<a:spcBef><a:spcPts val="99999999"/></a:spcBef><a:spcAft><a:spcPct val="-5000"/></a:spcAft></a:pPr>""",
        )
        assertEquals(0f, p.marginLeft, 0.001f)
        assertEquals(0f, p.marginRight, 0.001f)
        assertEquals(5000f, p.indent, 0.001f)
        assertEquals(1f, p.tabSize, 0.001f)
        assertEquals(0.1f, p.lineSpacing, 0.001f)
        assertEquals(1584f, p.spaceBefore, 0.001f)
        assertEquals(0f, p.spaceAfter, 0.001f)
        val huge = paragraphOf("""<a:pPr><a:lnSpc><a:spcPct val="99999999"/></a:lnSpc><a:spcAft><a:spcPct val="99999999"/></a:spcAft></a:pPr>""")
        assertEquals(10f, huge.lineSpacing, 0.001f)
        assertEquals(-10f, huge.spaceAfter, 0.001f)
    }

    @Test
    fun anEmptyParagraphKeepsTheStyleOfItsEnd() {
        val text = textOf("""<a:p><a:endParaRPr sz="3000"/></a:p>""" + TestFiles.para("X"))
        assertTrue(text.paragraphs[0].runs.isEmpty())
        assertEquals(30f, text.paragraphs[0].endStyle.size, 0.001f)
    }

    @Test
    fun aKeyboardLineBreakIsARunOfItsOwnWithTheBreaksStyle() {
        val text = textOf("""<a:p><a:r><a:t>One</a:t></a:r><a:br><a:rPr sz="3000"/></a:br><a:r><a:t>Two</a:t></a:r></a:p>""")
        val runs = text.paragraphs.single().runs
        assertEquals(listOf("One", "\n", "Two"), runs.map { it.text })
        assertEquals(30f, runs[1].style.size, 0.001f)
        assertEquals("One Two", text.plainText())
    }

    @Test
    fun aSlideKeepsAtMostThreeThousandParagraphs() {
        val paragraphs = buildString { for (i in 0 until 3100) append(TestFiles.para("p$i")) }
        val text = textOf(paragraphs)
        assertEquals(3000, text.paragraphs.size)
        assertEquals("p2999", TestFiles.lines(text).last())
    }

    // ---------------------------------------------------------------- runs

    @Test
    fun runPropertiesAreRead() {
        val s = styleOf(
            """<a:rPr lang="en-US" sz="2000" b="1" i="1" u="sng" strike="sngStrike" baseline="30000" spc="200" cap="all">""" +
                """<a:solidFill><a:srgbClr val="112233"/></a:solidFill><a:highlight><a:srgbClr val="FFFF00"/></a:highlight><a:latin typeface="Arial"/></a:rPr>""",
        )
        assertEquals(20f, s.size, 0.001f)
        assertTrue(s.bold)
        assertTrue(s.italic)
        assertTrue(s.underline)
        assertTrue(s.strike)
        assertEquals(0.3f, s.baseline, 0.001f)
        assertEquals(2f, s.spacing, 0.001f)
        assertEquals(0xFF112233.toInt(), s.color)
        assertEquals(0xFFFFFF00.toInt(), s.highlight)
        assertEquals("Arial", s.font)
        assertEquals(1, s.caps)
    }

    @Test
    fun switchedOffRunPropertiesAreOff() {
        val s = styleOf("""<a:rPr b="0" i="false" u="none" strike="noStrike" cap="none"/>""")
        assertFalse(s.bold)
        assertFalse(s.italic)
        assertFalse(s.underline)
        assertFalse(s.strike)
        assertEquals(0, s.caps)
        assertEquals(2, styleOf("""<a:rPr cap="small"/>""").caps)
        assertTrue(styleOf("""<a:rPr strike="dblStrike"/>""").strike)
        assertTrue(styleOf("""<a:rPr b="true"/>""").bold)
    }

    @Test
    fun aRunWithoutASizeOrWithAnImpossibleOneUsesEighteenPoints() {
        assertEquals(18f, styleOf("""<a:rPr sz="0"/>""").size, 0.001f)
        assertEquals(18f, styleOf("""<a:rPr sz="-500"/>""").size, 0.001f)
        assertEquals(18f, styleOf("""<a:rPr sz="1e999"/>""").size, 0.001f)
        assertEquals(18f, styleOf("""<a:rPr sz="NaN"/>""").size, 0.001f)
        assertEquals(18f, styleOf("""<a:rPr sz="big"/>""").size, 0.001f)
        assertEquals(18f, styleOf("<a:rPr/>").size, 0.001f)
        assertEquals(4000f, styleOf("""<a:rPr sz="99999999"/>""").size, 0.001f)
        assertEquals(0.5f, styleOf("""<a:rPr sz="50"/>""").size, 0.001f)
    }

    @Test
    fun absurdRunNumbersStayFinite() {
        val s = styleOf("""<a:rPr baseline="1e999" spc="NaN"/>""")
        assertEquals(0f, s.baseline, 0.001f)
        assertEquals(0f, s.spacing, 0.001f)
        val far = styleOf("""<a:rPr baseline="99999999" spc="-99999999"/>""")
        assertEquals(5f, far.baseline, 0.001f)
        assertEquals(-1000f, far.spacing, 0.001f)
    }

    @Test
    fun typefaceReferencesUseTheThemeFonts() {
        assertEquals("Calibri Light", styleOf("""<a:rPr><a:latin typeface="+mj-lt"/></a:rPr>""").font)
        assertEquals("Calibri", styleOf("""<a:rPr><a:latin typeface="+mn-lt"/></a:rPr>""").font)
        assertEquals("Calibri", styleOf("""<a:rPr><a:latin typeface=""/></a:rPr>""").font)
    }

    @Test
    fun aRunWithNoFillIsTransparent() {
        assertEquals(0, styleOf("<a:rPr><a:noFill/></a:rPr>").color)
    }

    @Test
    fun neighbouringRunsInTheSameStyleBecomeOne() {
        val same = textOf("""<a:p><a:r><a:t>A</a:t></a:r><a:r><a:t>B</a:t></a:r><a:r><a:t></a:t></a:r><a:r><a:t>C</a:t></a:r></a:p>""")
        assertEquals(listOf("ABC"), same.paragraphs.single().runs.map { it.text })

        val mixed = textOf(
            """<a:p><a:r><a:t>Hello</a:t></a:r><a:r><a:rPr b="1"/><a:t> bold</a:t></a:r><a:br/><a:r><a:t>next</a:t></a:r></a:p>""",
        )
        assertEquals(listOf("Hello", " bold", "\n", "next"), mixed.paragraphs.single().runs.map { it.text })
        assertEquals("Hello bold next", mixed.plainText())
    }

    @Test
    fun controlCharactersAreCleanedFromText() {
        val text = textOf(TestFiles.para("a&#1;b&#11;c_x000B_d&#x2028;e") + TestFiles.para("x&#13;y_x000D_z"))
        assertEquals("ab\nc\nd\ne", text.paragraphs[0].runs.single().text)
        assertEquals("xyz", text.paragraphs[1].runs.single().text)
    }

    @Test
    fun runsWithoutTextAreSkipped() {
        val text = textOf("""<a:p><a:r><a:t></a:t></a:r><a:r/></a:p>""" + TestFiles.para("Kept"))
        assertTrue(text.paragraphs[0].runs.isEmpty())
        assertEquals("Kept", text.paragraphs[1].runs.single().text)
    }

    // ---------------------------------------------------------------- numbering

    @Test
    fun numberedParagraphsCountPerLevelAndRestartAfterOtherText() {
        val text = textOf(
            numbered("One") + numbered("Two") +
                numbered("Sub a", "alphaLcParenR", 1) + numbered("Sub b", "alphaLcParenR", 1) +
                numbered("Three") + numbered("Sub again", "alphaLcParenR", 1) +
                TestFiles.para("Plain", pPr = "<a:pPr><a:buNone/></a:pPr>") + numbered("Restarted"),
        )
        assertEquals(listOf(2, 2, 2, 2, 2, 2, 0, 2), kinds(text))
        assertEquals(listOf("1.", "2.", "a)", "b)", "3.", "a)", "", "1."), labels(text))
    }

    @Test
    fun numberingStylesAndStartValues() {
        assertEquals(listOf("IV.", "V."), labels(textOf(numbered("a", "romanUcPeriod", startAt = 4) + numbered("b", "romanUcPeriod", startAt = 4))))
        assertEquals(listOf("AA.", "BB."), labels(textOf(numbered("a", "alphaUcPeriod", startAt = 27) + numbered("b", "alphaUcPeriod", startAt = 27))))
        assertEquals(listOf("(i)", "(ii)"), labels(textOf(numbered("a", "romanLcParenBoth") + numbered("b", "romanLcParenBoth"))))
        assertEquals(listOf("1", "2"), labels(textOf(numbered("a", "arabicPlain") + numbered("b", "arabicPlain"))))
        assertEquals(listOf("1)", "2)"), labels(textOf(numbered("a", "arabicParenR") + numbered("b", "arabicParenR"))))
        assertEquals(listOf("a.", "b."), labels(textOf(numbered("a", "alphaLcPeriod") + numbered("b", "alphaLcPeriod"))))
    }

    @Test
    fun romanNumeralsBeyondTheirRangeFallBackToDigits() {
        assertEquals(listOf("4000."), labels(textOf(numbered("a", "romanUcPeriod", startAt = 4000))))
        assertEquals(listOf("0."), labels(textOf(numbered("a", "romanUcPeriod", startAt = 0))))
        assertEquals(listOf("MCMXCIV."), labels(textOf(numbered("a", "romanUcPeriod", startAt = 1994))))
    }

    @Test
    fun anEmptyNumberedParagraphGetsNoNumberAndDoesNotBreakTheCount() {
        val empty = """<a:p><a:pPr><a:buAutoNum type="arabicPeriod"/></a:pPr></a:p>"""
        val text = textOf(numbered("One") + empty + numbered("Two"))
        assertEquals(listOf(2, 0, 2), kinds(text))
        assertEquals(listOf("1.", "", "2."), labels(text))
    }

    @Test
    fun aParagraphThatOnlyBreaksTheLineGetsNoNumber() {
        val breaks = """<a:p><a:pPr><a:buAutoNum type="arabicPeriod"/></a:pPr><a:br/></a:p>"""
        assertEquals(listOf(0, 0), kinds(textOf(breaks + TestFiles.para("Text"))))
    }

    @Test
    fun aCharacterBulletEndsTheCountAtItsLevelAndBelow() {
        val text = textOf(numbered("One") + bulleted("-") + numbered("Again"))
        assertEquals(listOf(2, 1, 2), kinds(text))
        assertEquals(listOf("1.", "-", "1."), labels(text))
    }

    // ---------------------------------------------------------------- bullets

    @Test
    fun symbolFontBulletsAreShownWithOrdinaryCharacters() {
        assertEquals("\u25AA", bulletOf(bulleted("\u00A7", "Wingdings")).text)
        assertEquals("\u2751", bulletOf(bulleted("q", "Wingdings")).text)
        assertEquals("\u25AA", bulletOf(bulleted("\uF0A7", "Wingdings")).text)
        assertEquals("\u2713", bulletOf(bulleted("\u00FC", "Wingdings")).text)
        assertEquals("\u27A2", bulletOf(bulleted("\u00D8", "Wingdings")).text)
        assertEquals("\u2756", bulletOf(bulleted("v", "Wingdings")).text)
        assertEquals("\u2022", bulletOf(bulleted("\u00B7", "Symbol")).text)
        assertEquals("\u25AA", bulletOf(bulleted("\u00A7", "Webdings")).text)
        // Any other character of a symbol font becomes a plain dot, since it would show as a wrong letter.
        assertEquals("\u2022", bulletOf(bulleted("Z", "Wingdings")).text)
    }

    @Test
    fun ordinaryBulletsKeepTheirCharacter() {
        assertEquals("-", bulletOf(bulleted("-", "Arial")).text)
        assertEquals("\u2022", bulletOf(bulleted("\u2022")).text)
        assertEquals("\u2022", bulletOf(bulleted("", "Arial")).text)
        val b = bulletOf(bulleted("x", "Arial"))
        assertEquals(1, b.kind)
        assertEquals("Arial", b.font)
    }

    @Test
    fun aPictureBulletIsShownAsADot() {
        val b = bulletOf(TestFiles.para("Item", pPr = "<a:pPr><a:buBlip><a:blip/></a:buBlip></a:pPr>"))
        assertEquals(1, b.kind)
        assertEquals("\u2022", b.text)
    }

    @Test
    fun bulletColourAndSizeAreRead() {
        val b = bulletOf(bulleted("x", "Arial", extra = """<a:buClr><a:srgbClr val="FF0000"/></a:buClr><a:buSzPct val="80000"/>"""))
        assertEquals(0xFFFF0000.toInt(), b.color)
        assertEquals(0.8f, b.size, 0.001f)
        assertNull(bulletOf(bulleted("x")).color)
        assertEquals(1f, bulletOf(bulleted("x")).size, 0.001f)
        assertEquals(0.25f, bulletOf(bulleted("x", extra = """<a:buSzPct val="10000"/>""")).size, 0.001f)
        assertEquals(4f, bulletOf(bulleted("x", extra = """<a:buSzPct val="900000"/>""")).size, 0.001f)
        assertEquals(1f, bulletOf(bulleted("x", extra = """<a:buSzPts val="1400"/>""")).size, 0.001f)
    }

    @Test
    fun noBulletBeatsAnInheritedOne() {
        val text = textOf(
            TestFiles.para("With") + TestFiles.para("Without", pPr = "<a:pPr><a:buNone/></a:pPr>"),
            lstStyle = """<a:lvl1pPr><a:buChar char="x"/></a:lvl1pPr>""",
        )
        assertEquals(listOf(1, 0), kinds(text))
        assertEquals("x", labels(text)[0])
    }

    // ---------------------------------------------------------------- inheritance

    private val masterStyles =
        """<p:txStyles><p:titleStyle><a:lvl1pPr algn="ctr"><a:defRPr sz="4000" b="1"/></a:lvl1pPr></p:titleStyle>""" +
            """<p:bodyStyle><a:lvl1pPr marL="228600" indent="-228600"><a:buClr><a:srgbClr val="0000FF"/></a:buClr><a:buFont typeface="Arial"/><a:buChar char="x"/><a:defRPr sz="2000"/></a:lvl1pPr>""" +
            """<a:lvl2pPr marL="457200"><a:defRPr sz="1800"/></a:lvl2pPr></p:bodyStyle>""" +
            """<p:otherStyle><a:lvl1pPr><a:defRPr sz="1400"/></a:lvl1pPr></p:otherStyle></p:txStyles>"""

    @Test
    fun textTakesItsStyleFromTheMastersTextStyles() {
        val shapes =
            TestFiles.textShape("Title", TestFiles.para("Heading"), ph = "<p:ph type=\"title\"/>") +
                TestFiles.textShape(
                    "Body", TestFiles.para("Point") + TestFiles.para("Sub point", pPr = "<a:pPr lvl=\"1\"/>"), ph = "<p:ph type=\"body\"/>",
                ) +
                TestFiles.textShape("Date", TestFiles.para("Today"), ph = "<p:ph type=\"dt\"/>") +
                TestFiles.textShape("Plain", TestFiles.para("Plain text"))
        val slide = withMasterStyles(masterStyles, shapes)

        val title = TestFiles.body(slide, "Title").paragraphs.single()
        assertEquals(40f, title.runs.single().style.size, 0.001f)
        assertTrue(title.runs.single().style.bold)
        assertEquals(1, title.style.align)

        val body = TestFiles.body(slide, "Body").paragraphs
        assertEquals(20f, body[0].runs.single().style.size, 0.001f)
        assertEquals(18f, body[0].style.marginLeft, 0.001f)
        assertEquals(-18f, body[0].style.indent, 0.001f)
        assertEquals(1, body[0].style.bullet.kind)
        assertEquals("x", body[0].style.bullet.text)
        assertEquals("Arial", body[0].style.bullet.font)
        assertEquals(0xFF0000FF.toInt(), body[0].style.bullet.color)
        // The second level has its own settings and does not take the first level's bullet.
        assertEquals(1, body[1].style.level)
        assertEquals(18f, body[1].runs.single().style.size, 0.001f)
        assertEquals(36f, body[1].style.marginLeft, 0.001f)
        assertEquals(0f, body[1].style.indent, 0.001f)
        assertEquals(0, body[1].style.bullet.kind)

        // Date, footer, slide number and ordinary shapes use the other style.
        assertEquals(14f, firstRun(slide, "Date").size, 0.001f)
        assertEquals(14f, firstRun(slide, "Plain").size, 0.001f)
    }

    @Test
    fun aShapesOwnListStyleBeatsTheMasterAndRunPropertiesBeatBoth() {
        val shapes =
            TestFiles.textShape(
                "Own", TestFiles.para("X"), lstStyle = """<a:lvl1pPr><a:defRPr sz="3000"/></a:lvl1pPr>""", ph = "<p:ph type=\"body\"/>",
            ) +
                TestFiles.textShape("Run", TestFiles.para("X", rPr = """<a:rPr sz="1000"/>"""), ph = "<p:ph type=\"body\"/>")
        val slide = withMasterStyles(masterStyles, shapes)
        assertEquals(30f, firstRun(slide, "Own").size, 0.001f)
        assertEquals(10f, firstRun(slide, "Run").size, 0.001f)
    }

    @Test
    fun thePresentationsDefaultTextStyleIsTheLastResort() {
        val presentation =
            """<p:presentation xmlns:a="${TestFiles.NS_A}" xmlns:r="${TestFiles.NS_R}" xmlns:p="${TestFiles.NS_P}">""" +
                """<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rIdM"/></p:sldMasterIdLst><p:sldIdLst><p:sldId id="256" r:id="rIdS0"/></p:sldIdLst>""" +
                """<p:sldSz cx="9144000" cy="5143500"/><p:defaultTextStyle><a:lvl1pPr><a:defRPr sz="3200"/></a:lvl1pPr></p:defaultTextStyle></p:presentation>"""
        val shape = TestFiles.textShape("Plain", TestFiles.para("X"))
        assertEquals(32f, firstRun(withMasterStyles("", shape, presentation), "Plain").size, 0.001f)
        // A master that has a style of its own for such text comes first.
        assertEquals(14f, firstRun(withMasterStyles(masterStyles, shape, presentation), "Plain").size, 0.001f)
    }

    @Test
    fun aShapesStyleSuppliesColourAndFontBetweenTheTextItselfAndWhatItInherits() {
        val style = """<p:style><a:lnRef idx="0"><a:srgbClr val="000000"/></a:lnRef><a:fillRef idx="0"><a:srgbClr val="000000"/></a:fillRef>""" +
            """<a:effectRef idx="0"><a:srgbClr val="000000"/></a:effectRef><a:fontRef idx="major"><a:srgbClr val="FFFFFF"/></a:fontRef></p:style>"""
        val styles = """<p:txStyles><p:otherStyle><a:lvl1pPr><a:defRPr sz="1400"><a:solidFill><a:srgbClr val="00FF00"/></a:solidFill>""" +
            """<a:latin typeface="Courier New"/></a:defRPr></a:lvl1pPr></p:otherStyle></p:txStyles>"""
        val shapes =
            TestFiles.textShape("Inherits", TestFiles.para("X"), style = style) +
                TestFiles.textShape(
                    "Own colour", TestFiles.para("X", rPr = """<a:rPr><a:solidFill><a:srgbClr val="FF0000"/></a:solidFill><a:latin typeface="Arial"/></a:rPr>"""),
                    style = style,
                )
        val slide = withMasterStyles(styles, shapes)
        // The shape's style beats the master's list style.
        val inherits = firstRun(slide, "Inherits")
        assertEquals(0xFFFFFFFF.toInt(), inherits.color)
        assertEquals("Calibri Light", inherits.font)
        // What the run says itself beats the shape's style.
        val own = firstRun(slide, "Own colour")
        assertEquals(0xFFFF0000.toInt(), own.color)
        assertEquals("Arial", own.font)
    }

    @Test
    fun themeFontsAndColoursAreUsed() {
        val theme =
            """<a:theme xmlns:a="${TestFiles.NS_A}" name="Test"><a:themeElements><a:clrScheme name="Test">""" +
                """<a:dk1><a:srgbClr val="101010"/></a:dk1><a:lt1><a:srgbClr val="F0F0F0"/></a:lt1>""" +
                """<a:accent1><a:srgbClr val="AA0000"/></a:accent1><a:hlink><a:srgbClr val="0000AA"/></a:hlink></a:clrScheme>""" +
                """<a:fontScheme name="Test"><a:majorFont><a:latin typeface="Georgia"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont>""" +
                """<a:minorFont><a:latin typeface="Verdana"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme>""" +
                """<a:fmtScheme name="Test"><a:fillStyleLst/><a:lnStyleLst/><a:effectStyleLst/><a:bgFillStyleLst/></a:fmtScheme></a:themeElements></a:theme>"""
        val masterRels =
            """<Relationships xmlns="$relationshipsNs"><Relationship Id="rId1" Type="${TestFiles.REL}/theme" Target="../theme/theme1.xml"/></Relationships>"""
        val parts = mapOf(
            "ppt/theme/theme1.xml" to theme.toByteArray(),
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to masterRels.toByteArray(),
        )
        val shapes =
            TestFiles.textShape("Plain", TestFiles.para("X")) +
                TestFiles.textShape("Heading", TestFiles.para("X", rPr = """<a:rPr><a:latin typeface="+mj-lt"/></a:rPr>""")) +
                TestFiles.textShape("Colours", TestFiles.para("X", rPr = """<a:rPr><a:solidFill><a:schemeClr val="accent1"/></a:solidFill></a:rPr>""")) +
                TestFiles.textShape("Dark", TestFiles.para("X", rPr = """<a:rPr><a:solidFill><a:schemeClr val="tx1"/></a:solidFill></a:rPr>""")) +
                TestFiles.textShape("Linked", "<a:p>${linkRun("X", "rIdWeb")}</a:p>")
        val slide = TestFiles.oneSlide(shapes, extraParts = parts, rels = hyperlinkRel("rIdWeb", "https://example.com"))
        assertEquals("Verdana", firstRun(slide, "Plain").font)
        assertEquals("Georgia", firstRun(slide, "Heading").font)
        assertEquals(0xFFAA0000.toInt(), firstRun(slide, "Colours").color)
        assertEquals(0xFF101010.toInt(), firstRun(slide, "Dark").color)
        assertEquals(0xFF0000AA.toInt(), firstRun(slide, "Linked").color)
    }

    // ---------------------------------------------------------------- hyperlinks

    @Test
    fun onlyWebMailAndPhoneAddressesAreFollowed() {
        val rels = hyperlinkRel("rIdWeb", "https://example.com/a?x=1&amp;y=2") +
            hyperlinkRel("rIdMail", "mailto:a@b.c") +
            hyperlinkRel("rIdTel", "tel:+123456") +
            hyperlinkRel("rIdUpper", "HTTP://EXAMPLE.COM") +
            hyperlinkRel("rIdJs", "javascript:alert(1)") +
            hyperlinkRel("rIdFile", "file:///etc/passwd") +
            hyperlinkRel("rIdFtp", "ftp://example.com/x") +
            hyperlinkRel("rIdIntent", "intent://scan/#Intent;scheme=zxing;end") +
            hyperlinkRel("rIdData", "data:text/html,hi") +
            hyperlinkRel("rIdRel", "other.pptx", external = false)
        val ids = listOf("rIdWeb", "rIdMail", "rIdTel", "rIdUpper", "rIdJs", "rIdFile", "rIdFtp", "rIdIntent", "rIdData", "rIdRel", "rIdNone")
        val paragraphs = ids.joinToString("") { "<a:p>${linkRun("Link", it)}</a:p>" }
        val slide = TestFiles.oneSlide(TestFiles.textShape("Links", paragraphs), rels = rels)
        val runs = TestFiles.body(slide, "Links").paragraphs.map { it.runs.single() }
        val expected = listOf(
            "https://example.com/a?x=1&y=2", "mailto:a@b.c", "tel:+123456", "HTTP://EXAMPLE.COM",
            null, null, null, null, null, null, null,
        )
        assertEquals(expected, runs.map { it.link?.uri })
        // A followed link is underlined in the theme's link colour; one that is refused looks like ordinary text.
        assertTrue(runs[0].style.underline)
        assertEquals(0xFF0563C1.toInt(), runs[0].style.color)
        assertFalse(runs[4].style.underline)
        assertEquals(0xFF000000.toInt(), runs[4].style.color)
        assertEquals(-1, runs[0].link!!.slide)
    }

    @Test
    fun linkedRunsNeverMergeWithTheirNeighbours() {
        val paragraph = "<a:p>${linkRun("One", "rIdWeb")}${linkRun("Two", "rIdWeb")}<a:r><a:t>Three</a:t></a:r></a:p>"
        val slide = TestFiles.oneSlide(TestFiles.textShape("Links", paragraph), rels = hyperlinkRel("rIdWeb", "https://example.com"))
        assertEquals(listOf("One", "Two", "Three"), TestFiles.body(slide, "Links").paragraphs.single().runs.map { it.text })
    }

    @Test
    fun linksCanLeadToOtherSlidesOfTheFile() {
        val rels = "<Relationship Id=\"rIdThird\" Type=\"${TestFiles.REL}/slide\" Target=\"slide3.xml\"/>" +
            "<Relationship Id=\"rIdGone\" Type=\"${TestFiles.REL}/slide\" Target=\"slide99.xml\"/>" +
            hyperlinkRel("rIdWeb", "https://example.com")
        val paragraphs = "<a:p>${linkRun("Third", "rIdThird", "ppaction://hlinksldjump")}</a:p>" +
            "<a:p>${linkRun("Gone", "rIdGone", "ppaction://hlinksldjump")}</a:p>" +
            "<a:p>${linkRun("Web as jump", "rIdWeb", "ppaction://hlinksldjump")}</a:p>" +
            "<a:p>${linkRun("No relationship", "", "ppaction://hlinksldjump")}</a:p>"
        val slide = threeSlides(TestFiles.textShape("Links", paragraphs), rels, 0)
        val links = TestFiles.body(slide, "Links").paragraphs.map { it.runs.single().link }
        assertNull(links[0]!!.uri)
        assertEquals(2, links[0]!!.slide)
        assertNull(links[1])
        assertNull(links[2])
        assertNull(links[3])
    }

    @Test
    fun jumpActionsAreRelativeToTheSlideTheyAreOn() {
        val actions = listOf("nextslide", "previousslide", "firstslide", "lastslide", "endshow", "nonsense")
        val paragraphs = actions.joinToString("") { "<a:p>${linkRun(it, "", "ppaction://hlinkshowjump?jump=$it")}</a:p>" }
        val shapes = TestFiles.textShape("Jumps", paragraphs)

        fun targets(index: Int): List<Int?> =
            TestFiles.body(threeSlides(shapes, "", index), "Jumps").paragraphs.map { it.runs.single().link?.slide }

        assertEquals(listOf(1, null, 0, 2, null, null), targets(0))
        assertEquals(listOf(2, 0, 0, 2, null, null), targets(1))
        assertEquals(listOf(null, 1, 0, 2, null, null), targets(2))
    }

    @Test
    fun aShapeCanBeALinkItself() {
        val shape = TestFiles.box("Button", 0, 0, 100, 100)
            .replaceFirst("name=\"Button\"/>", "name=\"Button\"><a:hlinkClick r:id=\"rIdWeb\"/></p:cNvPr>")
        val unlinked = TestFiles.box("Plain", 0, 0, 100, 100)
        val slide = TestFiles.oneSlide(shape + unlinked, rels = hyperlinkRel("rIdWeb", "https://example.com/button"))
        assertEquals("https://example.com/button", TestFiles.auto(slide, "Button").link!!.uri)
        assertNull(TestFiles.auto(slide, "Plain").link)
    }

    // ---------------------------------------------------------------- fields

    private fun fieldShape(type: String, cached: String): String =
        TestFiles.textShape("Field", "<a:p><a:fld id=\"{B6F15528-21DE-4FAA-801E-634DDDAF4B2B}\" type=\"$type\"><a:rPr/><a:t>$cached</a:t></a:fld></a:p>")

    @Test
    fun theSlideNumberFieldShowsTheNumberOfItsSlide() {
        val shape = fieldShape("slidenum", "\u2039#\u203A")
        val reader = TestFiles.reader(TestFiles.deck(listOf(TestFiles.slideXml(shape), TestFiles.slideXml(shape))))
        for ((index, expected) in listOf("1", "2").withIndex()) {
            val run = TestFiles.body(reader.slide(index), "Field").paragraphs.single().runs.single()
            assertEquals(expected, run.text)
            assertEquals("slidenum", run.field)
        }
    }

    @Test
    fun theFirstSlideNumberOfThePresentationIsUsed() {
        val shape = fieldShape("slidenum", "x")
        val file = TestFiles.deck(listOf(TestFiles.slideXml(shape), TestFiles.slideXml(shape)), presentationAttrs = " firstSlideNum=\"5\"")
        val reader = TestFiles.reader(file)
        assertEquals("5", TestFiles.body(reader.slide(0), "Field").paragraphs.single().runs.single().text)
        assertEquals("6", TestFiles.body(reader.slide(1), "Field").paragraphs.single().runs.single().text)
    }

    @Test
    fun otherFieldsKeepTheirSavedText() {
        val run = TestFiles.body(TestFiles.oneSlide(fieldShape("datetime1", "12/20/2026")), "Field").paragraphs.single().runs.single()
        assertEquals("12/20/2026", run.text)
        assertEquals("datetime1", run.field)
        // A field with no saved text shows nothing (the slide's text is then empty, so the shape has no text at all).
        val empty = TestFiles.oneSlide(fieldShape("datetime1", "") + TestFiles.textShape("Other", TestFiles.para("Other")))
        assertNull(TestFiles.auto(empty, "Field").text)
    }

    // ---------------------------------------------------------------- colour maps

    @Test
    fun aSlideCanChangeWhichThemeColoursMeanTextAndBackground() {
        val text = TestFiles.textShape("Text", TestFiles.para("X", rPr = """<a:rPr><a:solidFill><a:schemeClr val="tx1"/></a:solidFill></a:rPr>"""))
        val background = """<p:bg><p:bgPr><a:solidFill><a:schemeClr val="bg1"/></a:solidFill><a:effectLst/></p:bgPr></p:bg>"""
        val inverted =
            """<p:clrMapOvr><a:overrideClrMapping bg1="dk1" tx1="lt1" bg2="dk2" tx2="lt2" accent1="accent1" accent2="accent2" accent3="accent3" """ +
                """accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/></p:clrMapOvr>"""
        val standard = """<p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>"""

        fun slideWith(colourMap: String): Slide {
            val xml = TestFiles.slideXml(text).replace("<p:cSld>", "<p:cSld>$background").replace("</p:cSld>", "</p:cSld>$colourMap")
            return TestFiles.reader(TestFiles.deck(listOf(xml))).slide(0)
        }

        for (colourMap in listOf("", standard)) {
            val slide = slideWith(colourMap)
            assertEquals(0xFF000000.toInt(), firstRun(slide, "Text").color)
            assertEquals(0xFFFFFFFF.toInt(), TestFiles.solid(slide.background))
        }
        val slide = slideWith(inverted)
        assertEquals(0xFFFFFFFF.toInt(), firstRun(slide, "Text").color)
        assertEquals(0xFF000000.toInt(), TestFiles.solid(slide.background))
    }
}
