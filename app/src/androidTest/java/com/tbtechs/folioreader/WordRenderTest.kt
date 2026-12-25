package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import kotlin.math.roundToInt

/**
 * Lays out a Word document on a real Android runtime. layout.docx was made with python-docx: a header
 * and a footer with page fields, a heading, lists, a table with a shaded cell, a blue picture, a page
 * break, a second heading and sixty lines that run on to further pages.
 */
@RunWith(AndroidJUnit4::class)
class WordRenderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private var opened: Document? = null

    @After
    fun close() {
        opened?.close()
        opened = null
    }

    private fun open(): Document {
        val file = File(context.cacheDir, "fixture-layout.docx")
        instrumentation.context.assets.open("layout.docx").use { input -> file.outputStream().use { input.copyTo(it) } }
        val result = DocumentOpener.open(context, Uri.fromFile(file), "layout.docx")
        val success = result as? OpenResult.Success ?: error("did not open: ${(result as? OpenResult.Failure)?.message}")
        opened = success.document
        return success.document
    }

    private fun text(document: Document, page: Int) = document.textPage(page)?.text.orEmpty()

    private fun draw(document: Document, page: Int): Bitmap {
        val width = 612
        val height = (width * document.pageHeight(page) / document.pageWidth(page)).roundToInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        assertTrue(document.render(page, bitmap, 0, 0, width, height))
        return bitmap
    }

    /** Writes the picture to the log, where the CI script picks it up so that the page can be looked at. */
    private fun show(name: String, bitmap: Bitmap) {
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val crc = CRC32().also { it.update(png) }.value
        Log.i("FolioRender", "BEGIN $name ${png.size} ${crc.toString(16)}")
        for (piece in Base64.encodeToString(png, Base64.NO_WRAP).chunked(3000)) {
            Log.i("FolioRender", piece)
            // The log is a small ring buffer; give the reader on the other end time to keep up.
            Thread.sleep(8)
        }
        Log.i("FolioRender", "END $name")
    }

    @Test
    fun thePagesHoldWhatTheyShould() {
        val document = open()
        assertEquals(DocKind.WORD, document.kind)
        assertEquals(612f, document.pageWidth(0), 0.5f)
        assertEquals(792f, document.pageHeight(0), 0.5f)
        val count = document.pageCount
        assertTrue("expected three to five pages, got $count", count in 3..5)

        for (page in 0 until count) {
            val words = text(document, page)
            assertTrue("page ${page + 1} has no header: $words", words.contains("Running header"))
            assertTrue("page ${page + 1} is not numbered: $words", words.contains("Page ${page + 1} of $count"))
        }
        val first = text(document, 0)
        assertTrue(first, first.contains("Folio test document"))
        assertTrue(first, first.contains("Numbered third"))
        assertTrue(first, first.contains("R3C3"))
        assertTrue("the page break was ignored", !first.contains("Second page"))
        assertTrue(text(document, 1).contains("Second page"))
        assertTrue(text(document, count - 1).contains("Filler line number 60 "))

        // Every filler line is on exactly one page.
        val all = (0 until count).joinToString("") { text(document, it) }
        for (i in 1..60) assertEquals("line $i", 2, all.split("Filler line number $i ").size)

        val outline = document.outline()
        assertEquals(listOf("Folio test document", "Second page"), outline.map { it.title })
        assertEquals(listOf(0, 1), outline.map { it.page })
        assertEquals(listOf(0, 1), outline.map { it.level })
    }

    @Test
    fun theShadedCellAndThePictureAreDrawn() {
        val document = open()
        for (page in 1 until document.pageCount) show("word-page-${page + 1}", draw(document, page))
        val bitmap = draw(document, 0)
        show("word-page-1", bitmap)
        val width = bitmap.width
        val height = bitmap.height

        val words = document.textPage(0)!!
        val at = words.text.indexOf("R1C1")
        assertTrue(at >= 0)
        // Just left of the first letter is the cell's margin, which carries the shading.
        val x = (words.left(at) - 2f).roundToInt()
        val y = ((words.top(at) + words.bottom(at)) / 2f).roundToInt()
        assertEquals("the shaded cell", Color.rgb(0x20, 0x80, 0x40), bitmap.getPixel(x, y))

        var blue = 0
        for (py in 0 until height step 4) for (px in 0 until width step 4) if (bitmap.getPixel(px, py) == Color.BLUE) blue++
        // 144 by 72 points, sampled every four pixels.
        assertTrue("the picture covers $blue samples", blue in 500..750)
    }
}
