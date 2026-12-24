package com.tbtechs.folioreader

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Base64
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Draws PowerPoint slides on a real Android runtime and holds the pixels to expectations that were written
 * down apart from the drawing code: render.json belongs to render.pptx, and both were made together by a
 * script and checked against LibreOffice's drawing of the same deck before the app was held to them.
 *
 * Every picture drawn is also written to the log under the tag FolioRender, which the CI script copies into
 * the job log, so the slides can be looked at and not only counted.
 */
@RunWith(AndroidJUnit4::class)
class PptxRenderTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val opened = ArrayList<Document>()

    @After
    fun closeDocuments() {
        for (document in opened) {
            try {
                document.close()
            } catch (e: Exception) {
                // Nothing to learn from a failed close here.
            }
        }
        opened.clear()
    }

    @Test
    fun anOldFormatPresentationIsDrawn() {
        // The deck is kept zipped under another ending, so that the build does not unzip it by itself.
        val file = File(context.cacheDir, "fixture-old.ppt")
        instrumentation.context.assets.open("deck.pptz").use { input ->
            GZIPInputStream(input).use { zipped -> file.outputStream().use { zipped.copyTo(it) } }
        }
        val document = open("old.ppt", file)
        assertEquals(DocKind.SLIDES, document.kind)
        assertEquals(2, document.pageCount)
        assertEquals(720f, document.pageWidth(0), 0.5f)
        assertEquals(540f, document.pageHeight(0), 0.5f)

        // One pixel is one point, so the places below are the deck's own measurements.
        val first = draw(document, 0, 720)
        show("old-1", first)
        assertTrue("the first slide is blank", colours(first) > 8)

        val second = draw(document, 1, 720)
        show("old-2", second)
        assertEquals("the green box", "208040", hex(second.getPixel(90, 90)))
        assertEquals("the blue picture", "0000FF", hex(second.getPixel(504, 144)))
        assertEquals("the paper", "FFFFFF", hex(second.getPixel(360, 500)))

        // The caption's box spans x 72 to 648, so centred words are centred on 360.
        var left = 720
        var right = -1
        for (y in 288 until 360) {
            for (x in 72 until 648) {
                if (luma(second.getPixel(x, y)) < 128) {
                    left = minOf(left, x)
                    right = maxOf(right, x)
                }
            }
        }
        assertTrue("the caption was not drawn", right > left)
        assertTrue("the caption is not centred: it runs from $left to $right", abs((left + right) / 2 - 360) <= 6)
    }

    // ---------------------------------------------------------------------------------------- helpers

    private fun fixture(name: String): File {
        val target = File(context.cacheDir, "fixture-$name")
        instrumentation.context.assets.open(name).use { input ->
            target.outputStream().use { input.copyTo(it) }
        }
        return target
    }

    private fun asset(name: String): String = instrumentation.context.assets.open(name).bufferedReader().use { it.readText() }

    private fun checks(): List<JSONObject> {
        val list = JSONObject(asset("render.json")).getJSONArray("checks")
        return List(list.length()) { list.getJSONObject(it) }
    }

    private fun describe(result: OpenResult): String = when (result) {
        is OpenResult.Success -> "opened"
        is OpenResult.PasswordRequired -> "asked for a password"
        is OpenResult.Failure -> result.message
    }

    private fun open(name: String, file: File = fixture(name)): Document {
        val result = DocumentOpener.open(context, Uri.fromFile(file), name)
        val success = result as? OpenResult.Success ?: error("$name did not open: ${describe(result)}")
        opened.add(success.document)
        return success.document
    }

    private fun heightFor(document: Document, page: Int, width: Int): Int =
        (width * document.pageHeight(page) / document.pageWidth(page)).roundToInt().coerceAtLeast(1)

    /** The page as a picture [width] pixels wide. */
    private fun draw(document: Document, page: Int, width: Int): Bitmap {
        val height = heightFor(document, page, width)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        assertTrue("page ${page + 1} was not drawn", document.render(page, bitmap, 0, 0, width, height))
        return bitmap
    }

    /** Writes the picture to the log, in pieces, with a checksum so that the CI script's copy can be trusted. */
    private fun show(name: String, bitmap: Bitmap) {
        val png = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val crc = CRC32().also { it.update(png) }.value
        val encoded = Base64.encodeToString(png, Base64.NO_WRAP)
        Log.i(TAG, "BEGIN $name ${png.size} ${crc.toString(16)}")
        var start = 0
        while (start < encoded.length) {
            val end = minOf(start + CHUNK, encoded.length)
            Log.i(TAG, encoded.substring(start, end))
            start = end
            // The log is a small ring buffer; give the reader on the other end time to keep up.
            Thread.sleep(PAUSE_MS)
        }
        Log.i(TAG, "END $name")
    }

    private fun hex(color: Int) = "%02X%02X%02X".format(Color.red(color), Color.green(color), Color.blue(color))

    private fun parse(hex: String): Int =
        Color.rgb(hex.substring(0, 2).toInt(16), hex.substring(2, 4).toInt(16), hex.substring(4, 6).toInt(16))

    private fun near(a: Int, b: Int, tolerance: Int) =
        abs(Color.red(a) - Color.red(b)) <= tolerance &&
            abs(Color.green(a) - Color.green(b)) <= tolerance &&
            abs(Color.blue(a) - Color.blue(b)) <= tolerance

    private fun luma(color: Int) = 0.3 * Color.red(color) + 0.59 * Color.green(color) + 0.11 * Color.blue(color)

    private fun colours(bitmap: Bitmap): Int {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        pixels.sort()
        var count = 0
        for (i in pixels.indices) if (i == 0 || pixels[i] != pixels[i - 1]) count++
        return count
    }

    /** How many pixels of [a] differ by more than [tolerance] in some colour from the ones at the same place in [b]. */
    private fun differing(a: Bitmap, b: Bitmap, tolerance: Int = 8): Int {
        val w = a.width
        val h = a.height
        val first = IntArray(w * h)
        val second = IntArray(w * h)
        a.getPixels(first, 0, w, 0, 0, w, h)
        b.getPixels(second, 0, w, 0, 0, w, h)
        var count = 0
        for (i in first.indices) if (!near(first[i], second[i], tolerance)) count++
        return count
    }

    /** Where [a] and [b] differ and by how much, in words, for a message. */
    private fun worstDifference(a: Bitmap, b: Bitmap): String {
        val w = a.width
        val h = a.height
        val first = IntArray(w * h)
        val second = IntArray(w * h)
        a.getPixels(first, 0, w, 0, 0, w, h)
        b.getPixels(second, 0, w, 0, 0, w, h)
        var worst = 0
        var worstAt = 0
        var left = w
        var top = h
        var right = -1
        var bottom = -1
        for (i in first.indices) {
            val p = first[i]
            val q = second[i]
            val d = maxOf(abs(Color.red(p) - Color.red(q)), abs(Color.green(p) - Color.green(q)), abs(Color.blue(p) - Color.blue(q)))
            if (d > 8) {
                left = minOf(left, i % w)
                right = maxOf(right, i % w)
                top = minOf(top, i / w)
                bottom = maxOf(bottom, i / w)
            }
            if (d > worst) {
                worst = d
                worstAt = i
            }
        }
        if (right < 0) return "(no pixel differs by more than 8)"
        return "(they differ in x $left to $right, y $top to $bottom; most at (${worstAt % w}, ${worstAt / w}) by $worst: " +
            "${hex(first[worstAt])} against ${hex(second[worstAt])})"
    }

    /** The lowest row of ink of every line of text between [x0] and [x1], looking at the rows [y0] until [y1]. */
    private fun lineBottoms(bitmap: Bitmap, x0: Int, x1: Int, y0: Int, y1: Int): List<Int> {
        val bottoms = ArrayList<Int>()
        val row = IntArray(x1 - x0)
        var inLine = false
        var last = y0
        var blank = 0
        for (y in y0 until minOf(y1, bitmap.height)) {
            bitmap.getPixels(row, 0, row.size, x0, y, row.size, 1)
            if (row.any { luma(it) < 128 }) {
                inLine = true
                last = y
                blank = 0
            } else if (inLine && ++blank >= 3) {
                bottoms.add(last)
                inLine = false
            }
        }
        if (inLine) bottoms.add(last)
        return bottoms
    }

    /** What is wrong with [bitmap] (a picture of a slide of [document]) according to [check], or null. */
    private fun verify(document: Document, bitmap: Bitmap, check: JSONObject): String? {
        val kind = check.getString("kind")
        val what = check.getString("what")
        val slide = check.getInt("slide")
        return when (kind) {
            "text" -> {
                val wanted = check.getString("contains")
                val found = document.textPage(slide)?.text.orEmpty()
                if (found.contains(wanted)) null else "$what: '$wanted' is not in the text '$found'"
            }
            "link" -> {
                val uri = check.getString("uri")
                if (document.links(slide).any { it.uri == uri }) null else "$what: no link to $uri"
            }
            "pixel" -> {
                val scale = bitmap.width / 10.0
                val x = (check.getDouble("x") * scale).toInt()
                val y = (check.getDouble("y") * scale).toInt()
                val got = bitmap.getPixel(x, y)
                val wanted = check.getString("rgb")
                val tolerance = check.getInt("tol")
                if (near(got, parse(wanted), tolerance)) null else "$what: got ${hex(got)} at ($x, $y), wanted $wanted within $tolerance"
            }
            "ink", "clear", "mix" -> verifyArea(bitmap, check, kind, what)
            else -> "$what: unknown kind of check '$kind'"
        }
    }

    private fun verifyArea(bitmap: Bitmap, check: JSONObject, kind: String, what: String): String? {
        val scale = bitmap.width / 10.0
        val box = check.getJSONArray("box")
        val x0 = (box.getDouble(0) * scale).toInt()
        val y0 = (box.getDouble(1) * scale).toInt()
        val x1 = (box.getDouble(2) * scale).toInt()
        val y1 = (box.getDouble(3) * scale).toInt()
        val w = x1 - x0
        val h = y1 - y0
        if (w <= 0 || h <= 0 || x1 > bitmap.width || y1 > bitmap.height) return "$what: the area ($x0, $y0, $x1, $y1) is not on the slide"
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, x0, y0, w, h)
        return when (kind) {
            "ink" -> {
                val dark = pixels.count { luma(it) < 100 }
                val wanted = check.getInt("min")
                if (dark >= wanted) null else "$what: $dark dark pixels in ($x0, $y0, $x1, $y1), wanted at least $wanted"
            }
            "clear" -> {
                val tolerance = check.getInt("tol")
                val bad = pixels.count { !near(it, Color.WHITE, tolerance) }
                if (bad == 0) null else "$what: $bad pixels in ($x0, $y0, $x1, $y1) are not white"
            }
            else -> {
                val first = check.getString("a")
                val second = check.getString("b")
                val tolerance = check.getInt("tol")
                val wanted = check.getInt("min")
                val withFirst = pixels.count { near(it, parse(first), tolerance) }
                val withSecond = pixels.count { near(it, parse(second), tolerance) }
                if (withFirst >= wanted && withSecond >= wanted) {
                    null
                } else {
                    "$what: $withFirst pixels near $first and $withSecond near $second in ($x0, $y0, $x1, $y1), wanted $wanted of each"
                }
            }
        }
    }

    private fun fail(problems: List<String>, title: String) {
        for (problem in problems) Log.i(TAG, "PROBLEM $title: $problem")
        assertTrue("$title:\n" + problems.joinToString("\n"), problems.isEmpty())
    }

    /** Draws slide [slide] of render.pptx and holds it to every check that is written for it. */
    private fun checkSlide(slide: Int) {
        val document = open("render.pptx")
        val started = System.nanoTime()
        val bitmap = draw(document, slide, 1000)
        val millis = (System.nanoTime() - started) / 1_000_000
        show("render-${slide + 1}", bitmap)
        val mine = checks().filter { it.getInt("slide") == slide }
        Log.i(TAG, "TIME slide ${slide + 1} drawn in $millis ms, ${mine.size} checks")
        assertTrue("slide ${slide + 1} has no checks", mine.isNotEmpty())
        assertTrue("slide ${slide + 1} took $millis ms to draw", millis < 20_000)
        val problems = ArrayList<String>()
        for (check in mine) verify(document, bitmap, check)?.let { problems.add(it) }
        fail(problems, "slide ${slide + 1}: ${problems.size} of ${mine.size} checks failed")
    }

    /** A copy of [document] as a PDF made the way printing makes it. */
    private fun printed(document: Document): File {
        val pdf = PdfDocument()
        try {
            for (page in 0 until document.pageCount) {
                val info = PdfDocument.PageInfo.Builder(
                    document.pageWidth(page).roundToInt(), document.pageHeight(page).roundToInt(), page + 1,
                ).create()
                val sheet = pdf.startPage(info)
                document.draw(page, sheet.canvas)
                pdf.finishPage(sheet)
            }
            val file = File(context.cacheDir, "printed.pdf")
            file.outputStream().use { pdf.writeTo(it) }
            return file
        } finally {
            pdf.close()
        }
    }

    // ------------------------------------------------------------------------- one test per slide

    @Test
    fun slide1ShapesAndFills() = checkSlide(0)

    @Test
    fun slide2Text() = checkSlide(1)

    @Test
    fun slide3Lists() = checkSlide(2)

    @Test
    fun slide4Pictures() = checkSlide(3)

    @Test
    fun slide5PictureBackground() = checkSlide(4)

    @Test
    fun slide6Table() = checkSlide(5)

    @Test
    fun slide7ChartAndGroups() = checkSlide(6)

    // ---------------------------------------------------------------------------- the whole deck

    @Test
    fun theDeckIsReadAsSlides() {
        val document = open("render.pptx")
        assertEquals(DocKind.SLIDES, document.kind)
        assertEquals(7, document.pageCount)
        assertEquals(720f, document.pageWidth(0), 0.5f)
        assertEquals(540f, document.pageHeight(0), 0.5f)
        assertEquals(
            listOf("Slide 1", "Probe Title Text", "Lists", "Slide 4", "Slide 5", "Slide 6", "Slide 7"),
            document.outline().map { it.title },
        )
        assertEquals((0 until 7).toList(), document.outline().map { it.page })
        assertEquals("This presentation has charts that can't be shown.", document.notice)
        assertTrue(document.properties().toString(), document.properties().any { it.first == "Slides" && it.second == "7" })
        assertTrue(document.canCopy)
        assertTrue(document.canPrint)
    }

    @Test
    fun theSampleDecksOpenAndDraw() {
        val expected = listOf(
            Triple("basic.pptx", 3, listOf("Quarterly Review", "Prepared by Folio", "Agenda", "Welcome", "Results in detail", "Rounded")),
            Triple("roundtrip.pptx", 3, listOf("Quarterly Review", "Prepared by Folio", "Agenda", "Welcome", "Results in detail", "Rounded")),
            Triple("special.pptx", 1, listOf("Vertical", "Columns of text")),
        )
        val problems = ArrayList<String>()
        for ((name, pages, words) in expected) {
            val document = open(name)
            if (document.kind != DocKind.SLIDES) problems.add("$name is read as ${document.kind}")
            if (document.pageCount != pages) problems.add("$name has ${document.pageCount} slides, wanted $pages")
            val everything = StringBuilder()
            for (page in 0 until minOf(pages, document.pageCount)) {
                val bitmap = draw(document, page, 640)
                show("${name.substringBeforeLast('.')}-${page + 1}", bitmap)
                val count = colours(bitmap)
                if (count < 3) problems.add("$name slide ${page + 1} drew only $count colours")
                everything.append(document.textPage(page)?.text.orEmpty()).append('\n')
            }
            for (word in words) {
                if (!everything.contains(word)) problems.add("$name: '$word' is not in the text of the slides")
            }
        }
        fail(problems, "${problems.size} problems with the sample decks")
    }

    @Test
    fun smallPicturesOfEverySlideWork() {
        val document = open("render.pptx")
        val problems = ArrayList<String>()
        for (width in listOf(1, 2, 7, 30, 120)) {
            for (page in 0 until document.pageCount) {
                try {
                    draw(document, page, width)
                } catch (e: Throwable) {
                    problems.add("slide ${page + 1} at $width pixels wide: $e")
                }
            }
        }
        fail(problems, "${problems.size} slides could not be drawn small")
    }

    @Test
    fun aZoomedInTileMatchesTheSameAreaOfTheWholeSlide() {
        val document = open("render.pptx")
        val width = 2000
        val problems = ArrayList<String>()
        for (page in 0 until document.pageCount) {
            val height = heightFor(document, page, width)
            val whole = draw(document, page, width)
            val tile = Bitmap.createBitmap(500, 400, Bitmap.Config.ARGB_8888)
            if (!document.render(page, tile, 700, 500, width, height)) {
                problems.add("slide ${page + 1}: the tile was not drawn")
                continue
            }
            val same = Bitmap.createBitmap(whole, 700, 500, 500, 400)
            // Older versions of Android blend a stretched picture in sixteen steps from one pixel to the next, so
            // where a small picture is stretched twenty times a sharp edge can move by one step between two ways of
            // drawing it. A step is about 16 in a colour; anything bigger is a real difference.
            val small = differing(tile, same, 8)
            val wrong = differing(tile, same, 24)
            Log.i(TAG, "INFO slide ${page + 1}: $small of 200000 tile pixels differ by more than 8, $wrong by more than 24")
            if (wrong > 20) {
                problems.add("slide ${page + 1}: $wrong of 200000 pixels of the tile differ from the whole slide ${worstDifference(tile, same)}")
                show("tile-${page + 1}", tile)
                show("whole-${page + 1}", same)
            }
            whole.recycle()
        }
        fail(problems, "${problems.size} slides drew differently in a tile")
    }

    @Test
    fun theLinesOfAColumnOfTextAreEvenlySpaced() {
        // A paragraph of twelve short phrases in two columns: the lines of one column must be one line height apart.
        val document = open("special.pptx")
        val bitmap = draw(document, 0, 2000)
        show("special-columns", bitmap)
        val problems = ArrayList<String>()
        for ((name, left, right) in listOf(Triple("left column", 230, 670), Triple("right column", 730, 1170))) {
            val bottoms = lineBottoms(bitmap, left, right, 690, 1140)
            val pitches = bottoms.zipWithNext { a, b -> b - a }
            Log.i(TAG, "INFO $name: lines end at $bottoms, so they are $pitches apart")
            if (bottoms.size < 3) {
                problems.add("the $name has ${bottoms.size} lines of text, three or more were expected")
            } else if (pitches.max() - pitches.min() > 2) {
                problems.add("the $name has lines $pitches pixels apart; one line height each was expected")
            }
        }
        fail(problems, "the lines of text are not evenly spaced")
    }

    @Test
    fun aCroppedPictureHasNothingBlendedInAtItsEdges() {
        // The cropped picture of slide 4 shows only the yellow quarter of a picture of four colours. Its first
        // column and row must be yellow too, and not tinted by the quarters that were cut off next to them.
        val document = open("render.pptx")
        val bitmap = draw(document, 3, 1000)
        val problems = ArrayList<String>()
        val yellow = parse("FFC000")
        for (i in 0 until 3) {
            val left = bitmap.getPixel(255 + i, 130)
            val top = bitmap.getPixel(355, 30 + i)
            if (!near(left, yellow, 16)) problems.add("column ${i + 1} of the cropped picture is ${hex(left)}, not yellow")
            if (!near(top, yellow, 16)) problems.add("row ${i + 1} of the cropped picture is ${hex(top)}, not yellow")
        }
        fail(problems, "the edges of a cropped picture are blended")
    }

    @Test
    fun theTextLayerSitsWhereTheLettersAreDrawn() {
        val document = open("render.pptx")
        val page = 1
        val bitmap = draw(document, page, 1000)
        val layer = document.textPage(page) ?: error("slide 2 has no text")
        val pixelsPerPoint = bitmap.width / document.pageWidth(page)
        val problems = ArrayList<String>()
        for (word in listOf("Probe", "Title", "Text", "Left", "aligned", "Centered", "Right", "Bottom", "Middle")) {
            val start = layer.text.indexOf(word)
            if (start < 0) {
                problems.add("'$word' is not in the text layer")
                continue
            }
            for (i in start until start + word.length) {
                val left = (layer.left(i) * pixelsPerPoint).toInt().coerceAtLeast(0)
                val top = (layer.top(i) * pixelsPerPoint).toInt().coerceAtLeast(0)
                val right = ceil(layer.right(i) * pixelsPerPoint).toInt().coerceAtMost(bitmap.width)
                val bottom = ceil(layer.bottom(i) * pixelsPerPoint).toInt().coerceAtMost(bitmap.height)
                if (right <= left || bottom <= top) {
                    problems.add("'$word': the letter '${layer.text[i]}' has no box")
                    continue
                }
                val w = right - left
                val h = bottom - top
                val pixels = IntArray(w * h)
                bitmap.getPixels(pixels, 0, w, left, top, w, h)
                val dark = pixels.count { luma(it) < 100 }
                if (dark < 2) problems.add("'$word': the box of '${layer.text[i]}' ($left, $top, $right, $bottom) holds $dark dark pixels")
            }
        }
        fail(problems, "${problems.size} letters are not where the text layer says")
    }

    // --------------------------------------------------------------------------------- odd cases

    @Test
    fun oddRequestsAreAnsweredWithoutCrashing() {
        val document = open("render.pptx")
        val bitmap = Bitmap.createBitmap(50, 50, Bitmap.Config.ARGB_8888)
        assertFalse(document.render(-1, bitmap, 0, 0, 50, 50))
        assertFalse(document.render(document.pageCount, bitmap, 0, 0, 50, 50))
        assertTrue(document.render(0, bitmap, 100000, 100000, 1000, 750))
        assertNull(document.textPage(-1))
        assertNull(document.textPage(document.pageCount))
        assertTrue(document.links(99).isEmpty())
    }

    @Test
    fun aCutOffFileFailsCleanly() {
        val bytes = fixture("render.pptx").readBytes()
        val cut = File(context.cacheDir, "cut.pptx")
        cut.writeBytes(bytes.copyOf(bytes.size / 2))
        val result = DocumentOpener.open(context, Uri.fromFile(cut), "cut.pptx")
        assertTrue(describe(result), result is OpenResult.Failure)
    }

    @Test
    fun aFileWithDamagedPartsIsRefusedOrDrawnWithoutCrashing() {
        val bytes = fixture("render.pptx").readBytes()
        val damaged = bytes.copyOf()
        for (i in bytes.size / 3 until bytes.size / 3 + 3000) damaged[i] = 0
        val file = File(context.cacheDir, "damaged.pptx")
        file.writeBytes(damaged)
        val result = DocumentOpener.open(context, Uri.fromFile(file), "damaged.pptx")
        if (result is OpenResult.Success) {
            opened.add(result.document)
            val problems = ArrayList<String>()
            for (page in 0 until result.document.pageCount) {
                try {
                    val bitmap = Bitmap.createBitmap(200, 150, Bitmap.Config.ARGB_8888)
                    if (!result.document.render(page, bitmap, 0, 0, 200, 150)) problems.add("slide ${page + 1} was not drawn")
                    result.document.textPage(page)
                    result.document.links(page)
                } catch (e: Throwable) {
                    problems.add("slide ${page + 1}: $e")
                }
            }
            fail(problems, "${problems.size} slides of the damaged file threw")
        } else {
            Log.i(TAG, "INFO the damaged file was refused: ${describe(result)}")
        }
    }

    @Test
    fun drawingFromSeveralThreadsAtOnceWorks() {
        val document = open("render.pptx")
        val failures = ConcurrentLinkedQueue<String>()
        val threads = List(4) { index ->
            Thread {
                try {
                    for (round in 0 until 6) {
                        val page = (index + round) % document.pageCount
                        val bitmap = Bitmap.createBitmap(200, 150, Bitmap.Config.ARGB_8888)
                        if (!document.render(page, bitmap, 0, 0, 200, 150)) failures.add("slide ${page + 1} was not drawn")
                        document.textPage(page)
                    }
                } catch (e: Throwable) {
                    failures.add(e.toString())
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join(60_000) }
        fail(failures.toList(), "${failures.size} failures while drawing from several threads")
    }

    // ----------------------------------------------------------------- printing to PDF

    @Test
    fun aPrintedCopyLooksLikeTheSlides() {
        val slides = open("render.pptx")
        val pdf = open("printed.pdf", printed(slides))
        assertEquals(DocKind.PDF, pdf.kind)
        assertEquals(slides.pageCount, pdf.pageCount)
        val pictures = HashMap<Int, Bitmap>()
        val problems = ArrayList<String>()
        var count = 0
        for (check in checks()) {
            val kind = check.getString("kind")
            if (kind == "text" || kind == "link") continue
            val slide = check.getInt("slide")
            val bitmap = pictures.getOrPut(slide) { draw(pdf, slide, 1000).also { show("printed-${slide + 1}", it) } }
            count++
            verify(pdf, bitmap, check)?.let { problems.add("slide ${slide + 1}: $it") }
        }
        fail(problems, "${problems.size} of $count checks failed on the printed copy")
    }

    @Test
    fun aPrintedCopyCanBeSearched() {
        val slides = open("render.pptx")
        val pdf = open("printed.pdf", printed(slides))
        val problems = ArrayList<String>()
        for (check in checks()) {
            if (check.getString("kind") != "text") continue
            verify(pdf, draw(pdf, check.getInt("slide"), 100), check)?.let { problems.add(it) }
        }
        fail(problems, "${problems.size} texts are missing from the printed copy")
    }

    private companion object {
        const val TAG = "FolioRender"
        const val CHUNK = 3000
        const val PAUSE_MS = 8L
    }
}
