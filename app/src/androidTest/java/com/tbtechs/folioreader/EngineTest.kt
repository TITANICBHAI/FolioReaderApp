package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.engine.ImagePdf
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Runs the native PDF engine on a real Android runtime. */
@RunWith(AndroidJUnit4::class)
class EngineTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun fixture(name: String): File {
        val target = File(context.cacheDir, "fixture-$name")
        instrumentation.context.assets.open(name).use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    private fun scratch(name: String, bytes: ByteArray) = File(context.cacheDir, name).apply { writeBytes(bytes) }

    private fun reading(file: File) = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)

    private fun writing(file: File) = ParcelFileDescriptor.open(
        file,
        ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
    )

    private fun open(file: File, password: String? = null) = reading(file).use { PdfFile.open(it, password) }

    private fun errorFor(file: File, password: String? = null): Int = try {
        open(file, password).close()
        PdfException.OK
    } catch (e: PdfException) {
        e.code
    }

    private fun darkPixels(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return pixels.count { Color.alpha(it) == 255 && Color.red(it) < 128 && Color.green(it) < 128 }
    }

    @Test
    fun readsPagesTextOutlineAndLinks() {
        open(fixture("basic.pdf")).use { pdf ->
            assertEquals(3, pdf.pageCount)
            assertEquals(595f, pdf.width(0), 1f)
            assertEquals(842f, pdf.height(0), 1f)
            // Page 2 is stored sideways and turned by 90 degrees, so it shows upright.
            assertEquals(595f, pdf.width(1), 1f)
            assertEquals(842f, pdf.height(1), 1f)
            assertEquals(842f, pdf.width(2), 1f)

            val bitmap = Bitmap.createBitmap(595, 842, Bitmap.Config.ARGB_8888)
            assertEquals(PdfException.OK, pdf.render(0, bitmap, 0, 0, 595, 842))
            assertEquals(Color.WHITE, bitmap.getPixel(5, 5))
            assertTrue("text should be drawn", darkPixels(bitmap) > 200)

            val text = pdf.textPage(0)!!
            assertTrue(text.text, text.text.contains("Hello Folio page 1"))
            assertTrue(text.text, text.text.contains("café"))
            val h = text.text.indexOf("Hello")
            assertEquals(72f, text.left(h), 2f)
            assertTrue(text.top(h) > 40f && text.bottom(h) < 90f)
            assertEquals("Hello", text.text.substring(text.wordAt(h + 2)))

            val outline = pdf.outline()
            assertEquals(listOf("Chapter one", "Section 1.1", "Chapter two"), outline.map { it.title })
            assertEquals(listOf(0, 1, 0), outline.map { it.level })
            assertEquals(listOf(0, 1, 2), outline.map { it.page })

            val links = pdf.links(0)
            assertTrue(links.any { it.page == 2 })
            assertTrue(links.any { it.uri == "https://example.com/docs?q=1" })
            assertTrue(links.any { it.uri?.contains("www.example.org") == true })
            assertEquals("Basic fixture", pdf.meta("Title"))
        }
    }

    @Test
    fun drawsFormValues() {
        open(fixture("form.pdf")).use { pdf ->
            val bitmap = Bitmap.createBitmap(612, 792, Bitmap.Config.ARGB_8888)
            assertEquals(PdfException.OK, pdf.render(0, bitmap, 0, 0, 612, 792))
            // The text field sits at y 680..702 in PDF coordinates, which is 90..112 from the top.
            val field = Bitmap.createBitmap(bitmap, 74, 92, 214, 18)
            assertTrue("field value should be drawn", darkPixels(field) > 40)
        }
    }

    @Test
    fun asksForPasswordAndKeepsRestrictions() {
        val file = fixture("encrypted.pdf")
        assertEquals(PdfException.PASSWORD, errorFor(file))
        assertEquals(PdfException.PASSWORD, errorFor(file, "wrong"))
        open(file, "secret").use { pdf ->
            assertEquals(2, pdf.pageCount)
            assertTrue(pdf.isEncrypted)
            assertFalse(pdf.canPrint)
            assertFalse(pdf.canCopy)
            assertTrue(pdf.textPage(0)!!.text.contains("Top secret text"))
        }
    }

    @Test
    fun rejectsBrokenFiles() {
        assertEquals(PdfException.FORMAT, errorFor(scratch("garbage.pdf", "not a pdf".repeat(20).toByteArray())))
        assertEquals(PdfException.FILE, errorFor(scratch("empty.pdf", ByteArray(0))))
        val whole = fixture("basic.pdf").readBytes()
        val half = scratch("truncated.pdf", whole.copyOf(whole.size * 2 / 3))
        // PDFium may rebuild a truncated file or refuse it; either is fine, crashing is not.
        errorFor(half)
    }

    @Test
    fun mergesAndRearrangesPages() {
        val merged = File(context.cacheDir, "merged.pdf")
        open(fixture("basic.pdf")).use { basic ->
            open(fixture("form.pdf")).use { form ->
                writing(merged).use { PdfTools.merge(listOf(basic, form), it) }
            }
        }
        open(merged).use { pdf ->
            assertEquals(4, pdf.pageCount)
            assertTrue(pdf.textPage(3)!!.text.contains("A filled form"))
        }

        val reordered = File(context.cacheDir, "reordered.pdf")
        open(merged).use { source ->
            writing(reordered).use { PdfTools.organize(source, intArrayOf(3, 0), intArrayOf(0, 1), it) }
        }
        open(reordered).use { pdf ->
            assertEquals(2, pdf.pageCount)
            assertTrue(pdf.textPage(0)!!.text.contains("A filled form"))
            // The second page was turned a quarter, so it is now landscape.
            assertEquals(842f, pdf.width(1), 1f)
        }
    }

    @Test
    fun makesPdfFromPictures() {
        val picture = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
        val jpeg = File(context.cacheDir, "picture.jpg")
        jpeg.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        val output = File(context.cacheDir, "pictures.pdf")
        ImagePdf().use { document ->
            reading(jpeg).use { document.addJpeg(it, 400f, 200f, doubleArrayOf(400.0, 0.0, 0.0, 200.0, 0.0, 0.0)) }
            try {
                reading(scratch("fake.jpg", "nope".toByteArray())).use {
                    document.addJpeg(it, 100f, 100f, doubleArrayOf(100.0, 0.0, 0.0, 100.0, 0.0, 0.0))
                }
                fail("a file that is not a JPEG must be refused")
            } catch (e: PdfException) {
                assertEquals(PdfException.FORMAT, e.code)
            }
            assertEquals(1, document.pageCount)
            writing(output).use { document.save(it) }
        }
        open(output).use { pdf ->
            assertEquals(1, pdf.pageCount)
            val bitmap = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888)
            assertEquals(PdfException.OK, pdf.render(0, bitmap, 0, 0, 40, 20))
            assertTrue(darkPixels(bitmap) > 700)
        }
    }

    @Test
    fun openerPicksTheReaderByContent() {
        fun opened(file: File, name: String, password: String? = null) =
            DocumentOpener.open(context, Uri.fromFile(file), name, password)

        val pdf = opened(fixture("basic.pdf"), "basic.pdf")
        assertTrue(pdf.toString(), pdf is OpenResult.Success)
        (pdf as OpenResult.Success).document.use { assertEquals(DocKind.PDF, it.kind) }

        // The content decides, not the extension.
        val renamed = opened(fixture("basic.pdf"), "basic.txt")
        (renamed as OpenResult.Success).document.use { assertEquals(DocKind.PDF, it.kind) }

        val text = opened(scratch("notes.txt", "First line\nSecond line with ünïcode\n".toByteArray()), "notes.txt")
        (text as OpenResult.Success).document.use { document ->
            assertEquals(DocKind.TEXT, document.kind)
            assertTrue(document.textPage(0)!!.text.contains("Second line with ünïcode"))
        }

        assertTrue(opened(fixture("encrypted.pdf"), "encrypted.pdf") is OpenResult.PasswordRequired)
        assertTrue(opened(scratch("blank", ByteArray(0)), "blank.pdf") is OpenResult.Failure)
        assertTrue(opened(scratch("noise", ByteArray(512) { (it % 7).toByte() }), "noise.bin") is OpenResult.Failure)
        assertTrue(opened(File(context.cacheDir, "missing.pdf"), "missing.pdf") is OpenResult.Failure)
    }
}
