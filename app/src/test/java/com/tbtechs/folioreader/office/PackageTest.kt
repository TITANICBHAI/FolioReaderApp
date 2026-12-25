package com.tbtechs.folioreader.office

import java.io.File
import java.io.IOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageTest {
    private val rel = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
    private val relsNs = "http://schemas.openxmlformats.org/package/2006/relationships"

    private fun tempFile(suffix: String): File {
        val file = File.createTempFile("folio-test-", suffix)
        file.deleteOnExit()
        return file
    }

    private fun ownRelationships(vararg entries: String): ByteArray =
        """<Relationships xmlns="$relsNs">${entries.joinToString("")}</Relationships>""".toByteArray()

    // --- Names and targets ---

    @Test
    fun relativeTargetsAreResolvedAgainstTheirSourcePart() {
        assertEquals("ppt/media/image1.png", OpcPackage.resolve("ppt/slides/slide1.xml", "../media/image1.png"))
        assertEquals("ppt/slides/slide2.xml", OpcPackage.resolve("ppt/slides/slide1.xml", "slide2.xml"))
        assertEquals("ppt/slides/slide2.xml", OpcPackage.resolve("ppt/slides/slide1.xml", "./slide2.xml"))
        assertEquals("slides/s.xml", OpcPackage.resolve("presentation.xml", "slides/s.xml"))
        assertEquals("ppt/presentation.xml", OpcPackage.resolve("", "ppt/presentation.xml"))
    }

    @Test
    fun absoluteTargetsStartAtTheRootOfThePackage() {
        assertEquals("ppt/media/image1.png", OpcPackage.resolve("ppt/slides/slide1.xml", "/ppt/media/image1.png"))
    }

    @Test
    fun backslashesInTargetsAreSlashes() {
        assertEquals("ppt/media/image1.png", OpcPackage.resolve("ppt/slides/slide1.xml", "..\\media\\image1.png"))
    }

    @Test
    fun targetsCannotClimbOutOfThePackage() {
        assertEquals("x.png", OpcPackage.resolve("ppt/slides/slide1.xml", "../../../../x.png"))
    }

    @Test
    fun resolvingKeepsTheCaseOfTheTargetAndSkipsEmptySegments() {
        assertEquals("ppt/Media/Image1.PNG", OpcPackage.resolve("ppt/slides/slide1.xml", "../Media/Image1.PNG"))
        assertEquals("ppt/media/a.png", OpcPackage.resolve("ppt/slides/slide1.xml", "..//media///a.png"))
    }

    @Test
    fun namesAreNormalized() {
        assertEquals("ppt/slides/slide1.xml", OpcPackage.normalize("/PPT\\Slides\\Slide1.XML"))
        assertEquals("a/b", OpcPackage.normalize("//A/B"))
        assertEquals("", OpcPackage.normalize(""))
        assertEquals("", OpcPackage.normalize("/"))
    }

    // --- Opening ---

    @Test
    fun partsAreFoundWhateverTheCaseOrTheSlashes() {
        val file = TestFiles.zip(linkedMapOf("Ppt/Slides/Slide1.XML" to "<a/>".toByteArray()))
        OpcPackage.open(file).use { pkg ->
            assertTrue(pkg.has("ppt/slides/slide1.xml"))
            assertTrue(pkg.has("PPT/SLIDES/SLIDE1.XML"))
            assertTrue(pkg.has("/ppt/slides/slide1.xml"))
            assertTrue(pkg.has("ppt\\slides\\slide1.xml"))
            assertFalse(pkg.has("ppt/slides/slide2.xml"))
            assertEquals("a", pkg.xml("ppt/slides/slide1.xml")!!.name)
            assertNull(pkg.xml("ppt/slides/slide2.xml"))
        }
    }

    @Test
    fun percentEncodedNamesAreFound() {
        val file = TestFiles.zip(
            linkedMapOf(
                "ppt/media/my image.png" to byteArrayOf(1),
                "ppt/media/a+b.png" to byteArrayOf(2),
                "ppt/media/100%.png" to byteArrayOf(3),
            ),
        )
        OpcPackage.open(file).use { pkg ->
            assertTrue(pkg.has("ppt/media/my%20image.png"))
            assertTrue(pkg.has("ppt/media/a+b.png"))
            assertTrue(pkg.has("ppt/media/a%2Bb.png"))
            assertTrue(pkg.has("ppt/media/100%.png"))
            assertFalse(pkg.has("ppt/media/100%25x.png"))
            // A broken escape is simply a name that is not there.
            assertFalse(pkg.has("ppt/media/%zz.png"))
        }
    }

    @Test
    fun directoriesAreNotParts() {
        val file = TestFiles.zip(
            linkedMapOf("ppt/" to ByteArray(0), "ppt/A.xml" to "<a/>".toByteArray(), "B.xml" to "<b/>".toByteArray()),
        )
        OpcPackage.open(file).use { pkg ->
            assertEquals(2, pkg.entryCount)
            assertEquals(setOf("ppt/a.xml", "b.xml"), pkg.names())
        }
    }

    @Test
    fun anArchiveWithoutPartsIsEmpty() {
        val onlyFolders = TestFiles.zip(linkedMapOf("ppt/" to ByteArray(0), "ppt/slides/" to ByteArray(0)))
        val folders = assertThrows(OpcException::class.java) { OpcPackage.open(onlyFolders) }
        assertEquals("This file is empty.", folders.message)

        // A zip file that is nothing but its end marker.
        val bare = tempFile(".zip")
        bare.writeBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06) + ByteArray(18))
        val none = assertThrows(IOException::class.java) { OpcPackage.open(bare) }
        assertTrue(none.message.orEmpty(), none.message.orEmpty().contains("empty"))
    }

    @Test
    fun filesThatAreNotArchivesAreRefused() {
        val text = tempFile(".pptx")
        text.writeText("This is plain text, not a presentation.")
        assertThrows(IOException::class.java) { OpcPackage.open(text) }

        val zeroBytes = tempFile(".pptx")
        assertThrows(IOException::class.java) { OpcPackage.open(zeroBytes) }

        assertThrows(IOException::class.java) { OpcPackage.open(File("/nonexistent-folder/folio-test.pptx")) }
    }

    @Test
    fun aTruncatedArchiveIsRefused() {
        val bytes = TestFiles.deck(listOf(TestFiles.slideXml(""))).readBytes()
        val cut = tempFile(".pptx")
        cut.writeBytes(bytes.copyOf(bytes.size - 30))
        assertThrows(IOException::class.java) { OpcPackage.open(cut) }
    }

    @Test
    fun anArchiveWithTooManyPartsIsRefused() {
        val entries = LinkedHashMap<String, ByteArray>()
        for (i in 0..30000) entries["p$i"] = ByteArray(0)
        val e = assertThrows(OpcException::class.java) { OpcPackage.open(TestFiles.zip(entries)) }
        assertEquals("This file has too many parts.", e.message)
    }

    @Test
    fun closingTwiceIsHarmless() {
        val pkg = OpcPackage.open(TestFiles.zip(linkedMapOf("a.xml" to "<a/>".toByteArray())))
        pkg.close()
        pkg.close()
    }

    // --- Reading parts ---

    @Test
    fun partsAreReadWithinTheLimit() {
        val data = ByteArray(10) { it.toByte() }
        val file = TestFiles.zip(linkedMapOf("ppt/media/a.bin" to data, "empty.bin" to ByteArray(0)))
        OpcPackage.open(file).use { pkg ->
            assertArrayEquals(data, pkg.bytes("ppt/media/a.bin"))
            assertArrayEquals(data, pkg.bytes("ppt/media/a.bin", 10))
            val tooBig = assertThrows(OpcException::class.java) { pkg.bytes("ppt/media/a.bin", 9) }
            assertEquals("This file contains a part that is too large to open.", tooBig.message)
            assertEquals(0, pkg.bytes("empty.bin")!!.size)
            assertNull(pkg.bytes("missing.bin"))
            assertEquals(10L, pkg.sizeOf("ppt/media/a.bin"))
            assertEquals(0L, pkg.sizeOf("empty.bin"))
            assertEquals(-1L, pkg.sizeOf("missing.bin"))
        }
    }

    @Test
    fun theRealSizeCountsEvenWhenTheFileUnderstatesIt() {
        // One megabyte of zeros packs into about a kilobyte, so a file can claim a small size and still blow up.
        val file = TestFiles.zip(linkedMapOf("ppt/media/big.bin" to ByteArray(1 shl 20)))
        val bytes = file.readBytes()
        var header = -1
        for (i in bytes.size - 4 downTo 0) {
            if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4B.toByte() && bytes[i + 2] == 0x01.toByte() && bytes[i + 3] == 0x02.toByte()) {
                header = i
                break
            }
        }
        assertTrue("central directory not found", header >= 0)
        // The uncompressed size is the four bytes at offset 24 of the central directory header.
        bytes[header + 24] = 16
        bytes[header + 25] = 0
        bytes[header + 26] = 0
        bytes[header + 27] = 0
        file.writeBytes(bytes)
        OpcPackage.open(file).use { pkg ->
            assertEquals(16L, pkg.sizeOf("ppt/media/big.bin"))
            val e = assertThrows(OpcException::class.java) { pkg.bytes("ppt/media/big.bin", 4096) }
            assertEquals("This file contains a part that is too large to open.", e.message)
        }
    }

    @Test
    fun aStreamOverAPartGivesItsBytes() {
        val data = ByteArray(5000) { (it * 7).toByte() }
        val file = TestFiles.zip(linkedMapOf("ppt/media/a.bin" to data))
        OpcPackage.open(file).use { pkg ->
            assertArrayEquals(data, pkg.stream("PPT/Media/A.bin")!!.use { it.readBytes() })
            assertNull(pkg.stream("missing.bin"))
        }
    }

    // --- Relationships ---

    @Test
    fun relationshipsAreResolvedAndTyped() {
        val extra =
            """<Relationship Id="rId1" Type="$rel/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>""" +
                """<Relationship Id="rId2" Type="$rel/image" Target="../media/image1.png"/>""" +
                """<Relationship Id="rId3" Type="$rel/hyperlink" Target="https://example.com/a?x=1&amp;y=2" TargetMode="External"/>""" +
                """<Relationship Id="rId4" Type="$rel/hyperlink" Target="mailto:a@b.c" TargetMode="external"/>""" +
                """<Relationship Type="$rel/image" Target="../media/no-id.png"/>""" +
                """<Relationship Id="rId5" Type="$rel/image"/>"""
        val file = TestFiles.deck(listOf(TestFiles.slideXml("")), slideRels = mapOf(1 to extra))
        OpcPackage.open(file).use { pkg ->
            val rels = pkg.relationships("ppt/slides/slide1.xml")
            // The two entries without an Id or without a Target are left out.
            assertEquals(4, rels.all.size)

            val layout = rels["rId1"]!!
            assertEquals("ppt/slideLayouts/slideLayout1.xml", layout.target)
            assertEquals("slideLayout", layout.kind)
            assertFalse(layout.external)

            assertEquals("ppt/media/image1.png", rels["rId2"]!!.target)
            assertEquals("image", rels["rId2"]!!.kind)

            val link = rels["rId3"]!!
            assertTrue(link.external)
            assertEquals("https://example.com/a?x=1&y=2", link.target)
            assertTrue(rels["rId4"]!!.external)
            assertEquals("mailto:a@b.c", rels["rId4"]!!.target)

            assertNull(rels["rId5"])
            assertNull(rels[null])
            assertNull(rels["nothing"])
            assertEquals(listOf("rId2"), rels.ofKind("image").map { it.id })
            assertEquals("rId3", rels.first("hyperlink")!!.id)
            assertNull(rels.first("chart"))
        }
    }

    @Test
    fun relationshipsOfThePackageAndOfThePresentation() {
        val file = TestFiles.deck(listOf(TestFiles.slideXml(""), TestFiles.slideXml(""), TestFiles.slideXml("")))
        OpcPackage.open(file).use { pkg ->
            assertEquals("ppt/presentation.xml", pkg.relationships("").first("officeDocument")!!.target)
            assertEquals("ppt/presentation.xml", pkg.mainPart())
            val rels = pkg.relationships("ppt/presentation.xml")
            assertEquals("ppt/slideMasters/slideMaster1.xml", rels.first("slideMaster")!!.target)
            assertEquals(
                listOf("ppt/slides/slide1.xml", "ppt/slides/slide2.xml", "ppt/slides/slide3.xml"),
                rels.ofKind("slide").map { it.target },
            )
        }
    }

    @Test
    fun aPartWithoutRelationshipsHasNone() {
        val file = TestFiles.deck(listOf(TestFiles.slideXml("")))
        OpcPackage.open(file).use { pkg ->
            assertTrue(pkg.relationships("ppt/slideMasters/slideMaster1.xml").all.isEmpty())
            assertTrue(pkg.relationships("ppt/does-not-exist.xml").all.isEmpty())
        }
    }

    @Test
    fun relationshipsAreReadOnlyOnce() {
        val file = TestFiles.deck(listOf(TestFiles.slideXml("")))
        OpcPackage.open(file).use { pkg ->
            val first = pkg.relationships("ppt/presentation.xml")
            assertTrue(first.all.isNotEmpty())
            assertSame(first, pkg.relationships("ppt/presentation.xml"))
        }
    }

    @Test
    fun damagedRelationshipsCountAsNone() {
        val file = TestFiles.deck(
            listOf(TestFiles.slideXml("")),
            extraParts = mapOf("ppt/slides/_rels/slide1.xml.rels" to "this is not xml at all".toByteArray()),
        )
        OpcPackage.open(file).use { pkg ->
            assertTrue(pkg.relationships("ppt/slides/slide1.xml").all.isEmpty())
        }
    }

    // --- The main part ---

    @Test
    fun theMainPartFallsBackToTheUsualNames() {
        val presentation = TestFiles.zip(linkedMapOf("ppt/presentation.xml" to "<p/>".toByteArray()))
        OpcPackage.open(presentation).use { assertEquals("ppt/presentation.xml", it.mainPart()) }

        val word = TestFiles.zip(linkedMapOf("word/document.xml" to "<d/>".toByteArray()))
        OpcPackage.open(word).use { assertEquals("word/document.xml", it.mainPart()) }

        val sheet = TestFiles.zip(linkedMapOf("xl/workbook.xml" to "<w/>".toByteArray()))
        OpcPackage.open(sheet).use { assertEquals("xl/workbook.xml", it.mainPart()) }

        val other = TestFiles.zip(linkedMapOf("readme.txt" to "hello".toByteArray()))
        OpcPackage.open(other).use { assertNull(it.mainPart()) }
    }

    @Test
    fun theMainPartNamedByThePackageWinsWhenItExists() {
        fun main(target: String) = ownRelationships("""<Relationship Id="rId1" Type="$rel/officeDocument" Target="$target"/>""")

        val named = TestFiles.zip(
            linkedMapOf(
                "_rels/.rels" to main("word/main.xml"),
                "word/main.xml" to "<d/>".toByteArray(),
                "ppt/presentation.xml" to "<p/>".toByteArray(),
            ),
        )
        OpcPackage.open(named).use { assertEquals("word/main.xml", it.mainPart()) }

        val absolute = TestFiles.zip(
            linkedMapOf("_rels/.rels" to main("/ppt/presentation.xml"), "ppt/presentation.xml" to "<p/>".toByteArray()),
        )
        OpcPackage.open(absolute).use { assertEquals("ppt/presentation.xml", it.mainPart()) }

        // Named but missing: the usual names are tried instead.
        val dangling = TestFiles.zip(
            linkedMapOf("_rels/.rels" to main("ppt/gone.xml"), "ppt/presentation.xml" to "<p/>".toByteArray()),
        )
        OpcPackage.open(dangling).use { assertEquals("ppt/presentation.xml", it.mainPart()) }
    }
}
