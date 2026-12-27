package com.tbtechs.folioreader

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.ImagePdf
import com.tbtechs.folioreader.tools.Margin
import com.tbtechs.folioreader.tools.MergeModel
import com.tbtechs.folioreader.tools.OrganizeModel
import com.tbtechs.folioreader.tools.PagePicturesModel
import com.tbtechs.folioreader.tools.PageSize
import com.tbtechs.folioreader.tools.Picked
import com.tbtechs.folioreader.tools.PicturesModel
import com.tbtechs.folioreader.tools.Quality
import com.tbtechs.folioreader.tools.Stage
import com.tbtechs.folioreader.tools.Work
import kotlinx.coroutines.flow.StateFlow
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
import kotlin.math.abs

/** The Tools tab's logic, run with real files on a real Android runtime. */
@RunWith(AndroidJUnit4::class)
class ToolsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val application = context.applicationContext as Application
    private val folder = File(context.cacheDir, "toolstest").apply {
        deleteRecursively()
        mkdirs()
    }
    private val written = mutableListOf<Uri>()

    @After
    fun cleanUp() {
        written.forEach { runCatching { context.contentResolver.delete(it, null, null) } }
        folder.deleteRecursively()
    }

    private suspend fun <T> StateFlow<T>.await(predicate: (T) -> Boolean): T =
        withTimeout(90_000) { first(predicate) }

    private fun jpegOf(bitmap: Bitmap, target: File) {
        target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
    }

    /** A PDF whose pages are 300 points tall and as wide as [widths] says, so each page can be told apart. */
    private fun makePdf(name: String, widths: List<Int>): Uri {
        val pixel = File(folder, "pixel.jpg")
        jpegOf(Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GRAY) }, pixel)
        val target = File(folder, name)
        ImagePdf().use { pdf ->
            for (width in widths) {
                ParcelFileDescriptor.open(pixel, ParcelFileDescriptor.MODE_READ_ONLY).use {
                    pdf.addJpeg(it, width.toFloat(), 300f, doubleArrayOf(width.toDouble(), 0.0, 0.0, 300.0, 0.0, 0.0))
                }
            }
            ParcelFileDescriptor.open(
                target,
                ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { pdf.save(it) }
        }
        return Uri.fromFile(target)
    }

    private fun widths(uri: Uri): List<Int> =
        DocumentOpener.openPdf(context, uri, "result.pdf").use { file ->
            List(file.pageCount) { file.width(it).toInt() }
        }

    private fun heights(uri: Uri): List<Int> =
        DocumentOpener.openPdf(context, uri, "result.pdf").use { file ->
            List(file.pageCount) { file.height(it).toInt() }
        }

    private fun saved(work: Work): Uri {
        assertTrue("expected a saved file but got ${(work as? Work.Failed)?.message}", work is Work.Done)
        return (work as Work.Done).saved.uri.also { written += it }
    }

    // ---- merge ----

    @Test
    fun mergeJoinsTheFilesInTheChosenOrder() = runBlocking {
        val first = makePdf("a.pdf", listOf(200, 210, 220))
        val second = makePdf("b.pdf", listOf(300, 310))
        val model = MergeModel(application)
        model.add(listOf(second, first))
        val items = model.items.await { list -> list.size == 2 && list.all { it.ready } }
        assertEquals(listOf(2, 3), items.map { it.pages })
        model.move(items[1].id, -1)
        model.items.await { list -> list.firstOrNull()?.pages == 3 }

        model.merge("Folio merge test")
        val result = saved(model.work.await { it is Work.Done || it is Work.Failed })
        assertEquals(listOf(200, 210, 220, 300, 310), widths(result))
    }

    @Test
    fun mergeRefusesToStartWithOneFile() = runBlocking {
        val model = MergeModel(application)
        model.add(listOf(makePdf("only.pdf", listOf(200))))
        model.items.await { list -> list.size == 1 && list.all { it.ready } }
        model.merge("never")
        assertEquals(Work.Idle, model.work.value)
    }

    @Test
    fun mergeReportsAFileThatIsNotAPdf() = runBlocking {
        val fake = File(folder, "fake.pdf").apply { writeText("this is just some text, not a PDF at all") }
        val model = MergeModel(application)
        model.add(listOf(Uri.fromFile(fake)))
        val items = model.items.await { list -> list.size == 1 && (list[0].problem != null || list[0].ready) }
        assertNotNull(items[0].problem)
    }

    // ---- organize ----

    @Test
    fun organizeReordersTurnsAndDeletesPages() = runBlocking {
        val source = makePdf("five.pdf", listOf(200, 210, 220, 230, 240))
        val model = OrganizeModel(application)
        model.choose(source)
        model.state.await { it.stage == Stage.Editing }
        fun order() = model.state.value.pages.map { it.source }

        model.toggle(3)
        model.move(-1)
        assertEquals(listOf(0, 1, 3, 2, 4), order())

        model.selectNone()
        model.toggle(4)
        model.moveTo(1)
        assertEquals(listOf(4, 0, 1, 3, 2), order())

        model.selectNone()
        model.toggle(1)
        model.rotate(1)
        assertEquals(1, model.state.value.pages.first { it.source == 1 }.turns)

        model.selectNone()
        model.toggle(0)
        model.delete()
        assertEquals(listOf(4, 1, 3, 2), order())
        model.undo()
        assertEquals(listOf(4, 0, 1, 3, 2), order())

        // Deleting every page is not allowed.
        model.selectAll()
        model.delete()
        assertEquals(5, model.state.value.pages.size)
        assertNotNull(model.state.value.message)

        model.save("Folio organize test", onlySelected = false)
        val all = saved(model.work.await { it is Work.Done || it is Work.Failed })
        // The turned page swaps its width and height.
        assertEquals(listOf(240, 200, 300, 230, 220), widths(all))
        assertEquals(listOf(300, 300, 210, 300, 300), heights(all))
        model.dismissWork()

        model.selectNone()
        model.toggle(2)
        model.toggle(3)
        model.save("Folio extract test", onlySelected = true)
        val some = saved(model.work.await { it is Work.Done || it is Work.Failed })
        assertEquals(listOf(230, 220), widths(some))
    }

    @Test
    fun organizeAddsPagesFromAPdfAPictureAndBlank() = runBlocking {
        val source = makePdf("two.pdf", listOf(200, 210))
        val other = makePdf("other.pdf", listOf(250, 260))
        val picture = File(folder, "picture.png")
        val bitmap = android.graphics.Bitmap.createBitmap(100, 100, android.graphics.Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(android.graphics.Color.RED)
        picture.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        val model = OrganizeModel(application)
        model.choose(source)
        model.state.await { it.stage == Stage.Editing }
        suspend fun added(count: Int) = model.state.await { !it.adding && it.pages.size == count }

        // After the selected page.
        model.toggle(0)
        model.addPdf(other)
        added(4)
        assertEquals(listOf(0, 2, 3, 1), model.state.value.pages.map { it.source })
        // The added pages are the ones selected now, so the next goes after them.
        model.addBlank()
        added(5)
        model.selectNone()
        model.addPicture(Uri.fromFile(picture))
        added(6)

        model.save("Folio insert test", onlySelected = false)
        val all = saved(model.work.await { it is Work.Done || it is Work.Failed })
        // The blank page is as large as the one before it; the square picture's page is as long as A4.
        assertEquals(listOf(200, 250, 260, 260, 210, 842), widths(all))
        model.dismissWork()

        // Undoing everything that was added leaves the file as it was.
        model.undo()
        model.undo()
        model.undo()
        assertEquals(listOf(0, 1), model.state.value.pages.map { it.source })
        model.save("Folio insert undone", onlySelected = false)
        assertEquals(listOf(200, 210), widths(saved(model.work.await { it is Work.Done || it is Work.Failed })))
        model.reset()
    }

    @Test
    fun organizeAsksForAPasswordAndTakesIt() = runBlocking {
        val encrypted = File(folder, "locked.pdf")
        InstrumentationRegistry.getInstrumentation().context.assets.open("encrypted.pdf").use { input ->
            encrypted.outputStream().use { input.copyTo(it) }
        }
        val model = OrganizeModel(application)
        model.choose(Uri.fromFile(encrypted))
        val asked = model.state.await { it.stage is Stage.Password }.stage as Stage.Password
        assertEquals(false, asked.wrong)
        model.unlock("not the password")
        val again = model.state.await { (it.stage as? Stage.Password)?.wrong == true }
        assertTrue(again.stage is Stage.Password)
        // The right password either opens the page list, or the file's own rules forbid rearranging.
        model.unlock("secret")
        val opened = model.state.await { it.stage == Stage.Editing || it.stage is Stage.Failed }
        if (opened.stage == Stage.Editing) {
            assertEquals(2, opened.pages.size)
            assertTrue(opened.encrypted)
        }
    }

    // ---- pictures ----

    private fun quadrants(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint()
        val colors = listOf(listOf(Color.RED, Color.GREEN), listOf(Color.BLUE, Color.YELLOW))
        for (row in 0..1) {
            for (column in 0..1) {
                paint.color = colors[row][column]
                canvas.drawRect(
                    column * width / 2f, row * height / 2f, (column + 1) * width / 2f, (row + 1) * height / 2f, paint,
                )
            }
        }
        return bitmap
    }

    private fun mirror(a: List<List<Int>>) = a.map { it.reversed() }
    private fun flip(a: List<List<Int>>) = a.reversed()
    private fun turn(a: List<List<Int>>) = List(a[0].size) { r -> List(a.size) { c -> a[a.size - 1 - c][r] } }

    /** What the picture looks like once the camera's orientation is applied, written from the EXIF definitions. */
    private fun upright(orientation: Int, a: List<List<Int>>): List<List<Int>> = when (orientation) {
        2 -> mirror(a)
        3 -> turn(turn(a))
        4 -> flip(a)
        5 -> turn(turn(turn(mirror(a))))
        6 -> turn(a)
        7 -> turn(mirror(a))
        8 -> turn(turn(turn(a)))
        else -> a
    }

    private fun close(expected: Int, actual: Int): Boolean =
        abs(Color.red(expected) - Color.red(actual)) < 60 &&
            abs(Color.green(expected) - Color.green(actual)) < 60 &&
            abs(Color.blue(expected) - Color.blue(actual)) < 60

    private fun render(uri: Uri): Bitmap =
        DocumentOpener.openPdf(context, uri, "result.pdf").use { file ->
            val width = 200
            val height = (width * file.height(0) / file.width(0)).toInt()
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                it.eraseColor(Color.WHITE)
                file.render(0, it, 0, 0, width, height)
            }
        }

    private fun convertOne(file: File, quality: Quality, page: PageSize = PageSize.PICTURE): Uri = runBlocking {
        val model = PicturesModel(application)
        model.change { it.copy(page = page, margin = Margin.NONE, quality = quality) }
        model.add(listOf(Uri.fromFile(file)))
        model.items.await { it.size == 1 }
        model.create("Folio picture test")
        saved(model.work.await { it is Work.Done || it is Work.Failed })
    }

    private fun checkOrientations(width: Int, height: Int, quality: Quality) {
        val colors = listOf(listOf(Color.RED, Color.GREEN), listOf(Color.BLUE, Color.YELLOW))
        for (orientation in 1..8) {
            val file = File(folder, "photo-$width-$orientation.jpg")
            jpegOf(quadrants(width, height), file)
            ExifInterface(file.path).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                saveAttributes()
            }
            val pdf = convertOne(file, quality)
            val page = render(pdf)
            val expected = upright(orientation, colors)
            val sideways = orientation in 5..8
            assertEquals("orientation $orientation is ${if (sideways) "portrait" else "landscape"}", sideways, page.height > page.width)
            for (row in 0..1) {
                for (column in 0..1) {
                    val pixel = page.getPixel((page.width * (2 * column + 1)) / 4, (page.height * (2 * row + 1)) / 4)
                    assertTrue(
                        "orientation $orientation, row $row column $column: expected ${Integer.toHexString(expected[row][column])} " +
                            "but found ${Integer.toHexString(pixel)}",
                        close(expected[row][column], pixel),
                    )
                }
            }
        }
    }

    @Test
    fun smallPhotosKeepTheirOrientationWhenPutInAsTheyAre() {
        checkOrientations(400, 300, Quality.HIGH)
    }

    @Test
    fun bigPhotosKeepTheirOrientationWhenScaledDown() {
        // Larger than the Small setting allows, so the picture is decoded and written again.
        checkOrientations(3000, 2000, Quality.SMALL)
    }

    @Test
    fun aPhotoComesOutOfAPdfByteForByte() = runBlocking {
        val file = File(folder, "photo.jpg")
        jpegOf(quadrants(400, 300), file)
        val pdf = convertOne(file, Quality.HIGH)
        val model = PagePicturesModel(application)
        model.open(pdf)
        model.source.await { it is Picked.Ready }
        model.change { it.copy(inside = true) }
        model.save("Folio taken picture")
        val out = saved(model.work.await { it is Work.Done || it is Work.Failed })
        val data = context.contentResolver.openInputStream(out)!!.use { it.readBytes() }
        assertTrue("${data.size} bytes, the photo had ${file.length()}", data.contentEquals(file.readBytes()))
    }

    @Test
    fun aPhotoFromTheCameraBecomesAPage() = runBlocking {
        val model = PicturesModel(application)
        val file = model.newPhoto()
        // The camera app writes through an address like this one.
        val address = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        context.contentResolver.openOutputStream(address)!!.use {
            quadrants(600, 400).compress(Bitmap.CompressFormat.JPEG, 90, it)
        }
        model.addPhoto(file)
        model.items.await { it.size == 1 }
        model.create("Folio camera test")
        val pdf = saved(model.work.await { it is Work.Done || it is Work.Failed })
        assertEquals(1, widths(pdf).size)
        model.reset()
        assertTrue("the photo was left behind", !file.exists())
    }

    @Test
    fun transparentPicturesGetAWhiteBackground() {
        val file = File(folder, "clear.png")
        file.outputStream().use {
            Bitmap.createBitmap(120, 80, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        val page = render(convertOne(file, Quality.STANDARD))
        val pixel = page.getPixel(page.width / 2, page.height / 2)
        assertTrue("found ${Integer.toHexString(pixel)}", close(Color.WHITE, pixel))
    }

    @Test
    fun picturesThatCannotBeReadAreLeftOutAndReported() = runBlocking {
        val good = File(folder, "good.jpg")
        jpegOf(quadrants(300, 200), good)
        val bad = File(folder, "bad.jpg").apply { writeText("not a picture") }
        val model = PicturesModel(application)
        model.add(listOf(Uri.fromFile(bad), Uri.fromFile(good)))
        model.items.await { it.size == 2 }
        model.create("Folio skip test")
        val done = model.work.await { it is Work.Done || it is Work.Failed }
        val uri = saved(done)
        assertEquals(1, widths(uri).size)
        assertNotNull((done as Work.Done).note)
    }

    @Test
    fun pageSizesAndMarginsAreApplied() {
        val file = File(folder, "wide.jpg")
        jpegOf(quadrants(600, 300), file)
        val pdf = convertOne(file, Quality.STANDARD, PageSize.A4)
        assertEquals(listOf(842), widths(pdf))
        assertEquals(listOf(595), heights(pdf))
    }
}
