package com.tbtechs.folioreader

import com.tbtechs.folioreader.pdfkit.CompressReport
import com.tbtechs.folioreader.pdfkit.CompressSettings
import com.tbtechs.folioreader.pdfkit.ImageCodec
import com.tbtechs.folioreader.pdfkit.PdfArray
import com.tbtechs.folioreader.pdfkit.PdfBoolean
import com.tbtechs.folioreader.pdfkit.PdfCompressor
import com.tbtechs.folioreader.pdfkit.PdfDictionary
import com.tbtechs.folioreader.pdfkit.PdfFilterStep
import com.tbtechs.folioreader.pdfkit.PdfFilters
import com.tbtechs.folioreader.pdfkit.PdfFormatException
import com.tbtechs.folioreader.pdfkit.PdfImageSizes
import com.tbtechs.folioreader.pdfkit.PdfName
import com.tbtechs.folioreader.pdfkit.PdfNull
import com.tbtechs.folioreader.pdfkit.PdfNumber
import com.tbtechs.folioreader.pdfkit.PdfReader
import com.tbtechs.folioreader.pdfkit.PdfReference
import com.tbtechs.folioreader.pdfkit.PdfStream
import com.tbtechs.folioreader.pdfkit.PdfString
import com.tbtechs.folioreader.pdfkit.PdfWriter
import com.tbtechs.folioreader.pdfkit.Recoded
import com.tbtechs.folioreader.pdfkit.pages
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Base64

class PdfKitTest {
    /** A real 8 by 8 JPEG, so that other programs can check the files written here. */
    private val tinyJpeg: ByteArray = Base64.getDecoder().decode(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABALDA4MChAODQ4SERATGCgaGBYWGDEjJR0oOjM9PDkzODdASFxOQERXRTc4UG1RV19i" +
            "Z2hnPk1xeXBkeFxlZ2P/2wBDARESEhgVGC8aGi9jQjhCY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2NjY2Nj" +
            "Y2NjY2NjY2P/wAARCAAIAAgDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUF" +
            "BAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVW" +
            "V1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi" +
            "4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAEC" +
            "AxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVm" +
            "Z2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq" +
            "8vP09fb3+Pn6/9oADAMBAAIRAxEAPwBtFFFeWeyf/9k=",
    )

    private fun latin(text: String) = text.toByteArray(Charsets.ISO_8859_1)

    private fun stream(entries: String, data: ByteArray): ByteArray =
        latin("<<$entries/Length ${data.size}>>\nstream\n") + data + latin("\nendstream")

