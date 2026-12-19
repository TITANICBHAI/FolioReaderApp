package com.tbtechs.folioreader.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorsTest {
    private fun rgb(hex: Int) = 0xFF000000.toInt() or hex

    private fun assertColor(expected: Int, actual: Int, tolerance: Int = 3) {
        assertTrue(
            "expected %08X but was %08X".format(expected, actual),
            ColorMath.alphaOf(expected) == ColorMath.alphaOf(actual) && ColorMath.distance(expected, actual) <= tolerance,
        )
    }

    private fun resolve(xml: String, theme: Theme = Theme.DEFAULT, map: Map<String, String> = ColorResolver.DEFAULT_MAP, placeholder: Int? = null): Int? =
        ColorResolver(theme, map).resolve(Xml.parse(xml), placeholder)

    private val a = "xmlns:a=\"${TestFiles.NS_A}\""

    @Test
    fun hexColoursAreParsedStrictly() {
        assertEquals(rgb(0xFF8000), ColorMath.parseHex("FF8000"))
        assertEquals(rgb(0x00FF7F), ColorMath.parseHex("#00ff7f"))
        assertEquals(rgb(0x112233), ColorMath.parseHex(" 112233 "))
        assertNull(ColorMath.parseHex("12345"))
        assertNull(ColorMath.parseHex("GGGGGG"))
        assertNull(ColorMath.parseHex("-12345"))
        assertNull(ColorMath.parseHex("+12345"))
        assertNull(ColorMath.parseHex(""))
        assertNull(ColorMath.parseHex(null))
    }

    @Test
    fun channelsAreSplitAndJoined() {
        val c = ColorMath.argb(10, 20, 30, 40)
        assertEquals(10, ColorMath.alphaOf(c))
        assertEquals(20, ColorMath.redOf(c))
        assertEquals(30, ColorMath.greenOf(c))
        assertEquals(40, ColorMath.blueOf(c))
        assertEquals(ColorMath.argb(255, 255, 0, 0), ColorMath.argb(300, 999, -5, 0))
        assertEquals(0x80, ColorMath.alphaOf(ColorMath.withAlpha(rgb(0x123456), 0.5f)))
    }

    @Test
    fun lighteningAndDarkeningReachWhiteAndBlack() {
        assertColor(rgb(0xFFFFFF), ColorMath.lighten(rgb(0x000000), 1f))
        assertColor(rgb(0x4472C4), ColorMath.lighten(rgb(0x4472C4), 0f))
        assertColor(rgb(0x000000), ColorMath.darken(rgb(0xFFFFFF), 1f))
        assertColor(rgb(0xFF8800), ColorMath.darken(rgb(0xFF8800), 0f))
    }

    @Test
    fun tintAndShadeMixInLinearLight() {
        assertEquals(137, ColorMath.redOf(ColorMath.tint(rgb(0x000000), 0.75f)))
        assertEquals(188, ColorMath.redOf(ColorMath.shade(rgb(0xFFFFFF), 0.5f)))
    }

    @Test
    fun lightnessTransformsMatchTheOfficePalette() {
        // The "Lighter 40%", "Darker 25%" and "Lighter 60%" swatches of Office's default theme.
        val lighter40 = resolve("""<a:schemeClr $a val="accent1"><a:lumMod val="60000"/><a:lumOff val="40000"/></a:schemeClr>""")!!
        assertColor(rgb(0x8FAADC), lighter40, 3)
        val darker25 = resolve("""<a:schemeClr $a val="accent1"><a:lumMod val="75000"/></a:schemeClr>""")!!
        assertColor(rgb(0x2F5597), darker25, 3)
        val lighter60 = resolve("""<a:schemeClr $a val="accent2"><a:lumMod val="40000"/><a:lumOff val="60000"/></a:schemeClr>""")!!
        assertColor(rgb(0xF8CBAD), lighter60, 3)
    }

    @Test
    fun alphaTransformsChangeOnlyTransparency() {
        val half = resolve("""<a:srgbClr $a val="FF0000"><a:alpha val="50000"/></a:srgbClr>""")!!
        assertTrue(ColorMath.alphaOf(half) in 127..128)
        assertEquals(255, ColorMath.redOf(half))
        val modulated = resolve("""<a:srgbClr $a val="00FF00"><a:alphaMod val="50000"/></a:srgbClr>""")!!
        assertTrue(ColorMath.alphaOf(modulated) in 127..128)
    }

    @Test
    fun complementInverseAndGrayscale() {
        assertColor(rgb(0x00FFFF), resolve("""<a:srgbClr $a val="FF0000"><a:comp/></a:srgbClr>""")!!, 2)
        assertColor(rgb(0x00FFFF), resolve("""<a:srgbClr $a val="FF0000"><a:inv/></a:srgbClr>""")!!, 2)
        val gray = resolve("""<a:srgbClr $a val="FF0000"><a:gray/></a:srgbClr>""")!!
        assertEquals(ColorMath.redOf(gray), ColorMath.greenOf(gray))
        assertEquals(ColorMath.redOf(gray), ColorMath.blueOf(gray))
        assertTrue(ColorMath.redOf(gray) in 75..77)
    }

    @Test
    fun colourElementsOfEveryKindAreResolved() {
        assertEquals(rgb(0x123456), resolve("""<a:srgbClr $a val="123456"/>"""))
        assertEquals(rgb(0xFF0000), resolve("""<a:prstClr $a val="red"/>"""))
        assertEquals(rgb(0x00008B), resolve("""<a:prstClr $a val="dkBlue"/>"""))
        assertEquals(rgb(0x000000), resolve("""<a:prstClr $a val="notAColour"/>"""))
        assertColor(rgb(0xFF0000), resolve("""<a:hslClr $a hue="0" sat="100000" lum="50000"/>""")!!, 1)
        assertColor(rgb(0xFF0000), resolve("""<a:scrgbClr $a r="100000" g="0" b="0"/>""")!!, 1)
        assertEquals(rgb(0xF0F0F0), resolve("""<a:sysClr $a val="btnFace"/>"""))
        assertEquals(rgb(0x123456), resolve("""<a:sysClr $a val="windowText" lastClr="123456"/>"""))
        assertNull(resolve("""<a:notAColour $a val="1"/>"""))
        assertNull(resolve("""<a:srgbClr $a val="nothex"/>"""))
    }

    @Test
    fun schemeColoursFollowTheColourMap() {
        assertEquals(rgb(0x000000), resolve("""<a:schemeClr $a val="tx1"/>"""))
        assertEquals(rgb(0xFFFFFF), resolve("""<a:schemeClr $a val="bg1"/>"""))
        val dark = ColorResolver.DEFAULT_MAP + mapOf("bg1" to "dk1", "tx1" to "lt1")
        assertEquals(rgb(0x000000), resolve("""<a:schemeClr $a val="bg1"/>""", map = dark))
        assertEquals(rgb(0xFFFFFF), resolve("""<a:schemeClr $a val="tx1"/>""", map = dark))
        assertEquals(rgb(0x4472C4), resolve("""<a:schemeClr $a val="accent1"/>"""))
        assertNull(resolve("""<a:schemeClr $a val="nothing"/>"""))
        assertEquals(0xFF336699.toInt(), resolve("""<a:schemeClr $a val="phClr"/>""", placeholder = 0xFF336699.toInt()))
        assertNull(resolve("""<a:schemeClr $a val="phClr"/>"""))
    }

    @Test
    fun clrMapElementsAreReadAndOverridesReplaceTheMap() {
        val map = ColorResolver.readMap(Xml.parse("""<p:clrMap xmlns:p="x" bg1="dk1" tx1="lt1" bg2="dk2" tx2="lt2"/>"""))
        assertNotNull(map)
        assertEquals("dk1", map!!["bg1"])
        assertNull(ColorResolver.readMap(Xml.parse("""<p:clrMap xmlns:p="x" unrelated="1"/>""")))
        assertNull(ColorResolver.readMap(null))
        val base = ColorResolver(Theme.DEFAULT, ColorResolver.DEFAULT_MAP)
        assertTrue(base.withMap(null) === base)
        assertTrue(base.withMap(emptyMap()) === base)
        val swapped = base.withMap(map)
        assertEquals(rgb(0x000000), swapped.resolve(Xml.parse("""<a:schemeClr $a val="bg1"/>""")))
    }

    @Test
    fun childColoursComeFromTheFirstColourElement() {
        val fill = Xml.parse("""<a:solidFill $a><a:srgbClr val="123456"/></a:solidFill>""")
        assertEquals(rgb(0x123456), ColorResolver(Theme.DEFAULT, ColorResolver.DEFAULT_MAP).resolveChild(fill))
        assertNull(ColorResolver(Theme.DEFAULT, ColorResolver.DEFAULT_MAP).resolveChild(Xml.parse("""<a:solidFill $a/>""")))
        assertNull(ColorResolver(Theme.DEFAULT, ColorResolver.DEFAULT_MAP).resolveChild(null))
    }

    @Test
    fun themesAreReadWithDefaultsFillingTheGaps() {
        val xml = """
            <a:theme $a name="T"><a:themeElements>
              <a:clrScheme name="x">
                <a:dk1><a:sysClr val="windowText" lastClr="000000"/></a:dk1>
                <a:lt1><a:srgbClr val="FFFFFF"/></a:lt1>
                <a:accent1><a:srgbClr val="FF0000"/></a:accent1>
              </a:clrScheme>
              <a:fontScheme name="f">
                <a:majorFont><a:latin typeface="Georgia"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont>
                <a:minorFont><a:latin typeface="Verdana"/><a:ea typeface="MS Gothic"/><a:cs typeface=""/></a:minorFont>
              </a:fontScheme>
            </a:themeElements></a:theme>
        """.trimIndent()
        val theme = Theme.parse(Xml.parse(xml))
        assertEquals(rgb(0xFF0000), theme.color("accent1"))
        assertEquals(rgb(0xED7D31), theme.color("accent2"))
        assertEquals("Georgia", theme.major.latin)
        assertEquals("Georgia", theme.font("+mj-lt"))
        assertEquals("Verdana", theme.font("+mn-lt"))
        assertEquals("MS Gothic", theme.font("+mn-ea"))
        assertEquals("Verdana", theme.font("+mn-cs"))
        assertEquals("Arial", theme.font("Arial"))
        assertNull(theme.font(null))
        assertNull(theme.font(""))
        assertTrue(Theme.parse(Xml.parse("""<a:theme $a/>""")) === Theme.DEFAULT)
    }

    @Test
    fun luminanceOrdersBlackAndWhite() {
        assertEquals(0f, ColorMath.luminance(rgb(0x000000)), 1e-6f)
        assertEquals(1f, ColorMath.luminance(rgb(0xFFFFFF)), 1e-3f)
        assertTrue(ColorMath.luminance(rgb(0x00FF00)) > ColorMath.luminance(rgb(0xFF0000)))
    }

    @Test
    fun lightnessCanBeAdjustedByAnAmount() {
        val lighter = ColorMath.adjustLightness(rgb(0x808080), 0.25f)
        assertTrue(ColorMath.redOf(lighter) in 190..194)
        assertEquals(rgb(0xFFFFFF), ColorMath.adjustLightness(rgb(0xF0F0F0), 0.5f))
        assertEquals(rgb(0x000000), ColorMath.adjustLightness(rgb(0x101010), -0.5f))
    }

    @Test
    fun hslBuildsPrimaryColours() {
        assertEquals(rgb(0x00FF00), ColorMath.hsl(120f, 1f, 0.5f))
        assertEquals(rgb(0x0000FF), ColorMath.hsl(240f, 1f, 0.5f))
        assertEquals(rgb(0x808080), ColorMath.hsl(77f, 0f, 0.5f))
    }
}
