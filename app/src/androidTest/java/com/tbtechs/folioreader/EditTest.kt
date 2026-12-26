package com.tbtechs.folioreader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.pdfkit.StampKind
import com.tbtechs.folioreader.tools.OneFileModel
import com.tbtechs.folioreader.tools.PageNumbersModel
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.ProtectModel
import com.tbtechs.folioreader.tools.RemoveStampsModel
import com.tbtechs.folioreader.tools.SavedPdf
import com.tbtechs.folioreader.tools.SplitModel
import com.tbtechs.folioreader.tools.UnlockModel
import com.tbtechs.folioreader.tools.WatermarkModel
import com.tbtechs.folioreader.tools.Work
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

/** The tools that change a PDF, run the way their screens run them and read back with the reader's engine. */
@RunWith(AndroidJUnit4::class)
class EditTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val application = context.applicationContext as Application
    private val folder = File(context.cacheDir, "edittest").apply {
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

    private fun picked(model: OneFileModel, file: Uri): Picked = runBlocking {
        model.open(file)
        withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.None } }
    }

    private fun finished(model: OneFileModel): Work = runBlocking {
        withTimeout(90_000) { model.work.first { it !is Work.Running && it !is Work.Idle } }
    }

    private fun done(work: Work): SavedPdf {
        assertTrue("expected a saved file but got ${(work as? Work.Failed)?.message}", work is Work.Done)
        return (work as Work.Done).saved.also { made.add(it.uri) }
    }

    private fun <T> withSaved(saved: SavedPdf, password: String? = null, block: (PdfFile) -> T): T =
        DocumentOpener.openPdf(context, saved.uri, saved.name, password).use(block)

    private fun words(pdf: PdfFile, page: Int) = pdf.textPage(page)?.text.orEmpty()

    private fun drawn(pdf: PdfFile, page: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(pdf.width(page).toInt(), pdf.height(page).toInt(), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        PdfException.check(pdf.render(page, bitmap, 0, 0, bitmap.width, bitmap.height))
        return bitmap
    }

    @Test
    fun aPasswordLocksTheCopyAndComesOffAgain() {
        val model = ProtectModel(application)
        assertTrue(picked(model, Uri.fromFile(asset("basic.pdf"))) is Picked.Ready)
        model.change { it.copy(password = "open sesame", again = "open sesame", copying = false) }
        model.protect("edit-locked")
        val saved = done(finished(model))

        val refused = runCatching { withSaved(saved) { it.pageCount } }.exceptionOrNull()
        assertTrue("opened without the password: $refused", (refused as? PdfException)?.needsPassword == true)
        val wrong = runCatching { withSaved(saved, "open sesam") { it.pageCount } }.exceptionOrNull()
        assertTrue("a wrong password opened it: $wrong", (wrong as? PdfException)?.needsPassword == true)
        withSaved(saved, "open sesame") { pdf ->
            assertEquals(3, pdf.pageCount)
            assertTrue(pdf.isEncrypted)
            assertFalse(pdf.canCopy)
            assertTrue(pdf.canPrint)
            assertTrue(words(pdf, 0).isNotBlank())
        }

        val unlock = UnlockModel(application)
        assertTrue(picked(unlock, saved.uri) is Picked.Locked)
        unlock.unlock("open sesame")
        runBlocking { withTimeout(90_000) { unlock.source.first { it is Picked.Ready } } }
        unlock.unlockFile("edit-unlocked")
        withSaved(done(finished(unlock))) { assertFalse(it.isEncrypted) }
    }

    @Test
    fun everyPageGetsItsNumberAndKeepsItsWords() {
        val source = Uri.fromFile(asset("basic.pdf"))
        val before = DocumentOpener.openPdf(context, source, "basic.pdf").use { words(it, 1) }
        val model = PageNumbersModel(application)
        assertTrue(picked(model, source) is Picked.Ready)
        model.change { it.copy(style = it.style.copy(start = 41)) }
        model.add("edit-numbered")
        withSaved(done(finished(model))) { pdf ->
            assertEquals(3, pdf.pageCount)
            for (page in 0 until 3) assertTrue("page $page: ${words(pdf, page)}", "${41 + page}" in words(pdf, page))
            assertTrue("the page's own words are gone", words(pdf, 1).startsWith(before.take(10)))
        }
    }

    @Test
    fun aWatermarkShowsOnlyOnTheNamedPages() {
        val source = Uri.fromFile(asset("basic.pdf"))
        val plain = DocumentOpener.openPdf(context, source, "basic.pdf").use { drawn(it, 0) to drawn(it, 1) }
        val model = WatermarkModel(application)
        assertTrue(picked(model, source) is Picked.Ready)
        model.change { it.copy(text = "DRAFT", strength = 100, pages = "1") }
        model.add("edit-marked")
        withSaved(done(finished(model))) { pdf ->
            assertFalse("page 1 looks as before", drawn(pdf, 0).sameAs(plain.first))
            assertTrue("page 2 changed", drawn(pdf, 1).sameAs(plain.second))
        }
    }

    @Test
    fun whatFolioAddedIsTakenOffAgain() {
        val source = Uri.fromFile(asset("basic.pdf"))
        val before = DocumentOpener.openPdf(context, source, "basic.pdf").use { words(it, 0) to drawn(it, 0) }

        val numbers = PageNumbersModel(application)
        assertTrue(picked(numbers, source) is Picked.Ready)
        numbers.change { it.copy(style = it.style.copy(start = 41)) }
        numbers.add("edit-add-numbers")
        val numbered = done(finished(numbers))
        val marks = WatermarkModel(application)
        assertTrue(picked(marks, numbered.uri) is Picked.Ready)
        marks.change { it.copy(text = "DRAFT", strength = 100) }
        marks.add("edit-add-mark")
        val marked = done(finished(marks))

        val remove = RemoveStampsModel(application)
        assertTrue(picked(remove, marked.uri) is Picked.Ready)
        assertEquals(mapOf(StampKind.NUMBERS to 3, StampKind.WATERMARK to 3), remove.choice.value.found)
        remove.remove("edit-cleaned")
        withSaved(done(finished(remove))) { pdf ->
            assertEquals(3, pdf.pageCount)
            assertEquals(before.first, words(pdf, 0))
            assertTrue("the page does not look as it did", drawn(pdf, 0).sameAs(before.second))
        }

        val none = RemoveStampsModel(application)
        assertTrue(picked(none, source) is Picked.Refused)
    }

    @Test
    fun aPdfIsCutIntoTheNamedParts() {
        val model = SplitModel(application)
        assertTrue(picked(model, Uri.fromFile(asset("basic.pdf"))) is Picked.Ready)
        model.change { it.copy(ranges = "1-2, 3") }
        model.split("edit-split")
        val work = finished(model)
        assertTrue("got ${(work as? Work.Failed)?.message}", work is Work.SavedMany)
        assertEquals(2, (work as Work.SavedMany).count)

        val columns = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        val where = MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?"
        val downloads = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val pages = HashMap<String, Int>()
        context.contentResolver.query(downloads, columns, where, arrayOf("%Folio/edit-split%"), null)!!.use { cursor ->
            while (cursor.moveToNext()) {
                val uri = android.content.ContentUris.withAppendedId(downloads, cursor.getLong(0))
                made.add(uri)
                val name = cursor.getString(1)
                pages[name] = DocumentOpener.openPdf(context, uri, name).use { it.pageCount }
            }
        }
        assertEquals(2, pages["edit-split 1.pdf"])
        assertEquals(1, pages["edit-split 2.pdf"])
    }
}
