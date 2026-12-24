package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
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
import java.io.File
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
        val width = 612
        val height = (width * document.pageHeight(0) / document.pageWidth(0)).roundToInt()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        assertTrue(document.render(0, bitmap, 0, 0, width, height))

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
