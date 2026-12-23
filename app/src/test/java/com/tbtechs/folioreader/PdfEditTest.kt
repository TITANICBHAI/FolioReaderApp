package com.tbtechs.folioreader

import com.tbtechs.folioreader.pdfkit.NumberFormat
import com.tbtechs.folioreader.pdfkit.NumberPlace
import com.tbtechs.folioreader.pdfkit.NumberStyle
import com.tbtechs.folioreader.pdfkit.PdfEncryption
import com.tbtechs.folioreader.pdfkit.PdfLimits
import com.tbtechs.folioreader.pdfkit.PdfReader
import com.tbtechs.folioreader.pdfkit.PdfStream
import com.tbtechs.folioreader.pdfkit.PdfWriter
import com.tbtechs.folioreader.pdfkit.Placement
import com.tbtechs.folioreader.pdfkit.addPicture
import com.tbtechs.folioreader.pdfkit.numberPages
import com.tbtechs.folioreader.pdfkit.pages
import com.tbtechs.folioreader.pdfkit.shownHeight
import com.tbtechs.folioreader.pdfkit.shownMatrix
import com.tbtechs.folioreader.pdfkit.shownWidth
import com.tbtechs.folioreader.pdfkit.stampPicture
import com.tbtechs.folioreader.tools.PageRanges
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

