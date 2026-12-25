package com.tbtechs.folioreader.office.docx

import com.tbtechs.folioreader.office.OpcPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/**
 * Reads every .docx file of a folder of samples, named by the DOCX_SAMPLES environment variable. The
 * build fetches the public samples of the Apache POI project; without the variable this does nothing.
 */
class DocxSamplesTest {
    private class Count {
        var paragraphs = 0
        var tables = 0
        var characters = 0
        var pictures = 0

        fun add(blocks: List<Block>) {
            for (block in blocks) {
                when (block) {
                    is Paragraph -> {
                        paragraphs++
                        for (piece in block.pieces) {
                            if (piece is TextPiece) characters += piece.text.length
                            if (piece is ImagePiece) pictures++
                            if (piece is NotePiece) add(piece.blocks)
                        }
                    }
                    is Table -> {
                        tables++
                        for (row in block.rows) for (cell in row.cells) add(cell.blocks)
                    }
                }
            }
        }
    }

    @Test
    fun everySampleIsReadOrRefused() {
        val folder = System.getenv("DOCX_SAMPLES")?.let(::File)
        assumeTrue(folder != null && folder.isDirectory)
        val files = folder!!.listFiles { f -> f.name.endsWith(".docx", ignoreCase = true) }!!.sortedBy { it.name }
        assertTrue("no samples in $folder", files.size > 50)

        val report = StringBuilder()
        val failures = ArrayList<String>()
        for (file in files) {
            // Some samples were made by a fuzzer to be as broken as possible.
            val broken = file.name.startsWith("clusterfuzz") || file.name.startsWith("crash")
            val started = System.nanoTime()
            try {
                OpcPackage.open(file).use { pkg ->
                    val document = DocxReader.read(pkg)
                    val count = Count()
                    for (section in document.sections) {
                        count.add(section.blocks)
                        count.add(section.header)
                        count.add(section.footer)
                    }
                    report.append("${file.name}: ${document.sections.size} sections, ${count.paragraphs} paragraphs, ")
                    report.append("${count.tables} tables, ${count.characters} characters, ${count.pictures} pictures")
                    if (document.missing.isNotEmpty()) report.append(", without ${document.missing}")
                }
            } catch (e: IOException) {
                report.append("${file.name}: refused (${e.message})")
            } catch (e: Throwable) {
                report.append("${file.name}: FAILED $e")
                if (!broken) failures.add("${file.name}: $e at ${e.stackTrace.take(4)}")
            }
            report.append(" [${(System.nanoTime() - started) / 1_000_000} ms]\n")
        }
        File("build").mkdirs()
        File("build/docx-samples.txt").writeText(report.toString())
        assertEquals("", failures.joinToString("\n"))
    }
}
