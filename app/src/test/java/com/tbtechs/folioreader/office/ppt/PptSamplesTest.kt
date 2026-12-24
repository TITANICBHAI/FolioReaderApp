package com.tbtechs.folioreader.office.ppt

import com.tbtechs.folioreader.office.AutoShape
import com.tbtechs.folioreader.office.PictureShape
import com.tbtechs.folioreader.office.TestFiles
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Reads every .ppt file of a folder of samples, named by the PPT_SAMPLES environment variable. The
 * build fetches the public samples of the Apache POI project; without the variable this does nothing.
 */
class PptSamplesTest {
    @Test
    fun everySampleIsReadOrRefused() {
        val folder = System.getenv("PPT_SAMPLES")?.let(::File)
        assumeTrue(folder != null && folder.isDirectory)
        val files = folder!!.listFiles { f -> f.name.endsWith(".ppt", ignoreCase = true) }!!.sortedBy { it.name }
        assertTrue("no samples in $folder", files.size > 50)

        val presets = TestFiles.presets()
        val report = StringBuilder()
        val failures = ArrayList<String>()
        for (file in files) {
            // Some samples were made by a fuzzer to be as broken as possible.
            val broken = file.name.startsWith("clusterfuzz") || file.name.startsWith("crash")
            val started = System.nanoTime()
            try {
                PptReader.open(file, presets).use { deck ->
                    var shapes = 0
                    var characters = 0
                    var pictures = 0
                    var unreadable = 0
                    var damaged = 0
                    for (i in 0 until deck.slideCount) {
                        try {
                            val slide = deck.slide(i)
                            shapes += slide.shapes.size
                            for (shape in slide.shapes) {
                                if (shape is AutoShape) characters += shape.text?.plainText()?.length ?: 0
                                if (shape is PictureShape) {
                                    val part = shape.part
                                    if (part != null && deck.pictures.sizeOf(part) > 0) {
                                        deck.pictures.stream(part)!!.use { it.read() }
                                        pictures++
                                    } else {
                                        unreadable++
                                    }
                                }
                            }
                        } catch (e: PptException) {
                            damaged++
                        } catch (e: Exception) {
                            damaged++
                            if (!broken) failures.add("${file.name} slide ${i + 1}: $e at ${e.stackTrace.firstOrNull()}")
                        }
                    }
                    report.append("${file.name}: ${deck.slideCount} slides, $shapes shapes, $characters characters, ")
                    report.append("$pictures pictures, $unreadable not shown, $damaged damaged")
                }
            } catch (e: IOException) {
                report.append("${file.name}: refused (${e.message})")
            } catch (e: Throwable) {
                report.append("${file.name}: FAILED $e")
                failures.add("${file.name}: $e at ${e.stackTrace.take(3)}")
            }
            report.append(" [${(System.nanoTime() - started) / 1_000_000} ms]\n")
        }
        File("build").mkdirs()
        File("build/ppt-samples.txt").writeText(report.toString())
        assertEquals("", failures.joinToString("\n"))
    }
}
