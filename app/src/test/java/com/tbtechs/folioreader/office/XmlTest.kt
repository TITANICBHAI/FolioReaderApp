package com.tbtechs.folioreader.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class XmlTest {
    @Test
    fun namesAreLocalAndNamespacesAreResolved() {
        val root = Xml.parse("""<a:root xmlns:a="urn:one" xmlns="urn:two"><a:child a:x="1" y="2"/><plain/></a:root>""")
        assertEquals("root", root.name)
        assertEquals("urn:one", root.ns)
        val child = root.child("child")!!
        assertEquals("urn:one", child.ns)
        assertEquals("1", child.attr("x"))
        assertEquals("2", child.attr("y"))
        assertEquals("urn:two", root.child("plain")!!.ns)
    }

    @Test
    fun namespaceDeclarationsEndWithTheirElement() {
        val root = Xml.parse("""<r><a xmlns:p="urn:inner"><p:x/></a><p:y/></r>""")
        assertEquals("urn:inner", root.child("a")!!.child("x")!!.ns)
        assertEquals("", root.child("y")!!.ns)
    }

    @Test
    fun relationshipAttributesStayApartFromPlainOnes() {
        val root = Xml.parse("""<p xmlns:r="${Xml.REL_NS}" xmlns:q="urn:other" r:id="rId7" id="3" q:id="9"/>""")
        assertEquals("rId7", root.attr("r:id"))
        assertEquals("3", root.attr("id"))
    }

    @Test
    fun entitiesAreDecodedAndUnknownOnesAreKept() {
        val root = Xml.parse("<t>a &amp; b &lt;c&gt; &quot;d&quot; &apos;e&apos; &#65;&#x42; &unknown; &#xD800; tail &</t>")
        assertEquals("a & b <c> \"d\" 'e' AB &unknown; &#xD800; tail &", root.text)
    }

    // Reading once took time with the square of the size: this took well over ten seconds, not under one.
    @Test(timeout = 10_000)
    fun aLargeFileWithoutAmpersandsIsReadQuickly() {
        val xml = "<a>" + "<b x=\"1\">t</b>".repeat(400_000) + "</a>"
        assertEquals(400_000, Xml.parse(xml).children.size)
    }

    @Test
    fun anEscapedEntityIsNotDecodedTwice() {
        assertEquals("&lt;", Xml.parse("<t>&amp;lt;</t>").text)
    }

    @Test
    fun attributesMayUseEitherQuoteAndEntities() {
        val root = Xml.parse("<e a='1' b = \"x &amp; y\" c=\"it's\" d='say \"hi\"'/>")
        assertEquals("1", root.attr("a"))
        assertEquals("x & y", root.attr("b"))
        assertEquals("it's", root.attr("c"))
        assertEquals("say \"hi\"", root.attr("d"))
    }

    @Test
    fun cdataIsTakenLiterally() {
        assertEquals("1<b>&amp;</b>2", Xml.parse("<t>1<![CDATA[<b>&amp;</b>]]>2</t>").text)
    }

    @Test
    fun commentsAndInstructionsAreSkipped() {
        val root = Xml.parse("""<?xml version="1.0"?><!-- a <b> comment --><r><!-- inner --><?pi data?><c/>x</r>""")
        assertEquals("r", root.name)
        assertEquals(1, root.children.size)
    }

    @Test
    fun whitespaceInTextIsKept() {
        assertEquals("  two  spaces ", Xml.parse("""<t xml:space="preserve">  two  spaces </t>""").text)
    }

    @Test
    fun aDocumentTypeIsIgnoredAndEntitiesAreNeverExpanded() {
        val bomb = "<!DOCTYPE lolz [<!ENTITY lol \"lol\"><!ENTITY lol2 \"&lol;&lol;&lol;\">]><lolz>&lol2;</lolz>"
        assertEquals("&lol2;", Xml.parse(bomb).text)
        val external = """<!DOCTYPE x SYSTEM "http://example.invalid/x.dtd"><x>ok</x>"""
        assertEquals("ok", Xml.parse(external).text)
    }

    @Test
    fun readsByteOrderMarksAndDeclaredEncodings() {
        val text = "<t>caf\u00e9</t>"
        val utf8 = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(Charsets.UTF_8)
        val utf16le = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val utf16be = byteArrayOf(0xFE.toByte(), 0xFF.toByte()) + text.toByteArray(Charsets.UTF_16BE)
        assertEquals("caf\u00e9", Xml.parse(utf8).text)
        assertEquals("caf\u00e9", Xml.parse(utf16le).text)
        assertEquals("caf\u00e9", Xml.parse(utf16be).text)
        val latin = "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?><t>caf\u00e9</t>".toByteArray(Charsets.ISO_8859_1)
        assertEquals("caf\u00e9", Xml.parse(latin).text)
        assertEquals("ok", Xml.parse("""<?xml version="1.0" encoding="klingon"?><t>ok</t>""".toByteArray()).text)
    }

    @Test
    fun aTruncatedFileKeepsWhatCameBeforeTheCut() {
        val text = Xml.parse("<a><b>one</b><c>tw")
        assertEquals("one", text.child("b")!!.text)
        assertEquals("tw", text.child("c")!!.text)
        val tag = Xml.parse("""<a><b>one</b><c att="1""")
        assertEquals("one", tag.child("b")!!.text)
        assertNull(tag.child("c"))
        assertEquals("kept", Xml.parse("<a><b>kept</b><!-- never closed").child("b")!!.text)
    }

    @Test
    fun mismatchedEndTagsDoNotStopTheReader() {
        val root = Xml.parse("<a><b>x</a>")
        assertEquals("x", root.child("b")!!.text)
    }

    @Test
    fun nothingAfterTheRootElementIsRead() {
        val root = Xml.parse("<a>1</a><b>2</b>")
        assertEquals("a", root.name)
        assertEquals("1", root.text)
    }

    @Test
    fun malformedInputIsReportedAsAnXmlException() {
        for (bad in listOf("", "   ", "no markup", "<a b=c/>", "<>", "</a>", "<!-- never closed", "<![CDATA[x")) {
            try {
                Xml.parse(bad)
                fail("Accepted: $bad")
            } catch (expected: XmlException) {
                // This is what the reader is supposed to say.
            }
        }
    }

    @Test
    fun deeplyNestedInputIsRefused() {
        fun nested(depth: Int) = "<a>".repeat(depth) + "</a>".repeat(depth)
        Xml.parse(nested(120))
        try {
            Xml.parse(nested(121))
            fail("Accepted 121 levels")
        } catch (expected: XmlException) {
            assertTrue(expected.message!!.contains("deeply"))
        }
    }

    @Test
    fun numbersAreReadLeniently() {
        val e = Xml.parse("""<e i="12" f="1.5" d="3.9" big="9999999999" t="true" o="off" bad="x" nan="NaN" inf="1e999"/>""")
        assertEquals(12, e.int("i"))
        assertEquals(3, e.int("d"))
        assertEquals(9999999999L, e.long("big"))
        assertEquals(1.5f, e.float("f")!!, 0f)
        assertEquals(3.9, e.double("d")!!, 1e-9)
        assertNull(e.int("bad"))
        assertNull(e.int("missing"))
        assertNull(e.double("nan"))
        assertNull(e.double("inf"))
        assertNull(e.float("nan"))
        assertNull(e.int("nan"))
        assertNull(e.long("inf"))
    }

    @Test
    fun booleansUseTheOfficeSpellings() {
        val e = Xml.parse("""<e t="true" o="off" one="1" bad="x"/>""")
        assertTrue(e.bool("t"))
        assertTrue(e.bool("one"))
        assertFalse(e.bool("o", true))
        assertTrue(e.bool("bad", true))
        assertFalse(e.bool("missing"))
    }

    @Test
    fun allTextJoinsTextInDocumentOrder() {
        assertEquals("xyz", Xml.parse("<a><b>x</b><c><d>y</d><e>z</e></c></a>").allText())
    }

    @Test
    fun pathAndDescendantsFindTheFirstMatch() {
        val root = Xml.parse("""<a><b><c><d id="1"/></c></b><d id="2"/></a>""")
        assertEquals("1", root.path("b", "c", "d")!!.attr("id"))
        assertNull(root.path("b", "x"))
        assertEquals("1", root.firstDescendant("d")!!.attr("id"))
        assertEquals(1, root.all("d").size)
        assertEquals("2", root.all("d")[0].attr("id"))
    }
}
