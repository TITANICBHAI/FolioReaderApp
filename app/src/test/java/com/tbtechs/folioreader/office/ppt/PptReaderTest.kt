package com.tbtechs.folioreader.office.ppt

import com.tbtechs.folioreader.office.AutoShape
import com.tbtechs.folioreader.office.PictureShape
import com.tbtechs.folioreader.office.SolidFill
import com.tbtechs.folioreader.office.TestFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Random
import java.util.zip.GZIPInputStream
import kotlin.math.abs

/** The old binary format, read from a small deck saved as .ppt (stored zipped: it is mostly a blank preview). */
class PptReaderTest {
    private fun deckBytes(): ByteArray {
        val stream = PptReaderTest::class.java.getResourceAsStream("/ppt/deck.pptz") ?: error("The test deck is missing")
        return GZIPInputStream(stream).use { it.readBytes() }
    }

    private fun file(bytes: ByteArray): File {
        val file = File.createTempFile("folio-test-", ".ppt")
        file.deleteOnExit()
        file.writeBytes(bytes)
        return file
    }

    private fun open() = PptReader.open(file(deckBytes()), TestFiles.presets())

    private fun text(shape: AutoShape) = shape.text?.plainText().orEmpty()

    private fun near(expected: Double, actual: Double) = assertTrue("expected $expected but was $actual", abs(expected - actual) < 2000.0)

    @Test
    fun theSlidesAndTheirSizeAreRead() {
        open().use { deck ->
            assertEquals(2, deck.slideCount)
            near(9144000.0, deck.width)
            near(6858000.0, deck.height)
            assertEquals("Old format title", deck.title(0))
            assertEquals("Say hello first.", deck.slide(0).notes)
            assertTrue("Slides" to "2" in deck.properties())
        }
    }

    @Test
    fun titleAndBodyKeepTheirLevelsAndFormatting() {
        open().use { deck ->
            val shapes = deck.slide(0).shapes.filterIsInstance<AutoShape>()
            val title = shapes.single { text(it) == "Old format title" }
            assertTrue(title.isTitle)
            val body = shapes.single { text(it).startsWith("First point") }.text!!
            assertEquals(3, body.paragraphs.size)
            assertEquals(0, body.paragraphs[0].style.level)
            assertEquals(1, body.paragraphs[1].style.level)
            assertEquals(1, body.paragraphs[0].style.bullet.kind)
            val runs = body.paragraphs[2].runs
            assertEquals("Bold red linked", runs.joinToString("") { it.text })
            assertTrue(runs.first { it.text.startsWith("Bold") }.style.bold)
            val red = runs.single { it.text == "red" }.style
            assertEquals(32f, red.size, 0f)
            assertEquals(0xFFC00000.toInt(), red.color)
            val link = runs.single { it.text.trim() == "linked" }.link
            assertEquals("https://example.com/page", link?.uri)
        }
    }

    @Test
    fun shapesAreWhereTheyWereWithTheirColours() {
        open().use { deck ->
            val shapes = deck.slide(1).shapes
            val box = shapes.filterIsInstance<AutoShape>().single { text(it) == "Inside the box" }
            near(914400.0, box.xf.x)
            near(914400.0, box.xf.y)
            near(2743200.0, box.xf.w)
            near(1828800.0, box.xf.h)
            assertEquals(0xFF208040.toInt(), (box.fill as SolidFill).color)
            val line = box.line
            assertNotNull(line)
            near(38100.0, line!!.width)
            assertEquals(0xFF000000.toInt(), line.color)
            val caption = shapes.filterIsInstance<AutoShape>().single { text(it) == "Centred caption" }
            assertEquals(1, caption.text!!.paragraphs.single().style.align)
        }
    }

    @Test
    fun thePictureCanBeReadBack() {
        open().use { deck ->
            val picture = deck.slide(1).shapes.filterIsInstance<PictureShape>().single()
            near(4572000.0, picture.xf.x)
            near(3657600.0, picture.xf.w)
            val part = picture.part!!
            val bytes = deck.pictures.stream(part)!!.use { it.readBytes() }
            assertEquals(deck.pictures.sizeOf(part), bytes.size.toLong())
            assertEquals("PNG", String(bytes, 1, 3, Charsets.US_ASCII))
        }
    }

    @Test
    fun aCutOffFileIsRefusedNotCrashedOn() {
        val whole = deckBytes()
        for (length in intArrayOf(0, 100, 512, 1024, 4096, whole.size / 4, whole.size / 2, whole.size - 700)) {
            try {
                PptReader.open(file(whole.copyOf(length)), TestFiles.presets()).use { deck ->
                    for (i in 0 until deck.slideCount) runCatching { deck.slide(i) }
                }
            } catch (e: IOException) {
                // Refused, which is right.
            }
        }
    }

    @Test
    fun damagedBytesNeverBringTheReaderDown() {
        val whole = deckBytes()
        // Damage is aimed at the presentation's own records, which lie before the large preview at the end.
        val presets = TestFiles.presets()
        val random = Random(20261224)
        repeat(300) {
            val bytes = whole.copyOf()
            repeat(1 + random.nextInt(12)) {
                val at = random.nextInt(minOf(bytes.size, 70_000))
                bytes[at] = random.nextInt(256).toByte()
            }
            val source = file(bytes)
            try {
                PptReader.open(source, presets).use { deck ->
                    for (i in 0 until minOf(deck.slideCount, 20)) {
                        // Exceptions are caught by the viewer; errors such as running out of memory are not.
                        try {
                            deck.slide(i)
                        } catch (e: Exception) {
                            // This slide shows as damaged.
                        }
                    }
                }
            } catch (e: IOException) {
                // Refused.
            }
            source.delete()
        }
    }
}