class PdfEditTest {
    private fun latin(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** Two pages that share their resources: the first upright, the second turned a quarter. */
    private fun sample(): ByteArray {
        val content = "BT /F1 24 Tf 40 500 Td (Hello) Tj ET"
        val objects = listOf(
            "<</Type/Catalog/Pages 2 0 R>>",
            "<</Type/Pages/Kids[3 0 R 4 0 R]/Count 2/MediaBox[0 0 612 792]/Resources 6 0 R>>",
            "<</Type/Page/Parent 2 0 R/Contents 5 0 R>>",
            "<</Type/Page/Parent 2 0 R/Contents[5 0 R]/Rotate 90>>",
            "<</Length ${content.length}>>\nstream\n$content\nendstream",
            "<</Font<</F1 7 0 R>>>>",
            "<</Type/Font/Subtype/Type1/BaseFont/Helvetica>>",
        )
        val out = ByteArrayOutputStream()
        fun text(value: String) = out.write(latin(value))
        text("%PDF-1.7\n")
        val offsets = objects.mapIndexed { index, body ->
            val at = out.size()
            text("${index + 1} 0 obj\n$body\nendobj\n")
            at
        }
        val table = out.size()
        text("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) text(offset.toString().padStart(10, '0') + " 00000 n \n")
        text("trailer\n<</Size ${objects.size + 1}/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        return out.toByteArray()
    }

    /** Where files are left for the build to check with another program; "protected-" ones open with "secret". */
    private fun keep(name: String, bytes: ByteArray) {
        val folder = File("build/pdfkit-test").apply { mkdirs() }
        File(folder, name).writeBytes(bytes)
    }

    private fun written(reader: PdfReader, compact: Boolean = true, encryption: PdfEncryption? = null): ByteArray =
        ByteArrayOutputStream().also { PdfWriter(reader, compact, encryption).write(it) }.toByteArray()

    /** Everything a page draws, in order, as text. */
    private fun drawing(reader: PdfReader, page: Int): String {
        val contents = reader.pages()[page].dictionary["Contents"]
        val parts = reader.itemsOf(contents) ?: listOf(contents!!)
        return parts.joinToString("") { part ->
            String(reader.decoded(reader.resolve(part) as PdfStream)!!, Charsets.ISO_8859_1)
        }
    }

    // A file made by qpdf with AES-256 and the passwords "secret" and "owner-pass".
    private val u = hex(
        "00fcd0a7398178b68420663d4bd52b81aeee70388138d26e464d2bfda9ffa7bd03cdd2462e8fc6969434eb9f2de58e3c",
    )
    private val o = hex(
        "cd79117a63cac5cad5971345835f769365bae9a15c36acc3386b87ed1324b341793c5225b4d094c2dc34eb8a6e5efffc",
    )

    @Test
    fun thePasswordHashAgreesWithAFileFromAnotherProgram() {
        val none = ByteArray(0)
        assertArrayEquals(
            u.copyOfRange(0, 32),
            PdfEncryption.hash(latin("secret"), u.copyOfRange(32, 40), none),
        )
        assertArrayEquals(
            o.copyOfRange(0, 32),
            PdfEncryption.hash(latin("owner-pass"), o.copyOfRange(32, 40), u),
        )
    }

    @Test
    fun limitsBecomeThePermissionNumber() {
        assertEquals(-4, PdfLimits().permissions)
        val none = PdfLimits(printing = false, copying = false, changing = false).permissions
        assertEquals(0, none and (1 shl 2 or (1 shl 3) or (1 shl 4) or (1 shl 10) or (1 shl 11)))
        assertEquals(0, none and 3)
        assertTrue(none and (1 shl 9) != 0)
        assertTrue(PdfLimits(printing = false).permissions and (1 shl 4) != 0)
    }

    @Test
    fun aProtectedFileHidesItsText() {
        for (compact in listOf(true, false)) {
            val encryption = PdfEncryption.create("secret", "other", PdfLimits(copying = false))
            val bytes = written(PdfReader.read(sample()), compact, encryption)
            val text = String(bytes, Charsets.ISO_8859_1)
            assertTrue("no encryption dictionary", "/Encrypt " in text)
            assertTrue("no identifier", "/ID" in text)
            assertTrue("the page's words can be read", "(Hello)" !in text)
            keep(if (compact) "protected-compact.pdf" else "protected-plain.pdf", bytes)
        }
    }

    @Test
    fun pageNumbersAreDrawnOverEachPageAndLeaveTheOthersAlone() {
        val reader = PdfReader.read(sample())
        reader.numberPages(intArrayOf(0, 1), NumberStyle(format = NumberFormat.PAGE_OF_TOTAL, start = 4))
        val again = PdfReader.read(written(reader))
        assertTrue("(Page 4 of 5) Tj" in drawing(again, 0))
        assertTrue("(Page 5 of 5) Tj" in drawing(again, 1))
        assertTrue("the page's own drawing is gone", "(Hello) Tj" in drawing(again, 1))
        // The shared resources were copied, so each page has the original font and one new one.
        for (page in again.pages()) {
            assertEquals(setOf("F1", "Folio1"), again.dictionaryOf(page.resources["Font"])!!.entries.keys)
        }
        keep("numbered.pdf", written(reader))
    }

    @Test
    fun aTurnedPageIsNumberedTheWayItIsShown() {
        val reader = PdfReader.read(sample())
        val turned = reader.pages()[1]
        assertEquals(792.0, turned.shownWidth, 0.001)
        assertEquals(612.0, turned.shownHeight, 0.001)
        assertArrayEquals(doubleArrayOf(0.0, 1.0, -1.0, 0.0, 612.0, 0.0), turned.shownMatrix(), 0.001)
        reader.numberPages(intArrayOf(1), NumberStyle(place = NumberPlace.BOTTOM_LEFT, margin = 30))
        val again = PdfReader.read(written(reader))
        assertTrue("0 1 -1 0 612 0 cm" in drawing(again, 1))
        assertTrue("30 30 Td (1) Tj" in drawing(again, 1))
        assertTrue("Tj" !in drawing(again, 0).substringAfter("(Hello) Tj"))
    }

    @Test
    fun aPictureIsStampedWithItsSeeThroughParts() {
        val reader = PdfReader.read(sample())
        val picture = reader.addPicture(2, 1, byteArrayOf(-1, 0, 0, 0, 0, -1), byteArrayOf(-1, 100))
        reader.stampPicture(intArrayOf(0), picture) { Placement(306.0, 396.0, 200.0, 100.0) }
        val again = PdfReader.read(written(reader))
        assertTrue("200 0 0 100 206 346 cm\n/Folio1 Do" in drawing(again, 0))
        assertTrue("Do" !in drawing(again, 1))
        keep("stamped.pdf", written(reader))
    }

    @Test
    fun aLeaningPictureKeepsItsCentre() {
        val m = Placement(100.0, 200.0, 40.0, 20.0, degrees = 90.0).matrix()
        // The middle of the unit square lands on the centre.
        assertEquals(100.0, m[0] * 0.5 + m[2] * 0.5 + m[4], 0.001)
        assertEquals(200.0, m[1] * 0.5 + m[3] * 0.5 + m[5], 0.001)
        assertEquals(40.0, m[1], 0.001)
        assertEquals(-20.0, m[2], 0.001)
    }

    @Test
    fun typedRangesBecomeSeparateParts() {
        val parts = PageRanges.groups("1-2, 5", 6)!!
        assertEquals(2, parts.size)
        assertArrayEquals(intArrayOf(0, 1), parts[0])
        assertArrayEquals(intArrayOf(4), parts[1])
        assertNull(PageRanges.groups("", 6))
        assertNull(PageRanges.groups("7", 6))
        val runs = PageRanges.runs(5, 2)
        assertEquals(3, runs.size)
        assertArrayEquals(intArrayOf(4), runs[2])
    }
}
