package com.tbtechs.folioreader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.ImagePdf
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfShrink
import com.tbtechs.folioreader.pdfkit.CompressSettings
import com.tbtechs.folioreader.tools.CompressModel
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.Work
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Random
import kotlin.math.abs

/** Shrinking real PDF files on a real Android runtime, and checking that they still look the same. */
@RunWith(AndroidJUnit4::class)
class CompressTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val folder = File(context.cacheDir, "compresstest").apply {
        deleteRecursively()
        mkdirs()
    }

    @After
    fun cleanUp() {
        folder.deleteRecursively()
    }

    /** A colour gradient with a little grain, which is what makes photographs large. */
    private fun photo(width: Int, height: Int): Bitmap {
        val random = Random(7)
        val colors = IntArray(width * height)
        for (y in 0 until height) {
            for (x in 0 until width) {
                val grain = random.nextInt(17) - 8
                colors[y * width + x] = Color.rgb(
                    (x * 230 / width + 12 + grain).coerceIn(0, 255),
                    (y * 230 / height + 12 + grain).coerceIn(0, 255),
                    (128 + grain).coerceIn(0, 255),
                )
            }
        }
        return Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888)
            .copy(Bitmap.Config.ARGB_8888, true)
            .apply { setHasAlpha(false) }
    }

    private fun <T> withPdf(file: File, block: (PdfFile) -> T): T =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
            PdfFile.open(descriptor).use(block)
        }

    private fun shrink(source: File, settings: CompressSettings, name: String): Pair<File, Int> {
        val target = File(folder, name)
        val started = System.currentTimeMillis()
        val report = withPdf(source) { PdfShrink.shrink(it, settings, File(folder, "work"), target) }
        assertNotNull(report)
        Log.i(
            "FolioRender",
            "shrink $name: ${source.length()} to ${target.length()} bytes, " +
                "${report!!.changed} of ${report.pictures} pictures, ${System.currentTimeMillis() - started} ms",
        )
        assertEquals("temporary files were left behind", 0, File(folder, "work").list()!!.size)
        return target to report.changed
    }

    private fun drawn(file: File, width: Int, height: Int): Bitmap = withPdf(file) { pdf ->
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        assertEquals(0, pdf.render(0, bitmap, 0, 0, width, height))
        bitmap
    }

    /** The average difference per colour channel between the two pages inside [area]. */
    private fun difference(a: Bitmap, b: Bitmap, area: RectF): Int {
        var total = 0L
        var count = 0
        for (y in area.top.toInt() until area.bottom.toInt() step 2) {
            for (x in area.left.toInt() until area.right.toInt() step 2) {
                val p = a.getPixel(x, y)
                val q = b.getPixel(x, y)
                total += abs(Color.red(p) - Color.red(q)) + abs(Color.green(p) - Color.green(q)) +
                    abs(Color.blue(p) - Color.blue(q))
                count += 3
            }
        }
        return (total / count).toInt()
    }

    /** A document made the way Android apps make them: the photo is stored without any loss. */
    private fun photoAndText(): File {
        val picture = photo(1600, 1200)
        val document = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { textSize = 24f }
        val first = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 1).create())
        first.canvas.drawText("Compress me", 72f, 72f, paint)
        first.canvas.drawBitmap(picture, null, RectF(72f, 100f, 312f, 280f), paint)
        document.finishPage(first)
        val second = document.startPage(PdfDocument.PageInfo.Builder(612, 792, 2).create())
        second.canvas.drawText("Second page", 72f, 72f, paint)
        document.finishPage(second)
        val file = File(folder, "photo.pdf")
        file.outputStream().use { document.writeTo(it) }
        document.close()
        return file
    }

    @Test
    fun theEstimateIsCloseToTheRealSize() {
        val source = photoAndText()
        val plain = File(folder, "plain.pdf")
        withPdf(source) { PdfShrink.unlocked(it, plain) }
        for (settings in listOf(CompressSettings.LIGHT, CompressSettings.BALANCED, CompressSettings.STRONG)) {
            val promised = PdfShrink.estimate(plain, settings)!!
            val (made, _) = shrink(source, settings, "estimate-${settings.dpi}.pdf")
            Log.i("FolioRender", "estimate ${settings.dpi}: promised $promised, made ${made.length()}")
            assertTrue("promised $promised, made ${made.length()}", abs(promised - made.length()) <= made.length() / 3 + 4096)
        }
    }

    @Test
    fun aLosslessPhotoIsMadeSmallerAndThePageStillLooksTheSame() {
        val source = photoAndText()
        val (balanced, changed) = shrink(source, CompressSettings.BALANCED, "balanced.pdf")
        assertTrue("no picture was changed", changed >= 1)
        assertTrue("only ${source.length()} to ${balanced.length()}", balanced.length() < source.length() / 5)
        withPdf(balanced) { pdf ->
            assertEquals(2, pdf.pageCount)
            assertTrue(pdf.textPage(0)!!.text.contains("Compress me"))
            assertTrue(pdf.textPage(1)!!.text.contains("Second page"))
        }
        val area = RectF(74f, 102f, 310f, 278f)
        val apart = difference(drawn(source, 612, 792), drawn(balanced, 612, 792), area)
        assertTrue("the picture changed by $apart on average", apart <= 12)

        val (strong, _) = shrink(source, CompressSettings.STRONG, "strong.pdf")
        assertTrue("strong ${strong.length()}, balanced ${balanced.length()}", strong.length() < balanced.length())
    }

    private fun finished(model: CompressModel): Work = runBlocking {
        withTimeout(90_000) { model.work.first { it !is Work.Running && it !is Work.Idle } }
    }

    private fun opened(model: CompressModel, file: File): Picked = runBlocking {
        model.open(Uri.fromFile(file))
        withTimeout(90_000) { model.source.first { it !is Picked.Checking && it !is Picked.None } }
    }

    @Test
    fun theCompressToolSavesASmallerCopyAndLeavesACompactFileAlone() {
        val application = context.applicationContext as Application
        val model = CompressModel(application)
        val source = photoAndText()
        val originalLength = source.length()
        val ready = opened(model, source)
        assertTrue(ready is Picked.Ready)
        assertEquals(2, (ready as Picked.Ready).pages)

        model.compress("compress-test")
        val done = finished(model)
        assertTrue("expected a saved file but got ${(done as? Work.Failed)?.message}", done is Work.Done)
        val saved = (done as Work.Done).saved
        val again = File(folder, "again.pdf")
        try {
            assertTrue(saved.size in 1 until originalLength / 5)
            assertTrue(done.note.orEmpty().contains("smaller"))
            DocumentOpener.openPdf(context, saved.uri, saved.name).use { assertEquals(2, it.pageCount) }
            assertEquals("the original was changed", originalLength, source.length())
            context.contentResolver.openInputStream(saved.uri)!!.use { input ->
                again.outputStream().use { input.copyTo(it) }
            }
        } finally {
            context.contentResolver.delete(saved.uri, null, null)
        }

        // A file the tool has already compressed has nothing left to gain: it is reported, not saved again.
        val second = CompressModel(application)
        assertTrue(opened(second, again) is Picked.Ready)
        second.compress("compress-test-again")
        val nothing = finished(second)
        if (nothing is Work.Done) {
            Log.i("FolioRender", "compressed a second time: ${nothing.note}")
            context.contentResolver.delete(nothing.saved.uri, null, null)
        }
        assertTrue("a compressed file was saved again", nothing is Work.Unchanged)
    }

    @Test
    fun aJpegPageIsStoredAgainAndStillLooksTheSame() {
        val jpeg = File(folder, "page.jpg")
        jpeg.outputStream().use { photo(1500, 2000).compress(Bitmap.CompressFormat.JPEG, 100, it) }
        val source = File(folder, "scan.pdf")
        ImagePdf().use { pdf ->
            ParcelFileDescriptor.open(jpeg, ParcelFileDescriptor.MODE_READ_ONLY).use {
                pdf.addJpeg(it, 300f, 400f, doubleArrayOf(300.0, 0.0, 0.0, 400.0, 0.0, 0.0))
            }
            ParcelFileDescriptor.open(
                source,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { pdf.save(it) }
        }
        val (small, changed) = shrink(source, CompressSettings.BALANCED, "scan-small.pdf")
        assertEquals(1, changed)
        assertTrue("only ${source.length()} to ${small.length()}", small.length() < source.length() / 4)
        val apart = difference(drawn(source, 300, 400), drawn(small, 300, 400), RectF(2f, 2f, 298f, 398f))
        assertTrue("the picture changed by $apart on average", apart <= 12)

        // Doing it again must not grow the file or blur it further.
        val (again, changedAgain) = shrink(small, CompressSettings.BALANCED, "scan-again.pdf")
        assertEquals(0, changedAgain)
        assertTrue(again.length() <= small.length() + 1024)
    }
}
