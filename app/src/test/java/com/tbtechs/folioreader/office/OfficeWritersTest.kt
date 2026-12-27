package com.tbtechs.folioreader.office

import com.tbtechs.folioreader.doc.TextPage
import com.tbtechs.folioreader.office.docx.DocxReader
import com.tbtechs.folioreader.office.docx.Paragraph
import com.tbtechs.folioreader.office.docx.TextPiece
import com.tbtechs.folioreader.office.docx.WordFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Base64

/**
 * The Word and PowerPoint files made from PDFs. They are read back here with Folio's own readers, and
 * written to build/office-test for CI to open with other programs (.github/scripts/check-office.py).
 */
class OfficeWritersTest {
    private val folder = File("build/office-test").apply { mkdirs() }

    /** A two by two red JPEG. */
    private val jpeg = Base64.getDecoder().decode(
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAgGBgcGBQgHBwcJCQgKDBQNDAsLDBkSEw8UHRofHh0aHBwgJC4nICIsIxwcKDcpLDAxNDQ0Hyc5" +
            "PTgyPC4zNDL/2wBDAQkJCQwLDBgNDRgyIRwhMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjIyMjL/" +
            "wAARCAACAAIDASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQR" +
            "BRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1" +
            "dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6" +
            "/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKR" +
            "obHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOU" +
            "lZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDi6KKK" +
            "+ZP3E//Z",
    )

    private class Run(val text: String, val x: Float, val y: Float, val size: Float = 10f)

    /** A page holding [runs], each letter half as wide as the type and as tall as PDFium would say. */
    private fun page(vararg runs: Run, breaks: String = "\n"): TextPage {
        val text = StringBuilder()
        val boxes = ArrayList<Float>()
        for ((index, run) in runs.withIndex()) {
            if (index > 0) for (c in breaks) {
                text.append(c)
                repeat(4) { boxes.add(0f) }
            }
            var x = run.x
            for (c in run.text) {
                text.append(c)
                val width = run.size * 0.5f
                boxes.addAll(listOf(x, run.y, x + width, run.y + run.size * 1.15f))
                x += width
            }
        }
        return TextPage(text.toString(), boxes.toFloatArray())
    }

    private val long = "This line runs all the way to the right"

    @Test
    fun linesComeBackWithTheirPlaces() {
        val lines = textLines(page(Run("Heading", 50f, 40f, 20f), Run("Body text", 50f, 80f)))
        assertEquals(listOf("Heading", "Body text"), lines.map { it.text })
        assertEquals(20f, lines[0].size, 0.1f)
        assertEquals(10f, lines[1].size, 0.1f)
        assertEquals(50f, lines[1].left, 0.01f)
        assertEquals(80f, lines[1].top, 0.01f)
    }

    @Test
    fun aWideGapOrAJumpStartsANewLine() {
        // PDFium doesn't always break the line between table cells or columns.
        val lines = textLines(page(Run("Name", 50f, 40f), Run("Price", 250f, 40f), Run("Under", 50f, 70f), breaks = ""))
        assertEquals(listOf("Name", "Price", "Under"), lines.map { it.text })
    }

    @Test
    fun aWordSplitAtTheEndOfALineIsJoinedAgain() {
        val source = page(Run("The quick brown fox jumps over the won\u0002", 50f, 40f), Run("derful dog", 50f, 53f))
        val paragraph = paragraphs(textLines(source), 595f).single()
        assertEquals("The quick brown fox jumps over the wonderful dog", paragraph.text)
    }

    @Test
    fun wrappedLinesMakeOneParagraphAndGapsStartNewOnes() {
        val source = page(
            Run(long, 50f, 40f), Run("and goes on here.", 50f, 53f),
            Run("A second paragraph.", 50f, 90f),
            Run("Set further in.", 80f, 103f),
        )
        val found = paragraphs(textLines(source), 595f)
        assertEquals(listOf("$long and goes on here.", "A second paragraph.", "Set further in."), found.map { it.text })
        assertEquals(0f, found[0].indent, 0.01f)
        assertEquals(30f, found[2].indent, 0.01f)
        assertTrue(found[1].spaceBefore > 10f)
    }

