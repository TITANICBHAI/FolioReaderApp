package com.tbtechs.folioreader

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.tools.Estimate
import com.tbtechs.folioreader.tools.OneFileModel
import com.tbtechs.folioreader.tools.PagePicturesModel
import com.tbtechs.folioreader.tools.PdfToSlidesModel
import com.tbtechs.folioreader.tools.PdfToWordModel
import com.tbtechs.folioreader.tools.PdfTextModel
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.PictureFormat
import com.tbtechs.folioreader.tools.SavedPdf
import com.tbtechs.folioreader.tools.ToPdfModel
import com.tbtechs.folioreader.tools.UnlockModel
import com.tbtechs.folioreader.tools.Work
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** The tools that turn one file into another, run the way their screens run them. */
@RunWith(AndroidJUnit4::class)
class ConvertTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val application = context.applicationContext as Application
    private val folder = File(context.cacheDir, "converttest").apply {
        deleteRecursively()
        mkdirs()
    }
    private val made = ArrayList<Uri>()

    @After
    fun cleanUp() {
        made.forEach { context.contentResolver.delete(it, null, null) }
        folder.deleteRecursively()
    }

    private fun asset(name: String): File {
        val file = File(folder, name)
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private fun picked(model: OneFileModel, file: File): Picked = runBlocking {
        model.open(Uri.fromFile(file))
        withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.None } }
    }

    private fun unlocked(model: OneFileModel, password: String): Picked = runBlocking {
        model.unlock(password)
        withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.Locked } }
    }

    private fun finished(model: OneFileModel): Work = runBlocking {
        withTimeout(90_000) { model.work.first { it !is Work.Running && it !is Work.Idle } }
    }

    private fun done(work: Work): SavedPdf {
        assertTrue("expected a saved file but got ${(work as? Work.Failed)?.message}", work is Work.Done)
        return (work as Work.Done).saved.also { made.add(it.uri) }
    }

    private fun bytes(saved: SavedPdf): ByteArray = context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }

    private fun <T> withSaved(saved: SavedPdf, block: (PdfFile) -> T): T =
        DocumentOpener.openPdf(context, saved.uri, saved.name).use(block)

    private fun estimate(flow: kotlinx.coroutines.flow.StateFlow<Estimate>): Estimate.Size = runBlocking {
        withTimeout(90_000) { flow.first { it is Estimate.Size } } as Estimate.Size
    }

    @Test
    fun eachConverterSaysHowLargeTheResultWillBe() {
        val pictures = PagePicturesModel(application)
        assertTrue(picked(pictures, asset("basic.pdf")) is Picked.Ready)
        assertTrue(estimate(pictures.estimate).bytes > 1000)

        val text = PdfTextModel(application)
        assertTrue(picked(text, asset("basic.pdf")) is Picked.Ready)
        val promised = estimate(text.estimate)
        text.extract("convert-estimate-text")
        val saved = done(finished(text))
        assertTrue(
            "promised ${promised.bytes}, made ${saved.size}",
            kotlin.math.abs(promised.bytes - saved.size) <= 16,
        )
    }

    @Test
    fun aPdfBecomesAWordFileAndAPresentationThatOpen() {
        val pages = ParcelFileDescriptor.open(asset("basic.pdf"), ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfFile.open(descriptor).use { it.pageCount }
        }
        for ((model, kind) in listOf(PdfToWordModel(application) to DocKind.WORD, PdfToSlidesModel(application) to DocKind.SLIDES)) {
            assertTrue(picked(model, asset("basic.pdf")) is Picked.Ready)
            for (editable in listOf(false, true)) {
                model.change { it.copy(editable = editable) }
                model.dismissWork()
                val promised = runBlocking {
                    // Long enough for the estimate of the choice before this one to have been replaced.
                    delay(1_500)
                    withTimeout(90_000) { model.estimate.first { it is Estimate.Size } } as Estimate.Size
                }
                model.convert("convert-office-$kind-$editable")
                val saved = done(finished(model))
                // With no more pages than are tried out, the estimate is the real thing.
                if (pages <= 3) {
                    assertTrue("$kind: promised ${promised.bytes}, made ${saved.size}", abs(promised.bytes - saved.size) <= 64)
                }
                val opened = DocumentOpener.open(application, saved.uri, saved.name)
                assertTrue("$kind $editable: $opened", opened is OpenResult.Success)
                (opened as OpenResult.Success).document.use { document ->
                    assertEquals(kind, document.kind)
                    assertEquals(pages, document.pageCount)
                    val words = (0 until document.pageCount).joinToString(" ") { document.textPage(it)?.text.orEmpty() }
                    // Text can only be read from the editable kind; the other is pictures.
                    assertEquals("$kind $editable: $words", editable, words.isNotBlank())
                }
                model.dismissWork()
            }
        }
    }

    @Test
    fun typedTextBecomesAPdf() {
        val model = ToPdfModel(application)
        model.type("Typed in the app.\nOn two lines.")
        assertTrue(estimate(model.typedEstimate).bytes > 500)
        model.convertTyped("convert-typed")
        val saved = done(finished(model))
        withSaved(saved) { pdf ->
            assertEquals(1, pdf.pageCount)
            assertTrue(pdf.textPage(0)!!.text.contains("Typed in the app."))
        }
    }

    @Test
    fun thePasswordComesOffAndTheTextStays() {
        val model = UnlockModel(application)
        assertTrue(picked(model, asset("encrypted.pdf")) is Picked.Locked)
        assertTrue(unlocked(model, "secret") is Picked.Ready)
        model.unlockFile("convert-unlocked")
        val saved = done(finished(model))
        withSaved(saved) { pdf ->
            assertEquals(2, pdf.pageCount)
            assertFalse(pdf.isEncrypted)
            assertTrue(pdf.canCopy)
            assertTrue(pdf.textPage(0)!!.text.contains("Top secret text"))
        }
        // A file without a password has nothing to take off.
        assertTrue(picked(UnlockModel(application), asset("basic.pdf")) is Picked.Refused)
    }

    @Test
    fun aPdfThatForbidsCopyingGivesNeitherTextNorPictures() {
        val file = asset("encrypted.pdf")
        for (model in listOf(PdfTextModel(application), PagePicturesModel(application))) {
            assertTrue(picked(model, file) is Picked.Locked)
            assertTrue(unlocked(model, "secret") is Picked.Refused)
        }
    }

    @Test
    fun onePageBecomesOnePictureAtTheSizeAskedFor() {
        val model = PagePicturesModel(application)
        val ready = picked(model, asset("basic.pdf"))
        assertTrue(ready is Picked.Ready)
        model.change { it.copy(format = PictureFormat.PNG, dpi = 72, pages = "1") }
        model.save("convert-page")
        val saved = done(finished(model))
        assertTrue(saved.name, saved.name.endsWith(".png"))
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val data = bytes(saved)
        BitmapFactory.decodeByteArray(data, 0, data.size, options)
        val source = ParcelFileDescriptor.open(asset("basic.pdf"), ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfFile.open(descriptor).use { it.width(0) to it.height(0) }
        }
        // At 72 dots per inch there is one dot for every point of the page.
        assertEquals(source.first, options.outWidth.toFloat(), 1f)
        assertEquals(source.second, options.outHeight.toFloat(), 1f)
        assertEquals("image/png", options.outMimeType)
    }

    @Test
    fun severalPagesAreSavedTogether() {
        val model = PagePicturesModel(application)
        assertTrue(picked(model, asset("basic.pdf")) is Picked.Ready)
        model.change { it.copy(dpi = 72) }
        model.save("convert-all")
        val work = finished(model)
        assertTrue("got ${(work as? Work.Failed)?.message}", work is Work.SavedMany)
        assertEquals(3, (work as Work.SavedMany).count)
        assertEquals("Folio/convert-all", work.folder)
        val columns = arrayOf(android.provider.MediaStore.MediaColumns._ID)
        val where = android.provider.MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"
        val downloads = android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        context.contentResolver.query(downloads, columns, where, arrayOf("%Folio/convert-all%"), null)!!.use { cursor ->
            assertTrue("only ${cursor.count} pictures are there", cursor.count >= 3)
            while (cursor.moveToNext()) made.add(android.content.ContentUris.withAppendedId(downloads, cursor.getLong(0)))
        }
    }

    @Test
    fun theWordsOfAPdfAreSavedAsText() {
        // A word broken over two lines, as books do.
        val source = File(folder, "words.pdf")
        val document = PdfDocument()
        val page = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
        val paint = Paint().apply { textSize = 14f }
        page.canvas.drawText("This is an exam-", 72f, 72f, paint)
        page.canvas.drawText("ple of broken words.", 72f, 90f, paint)
        document.finishPage(page)
        source.outputStream().use { document.writeTo(it) }
        document.close()

        val model = PdfTextModel(application)
        assertTrue(picked(model, source) is Picked.Ready)
        model.extract("convert-words")
        val saved = done(finished(model))
        assertTrue(saved.name, saved.name.endsWith(".txt"))
        val text = String(bytes(saved), Charsets.UTF_8)
        assertTrue("got: $text", text.contains("exam-\nple of broken words."))
    }

    @Test
    fun slidesAndTextBecomePdfPages() {
        val slides = ToPdfModel(application)
        val ready = picked(slides, asset("basic.pptx"))
        assertTrue(ready is Picked.Ready)
        slides.convert("convert-slides")
        val fromSlides = done(finished(slides))
        withSaved(fromSlides) { assertEquals((ready as Picked.Ready).pages, it.pageCount) }

        val note = File(folder, "note.txt").apply { writeText("A line kept for the PDF.\n") }
        val words = ToPdfModel(application)
        assertTrue(picked(words, note) is Picked.Ready)
        words.convert("convert-note")
        withSaved(done(finished(words))) { pdf ->
            assertTrue(pdf.textPage(0)!!.text.contains("A line kept for the PDF."))
        }
        assertTrue(picked(ToPdfModel(application), asset("basic.pdf")) is Picked.Refused)
    }
}
