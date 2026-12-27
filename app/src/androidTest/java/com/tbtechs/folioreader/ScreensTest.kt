package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.tools.PicturesModel
import com.tbtechs.folioreader.tools.ResizeModel
import com.tbtechs.folioreader.tools.Tool
import com.tbtechs.folioreader.tools.WordCompressModel
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32

/** Pictures of the real screens, written to the log so that they can be looked at after a CI run. */
@RunWith(AndroidJUnit4::class)
class ScreensTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun theScreensCanBeLookedAt() {
        val folder = File(context.cacheDir, "screens").apply {
            deleteRecursively()
            mkdirs()
        }
        val document = File(folder, "sample.docx")
        instrumentation.context.assets.open("layout.docx").use { input -> document.outputStream().use { input.copyTo(it) } }
        val picture = File(folder, "sample.png")
        val drawn = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        drawn.eraseColor(Color.rgb(40, 110, 200))
        picture.outputStream().use { drawn.compress(Bitmap.CompressFormat.PNG, 100, it) }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            fun on(block: (MainActivity, ViewModelProvider) -> Unit) =
                scenario.onActivity { block(it, ViewModelProvider(it)) }

            fun show(tool: Tool?) = on { _, models ->
                val main = models[MainModel::class.java]
                main.tab.value = Tab.TOOLS
                main.tool.value = tool
            }

            show(null)
            shoot("screen-tools")
            // Further down, where the two-way conversions are.
            repeat(3) { shell("input swipe 540 1900 540 300 200") }
            shoot("screen-tools-lower")

            show(Tool.COMPRESS_WORD)
            shoot("screen-word-empty")
            on { _, models -> models[WordCompressModel::class.java].open(Uri.fromFile(document)) }
            shoot("screen-word-chosen")

            show(Tool.PICTURES)
            shoot("screen-pictures-empty")
            on { _, models -> models[PicturesModel::class.java].add(listOf(Uri.fromFile(picture))) }
            shoot("screen-pictures-chosen")

            show(Tool.RESIZE)
            on { _, models -> models[ResizeModel::class.java].add(listOf(Uri.fromFile(picture))) }
            shoot("screen-resize")

            show(Tool.REMOVE_STAMPS)
            shoot("screen-take-off")
        }
        folder.deleteRecursively()
    }

    private fun shell(command: String) {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        // Reading to the end waits for the command to finish.
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    /** A small copy of what is on the screen, in the same log format as the render tests. */
    private fun shoot(name: String) {
        // Time for the screen to draw and for a chosen file to be read.
        instrumentation.waitForIdleSync()
        Thread.sleep(2500)
        val full = instrumentation.uiAutomation.takeScreenshot() ?: return
        val soft = full.copy(Bitmap.Config.ARGB_8888, false)
        val small = Bitmap.createScaledBitmap(soft, 360, soft.height * 360 / soft.width, true)
        val png = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val crc = CRC32().also { it.update(png) }.value
        Log.i("FolioRender", "BEGIN $name-${android.os.Build.VERSION.SDK_INT} ${png.size} ${crc.toString(16)}")
        for (piece in Base64.encodeToString(png, Base64.NO_WRAP).chunked(3000)) {
            Log.i("FolioRender", piece)
            Thread.sleep(8)
        }
        Log.i("FolioRender", "END $name-${android.os.Build.VERSION.SDK_INT}")
    }
}