    @Test
    fun aRowOfCellsKeepsItsColumnsWithTabs() {
        val row = paragraphs(textLines(page(Run("Tea", 50f, 40f), Run("12.50", 300f, 40f))), 595f).single()
        assertEquals("Tea\t12.50", row.text)
        assertEquals(listOf(250f), row.tabs)
    }

    @Test
    fun aHeadingInTheMiddleIsCentred() {
        val source = page(Run("Title", 297.5f - 25f, 40f), Run(long, 50f, 80f))
        val found = paragraphs(textLines(source), 595f)
        assertTrue(found[0].centred)
        assertFalse(found[1].centred)
    }

    @Test
    fun linesThatStartTogetherShareABox() {
        val source = page(Run("First line of a block", 50f, 40f), Run("second line", 50f, 53f), Run("Elsewhere", 300f, 200f))
        val boxes = textBoxes(textLines(source))
        assertEquals(2, boxes.size)
        assertEquals(listOf("First line of a block", "second line"), boxes[0].lines)
        assertEquals(13f, boxes[0].pitch, 0.01f)
        assertEquals(300f, boxes[1].left, 0.01f)
    }

    @Test
    fun textIsMadeSafeForXml() {
        assertEquals("a &lt;b&gt; &amp; &quot;c&quot;", escapeXml("a <b> & \"c\""))
        assertEquals("ab\ud83d\ude00", escapeXml("a\u0000\u000bb\ud83d\ude00\ud800\uffff"))
    }

    private fun read(file: File): WordFile = OpcPackage.open(file).use { DocxReader.read(it) }

    private fun texts(file: WordFile) = file.sections.map { section ->
        section.blocks.filterIsInstance<Paragraph>().map { paragraph ->
            paragraph.pieces.filterIsInstance<TextPiece>().joinToString("") { it.text }
        }
    }

    private val sample = page(
        Run("Title", 250f, 40f, 24f), Run(long, 50f, 100f), Run("and ends <here> & now.", 50f, 113f),
        Run("Tea", 50f, 160f), Run("12.50", 300f, 160f),
    )

    @Test
    fun aWordFileOfTextAndPictures() {
        val file = File(folder, "text.docx")
        val lines = textLines(sample)
        file.outputStream().use { out ->
            val writer = DocxWriter(out)
            writer.textPage(paragraphs(lines, 595f), 595f, 842f, 50f, 40f)
            writer.picturePage(jpeg, true, 842f, 595f)
            writer.textPage(paragraphs(lines, 595f), 595f, 842f, 50f, 40f)
            writer.finish()
        }
        val word = read(file)
        assertEquals(3, word.sections.size)
        assertEquals(595f, word.sections[0].setup.width, 0.1f)
        assertEquals(842f, word.sections[1].setup.width, 0.1f)
        assertEquals("Title", texts(word)[0][0])
        assertEquals("$long and ends <here> & now.", texts(word)[0][1])
        assertEquals(texts(word)[0], texts(word)[2])
    }

    @Test
    fun aPresentationOfTextAndPictures() {
        val file = File(folder, "text.pptx")
        val lines = textLines(sample)
        file.outputStream().use { out ->
            val writer = PptxWriter(out, 595f, 842f)
            writer.textSlide(textBoxes(lines), 595f, 842f)
            writer.pictureSlide(jpeg, true, 842f, 595f)
            writer.finish()
        }
        TestFiles.reader(file).use { deck ->
            assertEquals(2, deck.slideCount)
            assertEquals(595 * EMU_PER_POINT, deck.width, 1.0)
            val boxes = deck.slide(0).shapes.filterIsInstance<AutoShape>()
            // The two lines that start together share a box.
            assertEquals(4, boxes.size)
            assertEquals(250 * EMU_PER_POINT, boxes[0].xf.x, 1.0)
            assertEquals(40 * EMU_PER_POINT, boxes[0].xf.y, 1.0)
            assertEquals(listOf(long, "and ends <here> & now."), TestFiles.lines(boxes[1].text!!))
            // The sideways page is made to fit the upright slide and sits in the middle of it.
            val picture = deck.slide(1).shapes.single() as PictureShape
            assertEquals(595 * EMU_PER_POINT, picture.xf.w, 2.0)
            assertTrue(picture.xf.y > 0)
        }
    }
}
