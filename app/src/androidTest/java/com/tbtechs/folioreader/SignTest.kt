package com.tbtechs.folioreader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.tools.Ink
import com.tbtechs.folioreader.tools.InkPoint
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.SignModel
import com.tbtechs.folioreader.tools.Signature
import com.tbtechs.folioreader.tools.Work
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import kotlin.math.abs

/** Signing a PDF, run the way its screen runs it: the ink has to land where it was put. */
@RunWith(AndroidJUnit4::class)
class SignTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val application = context.applicationContext as Application
    private val folder = File(context.cacheDir, "signtest").apply {
        deleteRecursively()
        mkdirs()
    }
    private val made = ArrayList<Uri>()

    @After
    fun cleanUp() {
        made.forEach { context.contentResolver.delete(it, null, null) }
        File(context.filesDir, "signature.png").delete()
        folder.deleteRecursively()
    }

    private fun asset(name: String): File {
        val file = File(folder, name)
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
        return file
    }

    private fun drawn(pdf: PdfFile, page: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(pdf.width(page).toInt(), pdf.height(page).toInt(), Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        PdfException.check(pdf.render(page, bitmap, 0, 0, bitmap.width, bitmap.height))
        return bitmap
    }

    /** The box around every pixel that is not the same in the two pictures. */
    private fun changed(before: Bitmap, after: Bitmap): Rect? {
        var box: Rect? = null
        for (y in 0 until before.height) {
            for (x in 0 until before.width) {
                if (before.getPixel(x, y) != after.getPixel(x, y)) {
                    box = box?.apply { union(x, y, x + 1, y + 1) } ?: Rect(x, y, x + 1, y + 1)
                }
            }
        }
        return box
    }

    private fun zigzag(): Bitmap {
        val stroke = listOf(InkPoint(100f, 100f), InkPoint(200f, 200f), InkPoint(300f, 100f), InkPoint(500f, 200f))
        return checkNotNull(Signature.drawn(listOf(stroke), 600, 300, Ink.BLACK))
    }

    private fun signs(page: Int, expectedPage: Int, name: String) {
        val source = Uri.fromFile(asset("basic.pdf"))
        val plain = DocumentOpener.openPdf(context, source, "basic.pdf").use { pdf -> List(3) { drawn(pdf, it) } }
        val model = SignModel(application)
        runBlocking {
            model.open(source)
            withTimeout(90_000) { model.source.first { it is Picked.Ready } }
        }
        model.use(zigzag())
        model.change { it.copy(page = page, x = 0.6f, y = 0.3f, width = 0.3f) }
        model.sign(name)
        val work = runBlocking { withTimeout(90_000) { model.work.first { it !is Work.Running && it !is Work.Idle } } }
        assertTrue("got ${(work as? Work.Failed)?.message}", work is Work.Done)
        val saved = (work as Work.Done).saved.also { made.add(it.uri) }

        DocumentOpener.openPdf(context, saved.uri, saved.name).use { pdf ->
            assertEquals(3, pdf.pageCount)
            for (index in 0 until 3) {
                val now = drawn(pdf, index)
                if (index != expectedPage) {
                    assertTrue("page $index changed", now.sameAs(plain[index]))
                    continue
                }
                val box = checkNotNull(changed(plain[index], now)) { "no ink on page $index" }
                val wide = now.width
                val high = now.height
                assertTrue("$box on $wide x $high", abs(box.exactCenterX() - 0.6f * wide) < 6)
                assertTrue("$box on $wide x $high", abs(box.exactCenterY() - 0.3f * high) < 6)
                assertTrue("$box on $wide x $high", abs(box.width() - 0.3f * wide) < 8)
            }
        }
    }

    @Test
    fun theSignatureLandsWhereItWasPutOnATurnedPage() = signs(page = 1, expectedPage = 1, name = "sign-turned")

    @Test
    fun theLastPageIsSignedUnlessAnotherIsChosen() = signs(page = -1, expectedPage = 2, name = "sign-last")

    @Test
    fun aPhotoOfInkOnPaperBecomesASignature() {
        fun photo(name: String, ink: Boolean): Uri {
            val bitmap = Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(225, 222, 215))
            if (ink) {
                val pen = Paint().apply {
                    color = Color.rgb(30, 30, 60)
                    strokeWidth = 12f
                }
                Canvas(bitmap).drawLine(200f, 150f, 600f, 250f, pen)
            }
            val file = File(folder, name)
            file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 92, it) }
            return Uri.fromFile(file)
        }

        val model = SignModel(application)
        model.forgetSignature()
        assertFalse(runBlocking { model.usePhoto(photo("blank.jpg", ink = false)) })
        assertNull(model.signature.value)
        assertTrue(runBlocking { model.usePhoto(photo("ink.jpg", ink = true)) })
        val signature = model.signature.value
        assertNotNull(signature)
        assertTrue("not cut to the ink: ${signature!!.width} x ${signature.height}", signature.width in 390..430)
        assertTrue("not cut to the ink: ${signature.width} x ${signature.height}", signature.height in 95..135)
        assertEquals("the paper is still there", 0, Color.alpha(signature.getPixel(signature.width - 1, 0)))
    }
}
