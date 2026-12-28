package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.data.ThemeChoice
import com.tbtechs.folioreader.reader.ReaderActivity
import com.tbtechs.folioreader.tools.CompressModel
import com.tbtechs.folioreader.tools.Estimate
import com.tbtechs.folioreader.tools.PdfToWordModel
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.PicturesModel
import com.tbtechs.folioreader.tools.ResizeModel
import com.tbtechs.folioreader.tools.ToPdfModel
import com.tbtechs.folioreader.tools.Tool
import com.tbtechs.folioreader.tools.WordCompressModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

            // A conversion: one screen for both directions, turned round with the button between the sides.
            val pdf = File(folder, "sample.pdf")
            instrumentation.context.assets.open("basic.pdf").use { input -> pdf.outputStream().use { input.copyTo(it) } }
            fun toPdfModel(models: ViewModelProvider) = models["to-pdf-word", ToPdfModel::class.java]

            show(Tool.PDF_TO_WORD)
            shoot("screen-convert-empty")
            on { _, models -> models[PdfToWordModel::class.java].open(Uri.fromFile(pdf)) }
            shoot("screen-convert-chosen")
            on { _, models ->
                val model = models[PdfToWordModel::class.java]
                assertTrue("the PDF was read", model.source.value is Picked.Ready)
                assertNotNull("its first page was drawn", model.preview.value)
                assertTrue("the size was worked out", model.estimate.value is Estimate.Size)
                Log.i("FolioRender", "INFO estimate PDF to Word: ${model.estimate.value}")
            }

            tapSwap()
            shoot("screen-convert-swapped")
            on { _, models ->
                assertEquals(Tool.WORD_TO_PDF, models[MainModel::class.java].tool.value)
                assertEquals(Picked.None, toPdfModel(models).source.value)
                toPdfModel(models).open(Uri.fromFile(document))
            }
            shoot("screen-convert-back-chosen")
            on { _, models -> Log.i("FolioRender", "INFO estimate Word to PDF: ${toPdfModel(models).estimate.value}") }

            tapSwap()
            shoot("screen-convert-kept")
            on { _, models ->
                assertEquals(Tool.PDF_TO_WORD, models[MainModel::class.java].tool.value)
                assertTrue("swapping back keeps the PDF", models[PdfToWordModel::class.java].source.value is Picked.Ready)
                assertTrue("and the Word file", toPdfModel(models).source.value is Picked.Ready)
            }

            shell("input keyevent 4")
            Thread.sleep(1000)
            on { _, models ->
                assertNull("Back returns to the list", models[MainModel::class.java].tool.value)
                assertEquals(Picked.None, models[PdfToWordModel::class.java].source.value)
                assertEquals(Picked.None, toPdfModel(models).source.value)
            }

            // Typed text has a screen of its own with the same top.
            show(Tool.TEXT_TO_PDF)
            on { _, models -> models["to-pdf-text", ToPdfModel::class.java].type("A few words to make a page of.") }
            shoot("screen-text-typed")

            show(Tool.COMPRESS)
            on { _, models -> models[CompressModel::class.java].open(Uri.fromFile(pdf)) }
            shoot("screen-compress-chosen")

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

    @Test
    fun theReaderFilesAndSettingsCanBeLookedAt() {
        val folder = File(context.cacheDir, "screens-files").apply {
            deleteRecursively()
            mkdirs()
        }
        fun copy(asset: String, name: String) = File(folder, name).also { file ->
            instrumentation.context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
        }
        val report = copy("basic.pdf", "Annual report.pdf")
        val notes = copy("layout.docx", "Meeting notes.docx")
        val slides = copy("render.pptx", "Project plan.pptx")
        for ((file, shot) in listOf(slides to null, notes to null, report to "screen-reader")) {
            ActivityScenario.launch<ReaderActivity>(ReaderActivity.intent(context, Uri.fromFile(file), file.name)).use {
                if (shot == null) Thread.sleep(2000) else shoot(shot)
            }
        }

        val store = context.folio.settings
        val before = store.settings.value.theme
        try {
            for ((theme, suffix) in listOf(ThemeChoice.LIGHT to "", ThemeChoice.DARK to "-dark")) {
                store.update { it.copy(theme = theme) }
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    fun show(tab: Tab) = scenario.onActivity {
                        ViewModelProvider(it)[MainModel::class.java].tab.value = tab
                    }
                    shoot("screen-files$suffix")
                    show(Tab.SETTINGS)
                    shoot("screen-settings$suffix")
                    show(Tab.TOOLS)
                    shoot("screen-tools-theme$suffix")
                }
            }
        } finally {
            store.update { it.copy(theme = before) }
        }
        folder.deleteRecursively()
    }

    /** Presses the button between the two sides, the way a finger would. */
    private fun tapSwap() {
        fun find(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.contentDescription?.toString() == "Convert the other way") return node
            for (at in 0 until node.childCount) find(node.getChild(at))?.let { return it }
            return null
        }
        instrumentation.waitForIdleSync()
        var button = find(instrumentation.uiAutomation.rootInActiveWindow)
        assertNotNull("there is a swap button", button)
        while (button != null && !button.isClickable) button = button.parent
        assertTrue("it can be pressed", button!!.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
        Thread.sleep(500)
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
