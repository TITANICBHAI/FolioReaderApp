package com.tbtechs.folioreader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaCodecList
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.heifwriter.HeifWriter
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.data.SettingsStore
import com.tbtechs.folioreader.tools.Estimate
import com.tbtechs.folioreader.tools.ModernPictures
import com.tbtechs.folioreader.tools.NewFormat
import com.tbtechs.folioreader.tools.NewSize
import com.tbtechs.folioreader.tools.ResizeModel
import com.tbtechs.folioreader.tools.SavedPdf
import com.tbtechs.folioreader.tools.Work
import com.tbtechs.folioreader.viewer.PageColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import java.io.File
import kotlin.math.abs

/** The picture tool on a real phone: every format, and the size it promises before saving. */
@RunWith(AndroidJUnit4::class)
class ResizeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val application = context.applicationContext as Application
    private val folder = File(context.cacheDir, "resizetest").apply {
        deleteRecursively()
        mkdirs()
    }
    private val made = ArrayList<Uri>()

    @After
    fun cleanUp() {
        made.forEach { context.contentResolver.delete(it, null, null) }
        folder.deleteRecursively()
    }

    /** A 400 by 200 picture: red on the left, blue on the right. */
    private fun picture(): Uri {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        for (x in 0 until 400) for (y in 0 until 200) bitmap.setPixel(x, y, if (x < 200) Color.RED else Color.BLUE)
        val file = File(folder, "two-colours.png")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return Uri.fromFile(file)
    }

    private fun loaded(): ResizeModel = runBlocking {
        val model = ResizeModel(application)
        model.add(listOf(picture()))
        withTimeout(30_000) { model.dimensions.first { it.isNotEmpty() } }
        model
    }

    private fun estimateOf(model: ResizeModel): Estimate.Size = runBlocking {
        withTimeout(60_000) { model.estimate.first { it is Estimate.Size || it is Estimate.Impossible } } as Estimate.Size
    }

    private fun saved(model: ResizeModel, name: String): SavedPdf = runBlocking {
        model.convert(name)
        val work = withTimeout(60_000) { model.work.first { it !is Work.Running && it !is Work.Idle } }
        assertTrue("expected a saved file but got ${(work as? Work.Failed)?.message}", work is Work.Done)
        (work as Work.Done).saved.also { made.add(it.uri) }
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun bytes(saved: SavedPdf) = context.contentResolver.openInputStream(saved.uri)!!.use { it.readBytes() }

    @Test
    fun everyFormatIsSavedAtThePromisedSize() {
        val endings = mapOf(
            NewFormat.JPG to ".jpg", NewFormat.PNG to ".png", NewFormat.WEBP to ".webp", NewFormat.GIF to ".gif",
            NewFormat.BMP to ".bmp", NewFormat.TIFF to ".tif", NewFormat.ICO to ".ico",
        )
        for ((format, ending) in endings) {
            val model = loaded()
            onMain { model.change { it.copy(format = format) } }
            val promised = estimateOf(model)
            val result = saved(model, "resize-${format.name}")
            assertTrue("${result.name} for $format", result.name.endsWith(ending))
            val data = bytes(result)
            assertEquals("$format", promised.bytes, data.size.toLong())
            // Android reads every one of these but TIFF, which CI checks with another program.
            if (format != NewFormat.TIFF) {
                val bitmap = BitmapFactory.decodeByteArray(data, 0, data.size)!!
                val wide = if (format == NewFormat.ICO) 256 else 400
                assertEquals("$format", wide, bitmap.width)
                assertTrue("$format is red on the left", Color.red(bitmap.getPixel(10, 10)) > 200)
                assertTrue("$format is blue on the right", Color.blue(bitmap.getPixel(wide - 10, 10)) > 200)
            }
        }
    }

    private fun hasEncoder(type: String) =
        MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { it.isEncoder && type in it.supportedTypes }

    /** What happens when each kind is tried, and which encoders there are: for reading a failed build. */
    private fun encoderReport(): String = buildString {
        for (kind in ModernPictures.Kind.entries) {
            val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED)
            try {
                val data = ModernPictures.write(context, kind, bitmap, 90)
                val back = BitmapFactory.decodeByteArray(data, 0, data.size)
                append("$kind wrote ${data.size} bytes, read back ${back?.width}x${back?.height}")
                append(" ${back?.getPixel(160, 120)?.let(Integer::toHexString)}\n")
                if (back == null) {
                    append(data.joinToString("") { "%02x".format(it) }.take(4000)).append('\n')
                    try {
                        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(data)))
                    } catch (e: Exception) {
                        append("ImageDecoder: $e\n")
                    }
                }
            } catch (e: Throwable) {
                append("$kind failed: ${(e.cause ?: e).stackTraceToString().take(1500)}\n")
            }
        }
        for (codec in MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos) {
            val types = codec.supportedTypes.filter { "hevc" in it || "av01" in it || "heic" in it }
            if (codec.isEncoder && types.isNotEmpty()) append("encoder ${codec.name} $types\n")
        }
    }

    /** Which sizes and settings give a HEIC that reads back: for finding out why one doesn't. */
    private fun sizeReport(broken: ByteArray): String = buildString {
        val sizes = listOf(512 to 512, 513 to 513, 640 to 480, 1024 to 1024, 1100 to 600, 1101 to 601)
        for ((w, h) in sizes) for (grid in listOf(true, false)) {
            val file = File(context.cacheDir, "report.heic")
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.RED)
            try {
                HeifWriter.Builder(file.path, w, h, HeifWriter.INPUT_MODE_BITMAP)
                    .setQuality(90).setMaxImages(1).setGridEnabled(grid).build().use {
                        it.start()
                        it.addBitmap(bitmap)
                        it.stop(30_000)
                    }
                val data = file.readBytes()
                val back = BitmapFactory.decodeByteArray(data, 0, data.size)
                append("SIZE ${w}x$h grid=$grid: ${data.size} bytes, read ${back?.width}x${back?.height}\n")
            } catch (e: Exception) {
                append("SIZE ${w}x$h grid=$grid: $e\n")
            } finally {
                file.delete()
            }
        }
        append("HEX ").append(broken.joinToString("") { "%02x".format(it) }.take(12_000))
    }

    @Test
    fun heicAndAvifAreWrittenWhereThePhoneCan() {
        // Where the phone has the encoder, a failure here means the writing is broken. Android 10's emulator has none.
        if (hasEncoder("video/hevc")) assertTrue(encoderReport(), ModernPictures.canWrite(context, ModernPictures.Kind.HEIC))
        // Android 16.0 (but not 16.1) writes an AVIF file with no picture in it: its muxer drops the decoder's notes.
        // There the app finds the file unreadable and does not offer AVIF.
        val brokenMuxer = Build.VERSION.SDK_INT == 36 && Build.VERSION.SDK_INT_FULL == Build.VERSION_CODES_FULL.BAKLAVA
        if (Build.VERSION.SDK_INT >= 34 && !brokenMuxer && hasEncoder("video/av01")) {
            assertTrue(encoderReport(), ModernPictures.canWrite(context, ModernPictures.Kind.AVIF))
        }
        for (format in listOf(NewFormat.HEIC, NewFormat.AVIF)) {
            val offered = ModernPictures.canWrite(context, format.needsEncoder!!)
            Log.i("FolioRender", "INFO $format offered on API ${Build.VERSION.SDK_INT}: $offered")
            if (!offered) continue
            // Odd sides, and more than one encoder tile in each direction.
            val model = loaded()
            onMain {
                model.change {
                    it.copy(format = format, size = NewSize.PIXELS, keepShape = false, width = "1101", height = "601")
                }
            }
            val promised = estimateOf(model)
            val result = saved(model, "resize-${format.name}")
            assertTrue("${result.name} for $format", result.name.endsWith(".${format.name.lowercase()}"))
            val data = bytes(result)
            // Encoders need not give the very same bytes twice.
            assertTrue("$format: ${promised.bytes} then ${data.size}", abs(promised.bytes - data.size) <= data.size / 10)
            val read = BitmapFactory.decodeByteArray(data, 0, data.size)
            assertTrue("$format of ${data.size} bytes can't be read. ${if (read == null) sizeReport(data) else ""}", read != null)
            val bitmap = read!!
            assertEquals("$format", 1101 to 601, bitmap.width to bitmap.height)
            assertTrue("$format is red on the left", Color.red(bitmap.getPixel(10, 10)) > 200)
            assertTrue("$format is blue on the right", Color.blue(bitmap.getPixel(1090, 590)) > 200)
        }
    }

    @Test
    fun onlyTheWidthIsNeeded() {
        val model = loaded()
        onMain { model.change { it.copy(format = NewFormat.PNG, size = NewSize.PIXELS).withWidth("100") } }
        assertEquals("100" to "50", model.choice.value.boxes(400, 200))
        val promised = estimateOf(model)
        assertEquals(100 to 50, promised.width to promised.height)
    }

    @Test
    fun pagesStartInTheirOwnColours() {
        context.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(PageColors.NORMAL, SettingsStore(context).settings.value.pageColors)
    }
}