    /** A file holding [objects] as objects 1, 2, 3 and so on; the first one is the catalog. */
    private fun pdf(vararg objects: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        fun text(value: String) = out.write(latin(value))
        text("%PDF-1.7\n")
        val offsets = ArrayList<Int>()
        for ((index, body) in objects.withIndex()) {
            offsets.add(out.size())
            text("${index + 1} 0 obj\n")
            out.write(body)
            text("\nendobj\n")
        }
        val table = out.size()
        text("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        for (offset in offsets) text(offset.toString().padStart(10, '0') + " 00000 n \n")
        text("trailer\n<</Size ${objects.size + 1}/Root 1 0 R>>\nstartxref\n$table\n%%EOF\n")
        return out.toByteArray()
    }

    private val drawing = "q 200 0 0 100 10 10 cm /Im0 Do Q\nq 2 0 0 2 0 0 cm /Fm0 Do Q\n"
    private val photo = tinyJpeg + ByteArray(4000)

    /** One page showing a large photo, and a small grey picture from inside a form; object 9 is unused. */
    private fun sample(): ByteArray = pdf(
        latin("<</Type/Catalog/Pages 2 0 R>>"),
        latin("<</Type/Pages/Kids[3 0 R]/Count 1/MediaBox[0 0 612 792]/Resources 4 0 R>>"),
        latin("<</Type/Page/Parent 2 0 R/Contents 5 0 R>>"),
        latin("<</XObject<</Im0 6 0 R/Fm0 7 0 R>>>>"),
        stream("", latin(drawing)),
        stream("/Type/XObject/Subtype/Image/Width 1000/Height 500/ColorSpace/DeviceRGB/BitsPerComponent 8/Filter/DCTDecode", photo),
        stream(
            "/Type/XObject/Subtype/Form/BBox[0 0 10 10]/Resources<</XObject<</Im1 8 0 R>>>>",
            latin("150 0 0 150 0 0 cm /Im1 Do"),
        ),
        stream(
            "/Type/XObject/Subtype/Image/Width 40/Height 40/ColorSpace/DeviceGray/BitsPerComponent 8/Filter/FlateDecode",
            PdfFilters.deflate(ByteArray(1600) { (it % 251).toByte() }),
        ),
        latin("(orphan)"),
    )

    private class FakeCodec(private val answer: ByteArray) : ImageCodec {
        val asked = ArrayList<String>()

        override fun fromJpeg(jpeg: ByteArray, maxWidth: Int, maxHeight: Int, quality: Int): Recoded {
            asked.add("jpeg ${maxWidth}x$maxHeight q$quality")
            return Recoded(answer, maxWidth, maxHeight)
        }

        override fun fromSamples(
            samples: ByteArray, width: Int, height: Int, components: Int,
            maxWidth: Int, maxHeight: Int, quality: Int,
        ): Recoded {
            asked.add("samples $width x $height x $components to ${maxWidth}x$maxHeight")
            return Recoded(answer, maxWidth, maxHeight)
        }
    }

    /** Where files are left for the build to check with another program. */
    private fun keep(name: String, bytes: ByteArray) {
        val folder = File("build/pdfkit-test").apply { mkdirs() }
        File(folder, name).writeBytes(bytes)
    }

    private fun written(reader: PdfReader, compact: Boolean = true): ByteArray =
        ByteArrayOutputStream().also { PdfWriter(reader, compact).write(it) }.toByteArray()

    private fun image(reader: PdfReader, name: String): PdfStream {
        val objects = reader.dictionaryOf(reader.pages()[0].resources["XObject"])
        assertNotNull(objects)
        return reader.resolve(objects!![name]) as PdfStream
    }

    private fun contentOf(reader: PdfReader, page: Int): PdfStream =
        reader.resolve(reader.pages()[page].dictionary["Contents"]) as PdfStream

    private fun compress(source: ByteArray, codec: ImageCodec, settings: CompressSettings): Pair<CompressReport, ByteArray> {
        val out = ByteArrayOutputStream()
        val report = PdfCompressor(PdfReader.read(source), codec, settings).compress(out)
        assertNotNull(report)
        return report!! to out.toByteArray()
    }

    @Test
    fun everyKindOfValueIsRead() {
        val reader = PdfReader.read(
            pdf(
                latin("<</Type/Catalog>>"),
                latin(
                    "<</Real -1.50/List[true false null 7]/Text(a\\(b\\) (c)\\nd\\101)/Hex<48656C6c6F>" +
                        "/Link 1 0 R/Na#20me/Val#23ue % a comment\n>>",
                ),
            ),
        )
        val values = reader.fetch(2) as PdfDictionary
        assertEquals("-1.50", (values["Real"] as PdfNumber).text)
        assertEquals(-1.5, (values["Real"] as PdfNumber).asDouble, 0.0)
        val list = (values["List"] as PdfArray).items
        assertEquals(PdfBoolean(true), list[0])
        assertEquals(PdfBoolean(false), list[1])
        assertTrue(list[2] is PdfNull)
        assertEquals(PdfNumber(7L), list[3])
        assertEquals("a(b) (c)\ndA", String((values["Text"] as PdfString).bytes, Charsets.ISO_8859_1))
        assertEquals("Hello", String((values["Hex"] as PdfString).bytes, Charsets.ISO_8859_1))
        assertEquals(PdfReference(1), values["Link"])
        assertEquals(PdfName("Val#ue"), values["Na me"])

        // Everything has to survive being written and read once more.
        (reader.fetch(1) as PdfDictionary)["Extra"] = PdfReference(2)
        val again = PdfReader.read(written(reader, compact = false))
        val copy = again.dictionaryOf((again.dictionaryOf(again.trailer["Root"]))!!["Extra"])!!
        assertEquals("a(b) (c)\ndA", String((copy["Text"] as PdfString).bytes, Charsets.ISO_8859_1))
        assertEquals(PdfName("Val#ue"), copy["Na me"])
        assertEquals("-1.50", (copy["Real"] as PdfNumber).text)
    }

    @Test
    fun aRewrittenCopyHoldsTheSameDocumentWithoutUnusedObjects() {
        for (compact in listOf(true, false)) {
            val bytes = written(PdfReader.read(sample()), compact)
            keep(if (compact) "compact.pdf" else "classic.pdf", bytes)
            val copy = PdfReader.read(bytes)
            assertEquals(8, copy.reachable().size)
            val page = copy.pages().single()
            assertArrayEquals(doubleArrayOf(0.0, 0.0, 612.0, 792.0), page.box, 0.0)
            assertEquals(drawing, String(copy.decoded(contentOf(copy, 0))!!, Charsets.ISO_8859_1))
            assertArrayEquals(photo, image(copy, "Im0").data.bytes())
            if (!compact) assertTrue("orphan" !in String(bytes, Charsets.ISO_8859_1))
        }
    }

    @Test
    fun aFileOnDiskIsReadThroughItsPackedObjects() {
        val file = File.createTempFile("pdfkit", ".pdf")
        try {
            file.writeBytes(written(PdfReader.read(sample())))
            RandomAccessFile(file, "r").use { input ->
                val reader = PdfReader.open(input)
                assertEquals(1, reader.pages().size)
                assertArrayEquals(photo, image(reader, "Im0").data.bytes())
                assertArrayEquals(photo, image(PdfReader.read(written(reader)), "Im0").data.bytes())
            }
        } finally {
            file.delete()
        }
    }

    @Test
    fun pictureSizesFollowWhatIsDrawn() {
        val reader = PdfReader.read(sample())
        val sizes = PdfImageSizes(reader)
        reader.pages().forEach { sizes.add(it) }
        assertEquals(200f, sizes.drawn.getValue(6)[0], 0.01f)
        assertEquals(100f, sizes.drawn.getValue(6)[1], 0.01f)
        // Drawn at 150 points inside a form that is itself drawn twice as large.
        assertEquals(300f, sizes.drawn.getValue(8)[0], 0.01f)
        assertEquals(300f, sizes.drawn.getValue(8)[1], 0.01f)
    }

    @Test
    fun aLargePictureIsStoredAgainAtTheResolutionAskedFor() {
        val codec = FakeCodec(tinyJpeg)
        val (report, bytes) = compress(sample(), codec, CompressSettings(70, 150))
        keep("compressed.pdf", bytes)
        assertEquals(2, report.pictures)
        assertEquals(1, report.changed)
        // 200 by 100 points at 150 dots an inch; the small grey picture is left alone.
        assertEquals(listOf("jpeg 417x208 q70"), codec.asked)
        val copy = PdfReader.read(bytes)
        val large = image(copy, "Im0")
        assertEquals(417, copy.intOf(large.dictionary["Width"]))
        assertEquals(208, copy.intOf(large.dictionary["Height"]))
        assertArrayEquals(tinyJpeg, large.data.bytes())
    }

    @Test
    fun aPictureThatWouldNotShrinkIsKept() {
        val codec = FakeCodec(ByteArray(photo.size))
        val (report, bytes) = compress(sample(), codec, CompressSettings.BALANCED)
        assertEquals(0, report.changed)
        val large = image(PdfReader.read(bytes), "Im0")
        assertArrayEquals(photo, large.data.bytes())
    }

    @Test
    fun plainStreamsAreCompressedAndNewDataCanBeParkedInAFile() {
        val lines = "0 0 m 10 10 l S\n".repeat(400)
        val source = pdf(
            latin("<</Type/Catalog/Pages 2 0 R>>"),
            latin("<</Type/Pages/Kids[3 0 R]/Count 1/MediaBox[0 0 200 200]/Resources<<>>>>"),
            latin("<</Type/Page/Parent 2 0 R/Contents 4 0 R>>"),
            stream("", latin(lines)),
        )
        val parked = File.createTempFile("pdfkit", ".bin")
        try {
            RandomAccessFile(parked, "rw").use { spill ->
                val out = ByteArrayOutputStream()
                PdfCompressor(PdfReader.read(source), FakeCodec(tinyJpeg), CompressSettings.BALANCED, spill).compress(out)
                assertTrue(spill.length() > 0)
                assertTrue(out.size() < source.size / 4)
                keep("packed.pdf", out.toByteArray())
                val copy = PdfReader.read(out.toByteArray())
                val content = contentOf(copy, 0)
                assertEquals("FlateDecode", copy.nameOf(content.dictionary["Filter"]))
                assertEquals(lines, String(copy.decoded(content)!!, Charsets.ISO_8859_1))
            }
        } finally {
            parked.delete()
        }
    }

    @Test
    fun cancellingWritesNothing() {
        val out = ByteArrayOutputStream()
        val compressor = PdfCompressor(PdfReader.read(sample()), FakeCodec(tinyJpeg), CompressSettings.BALANCED)
        assertNull(compressor.compress(out, cancelled = { true }))
        assertEquals(0, out.size())
    }

    @Test
    fun aDocumentSavedByPdfiumIsReadAndShrunk() {
        // Two pages, the second turned, with a photo (stored as text-wrapped JPEG) and a small grey picture.
        // It was made with object streams and then saved by the same PDFium the app uses.
        val source = javaClass.getResourceAsStream("/pdfium-saved.pdf")!!.use { it.readBytes() }
        val reader = PdfReader.read(source)
        val pages = reader.pages()
        assertEquals(2, pages.size)
        assertEquals(0, pages[0].turns)
        assertEquals(1, pages[1].turns)
        val info = reader.dictionaryOf(reader.trailer["Info"])!!
        assertEquals("Fixture title", String((info["Title"] as PdfString).bytes, Charsets.ISO_8859_1))
        val words = String(reader.decoded(contentOf(reader, 0))!!, Charsets.ISO_8859_1)
        assertTrue("Fixture page one" in words)

        val codec = FakeCodec(tinyJpeg)
        val (report, bytes) = compress(source, codec, CompressSettings.BALANCED)
        keep("fixture-compressed.pdf", bytes)
        assertEquals(2, report.pictures)
        assertEquals(1, report.changed)
        // The photo is at most 120 by 80 points on either page.
        assertTrue("jpeg 250x167 q70" in codec.asked)
        assertTrue(bytes.size < source.size / 2)
        val copy = PdfReader.read(bytes)
        assertEquals(2, copy.pages().size)
        assertEquals(words, String(copy.decoded(contentOf(copy, 0))!!, Charsets.ISO_8859_1))
    }

    @Test
    fun rowPredictionIsUndone() {
        val png = byteArrayOf(1, 10, 10, 10, 10, 2, 1, 2, 3, 4, 4, 1, 1, 1, 1)
        val rows = byteArrayOf(10, 20, 30, 40, 11, 22, 33, 44, 12, 23, 34, 45)
        assertArrayEquals(rows, PdfFilters.unpredict(png, PdfFilterStep("FlateDecode", predictor = 12, columns = 4)))
        assertArrayEquals(
            byteArrayOf(10, 20, 30, 40),
            PdfFilters.unpredict(byteArrayOf(10, 10, 10, 10), PdfFilterStep("FlateDecode", predictor = 2, columns = 4)),
        )
    }

    @Test
    fun textWrappedDataIsUnwrapped() {
        assertArrayEquals(latin("Man "), PdfFilters.ascii85(latin("9jqo^~>"), 100))
        assertArrayEquals(latin("Ma"), PdfFilters.ascii85(latin("9jn~>"), 100))
        assertArrayEquals(ByteArray(4), PdfFilters.ascii85(latin("z~>"), 100))
        assertNull(PdfFilters.ascii85(latin("{~>"), 100))
    }

    @Test
    fun damagedAndEncryptedFilesAreRefused() {
        val whole = sample()
        assertThrows(PdfFormatException::class.java) { PdfReader.read(latin("not a document at all")) }
        assertThrows(PdfFormatException::class.java) { PdfReader.read(whole.copyOf(whole.size / 2)) }
        assertThrows(PdfFormatException::class.java) { PdfReader.read(ByteArray(0)) }
        val locked = String(whole, Charsets.ISO_8859_1).replace("/Root 1 0 R>>", "/Root 1 0 R/Encrypt 9 0 R>>")
        assertThrows(PdfFormatException::class.java) { PdfReader.read(latin(locked)) }
    }
}
