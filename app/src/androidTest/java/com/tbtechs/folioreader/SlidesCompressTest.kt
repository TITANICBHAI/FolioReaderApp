package com.tbtechs.folioreader

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.tools.Estimate
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.SlidePictures
import com.tbtechs.folioreader.tools.SlidesCompressModel
import com.tbtechs.folioreader.tools.WordCompressModel
import com.tbtechs.folioreader.tools.Work
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class SlidesCompressTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    /** The sample presentation with a large camera-like picture added to it. */
    private fun heavySlides(folder: File) = heavy(folder, "basic.pptx", "heavy.pptx", "ppt/media/photo99.jpeg")

    private fun heavy(folder: File, asset: String, name: String, picture: String): File {
        val plain = File(folder, "plain-$name")
        instrumentation.context.assets.open(asset).use { input -> plain.outputStream().use { input.copyTo(it) } }
        val random = Random(1)
        val pixels = IntArray(2400 * 1800) { index ->
            val x = index % 2400
            val y = index / 2400
            val grain = random.nextInt(48)
            (0xFF shl 24) or (((x / 12 + grain) and 0xFF) shl 16) or (((y / 8 + grain) and 0xFF) shl 8) or grain * 4
        }
        val photo = Bitmap.createBitmap(pixels, 2400, 1800, Bitmap.Config.ARGB_8888)
        val heavy = File(folder, name)
        ZipOutputStream(heavy.outputStream()).use { out ->
            ZipFile(plain).use { zip ->
                for (entry in zip.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    zip.getInputStream(entry).use { it.copyTo(out) }
                    out.closeEntry()
                }
            }
            out.putNextEntry(ZipEntry(picture))
            photo.compress(Bitmap.CompressFormat.JPEG, 100, out)
            out.closeEntry()
        }
        photo.recycle()
        return heavy
    }

    @Test
    fun aTargetSizeIsMetAndTheEstimateIsClose() {
        val folder = File(context.cacheDir, "slidestarget").apply {
            deleteRecursively()
            mkdirs()
        }
        val source = heavySlides(folder)
        val model = SlidesCompressModel(context.applicationContext as Application)
        model.open(Uri.fromFile(source))
        runBlocking { withTimeout(90_000) { model.source.first { it is Picked.Ready } } }
        val target = source.length() / 4
        instrumentation.runOnMainSync {
            model.change { it.copy(pictures = SlidePictures.TARGET, target = "${target / 1024}", inMegabytes = false) }
        }
        val promised = runBlocking { withTimeout(120_000) { model.estimate.first { it is Estimate.Size } } } as Estimate.Size
        instrumentation.runOnMainSync { model.compress("slides-target") }
        val work = runBlocking { withTimeout(180_000) { model.work.first { it !is Work.Running && it !is Work.Idle } } }
        assertTrue("got ${(work as? Work.Failed)?.message ?: (work as? Work.Unchanged)?.message}", work is Work.Done)
        val saved = (work as Work.Done).saved
        try {
            Log.i("FolioRender", "slides target $target: promised ${promised.bytes}, made ${saved.size}")
            assertTrue("${saved.size} is over $target", saved.size <= target)
            assertTrue("promised ${promised.bytes}, made ${saved.size}", abs(promised.bytes - saved.size) <= saved.size / 4)
        } finally {
            context.contentResolver.delete(saved.uri, null, null)
            folder.deleteRecursively()
        }
    }

    @Test
    fun aWordFileWithABigPhotoGetsMuchSmallerAndKeepsItsPages() {
        val folder = File(context.cacheDir, "wordtest").apply {
            deleteRecursively()
            mkdirs()
        }
        val source = heavy(folder, "layout.docx", "heavy.docx", "word/media/photo99.jpeg")
        val model = WordCompressModel(context.applicationContext as Application)
        model.open(Uri.fromFile(source))
        val picked = runBlocking {
            withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.None } }
        }
        assertTrue("not accepted: ${(picked as? Picked.Refused)?.message}", picked is Picked.Ready)
        val pages = (picked as Picked.Ready).pages
        model.compress("word-smaller")
        val work = runBlocking { withTimeout(120_000) { model.work.first { it !is Work.Running && it !is Work.Idle } } }
        assertTrue("got ${(work as? Work.Failed)?.message ?: (work as? Work.Unchanged)?.message}", work is Work.Done)
        val saved = (work as Work.Done).saved
        try {
            Log.i("FolioRender", "word ${source.length()} -> ${saved.size}: ${work.note}")
            assertTrue("${source.length()} -> ${saved.size}", saved.size < source.length() / 3)
            assertTrue(saved.name, saved.name.endsWith(".docx"))
            val opened = DocumentOpener.open(context, saved.uri, saved.name)
            assertTrue("$opened", opened is OpenResult.Success)
            (opened as OpenResult.Success).document.use { assertEquals(pages, it.pageCount) }
        } finally {
            context.contentResolver.delete(saved.uri, null, null)
            folder.deleteRecursively()
        }
    }

    @Test
    fun eachOfficeCompressorTurnsTheOtherKindAway() {
        val folder = File(context.cacheDir, "wrongkind").apply {
            deleteRecursively()
            mkdirs()
        }
        val slides = heavySlides(folder)
        val model = WordCompressModel(context.applicationContext as Application)
        model.open(Uri.fromFile(slides))
        val picked = runBlocking {
            withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.None } }
        }
        assertEquals("Choose a Word file (.docx).", (picked as? Picked.Refused)?.message)
        folder.deleteRecursively()
    }

    @Test
    fun aPresentationWithABigPhotoGetsMuchSmaller() {
        val folder = File(context.cacheDir, "slidestest").apply {
            deleteRecursively()
            mkdirs()
        }
        val source = heavySlides(folder)
        val model = SlidesCompressModel(context.applicationContext as Application)
        model.open(Uri.fromFile(source))
        val picked = runBlocking {
            withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.None } }
        }
        assertTrue("not accepted: ${(picked as? Picked.Refused)?.message}", picked is Picked.Ready)
        model.compress("slides-smaller")
        val work = runBlocking { withTimeout(120_000) { model.work.first { it !is Work.Running && it !is Work.Idle } } }
        assertTrue("got ${(work as? Work.Failed)?.message ?: (work as? Work.Unchanged)?.message}", work is Work.Done)
        val saved = (work as Work.Done).saved
        try {
            Log.i("FolioRender", "slides ${source.length()} -> ${saved.size}: ${work.note}")
            assertTrue("${source.length()} -> ${saved.size}", saved.size < source.length() / 3)
        } finally {
            context.contentResolver.delete(saved.uri, null, null)
            folder.deleteRecursively()
        }
    }
}
