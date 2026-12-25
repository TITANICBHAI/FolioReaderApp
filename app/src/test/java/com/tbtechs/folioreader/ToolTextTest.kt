package com.tbtechs.folioreader

import com.tbtechs.folioreader.tools.PageRanges
import com.tbtechs.folioreader.tools.fileName
import com.tbtechs.folioreader.tools.folderName
import com.tbtechs.folioreader.tools.pdfName
import com.tbtechs.folioreader.tools.plainText
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolTextTest {
    @Test
    fun nothingTypedMeansEveryPage() {
        assertArrayEquals(intArrayOf(0, 1, 2), PageRanges.parse("  ", 3))
    }

    @Test
    fun rangesAndSinglePagesKeepTheOrderTypedAndAreNotRepeated() {
        assertArrayEquals(intArrayOf(4, 0, 1, 2), PageRanges.parse("5, 1-3, 2", 5))
        assertArrayEquals(intArrayOf(2, 1, 0), PageRanges.parse("3 - 1", 5))
        assertArrayEquals(intArrayOf(0, 3), PageRanges.parse("1;4,", 5))
    }

    @Test
    fun pagesThatDoNotExistOrCannotBeReadAreRefused() {
        for (typed in listOf("0", "6", "2-9", "a", "1-", "-2", "1--3", ",", "99999999999")) {
            assertNull(typed, PageRanges.parse(typed, 5))
        }
    }

    @Test
    fun textFromAPageLosesMarksThatMeanNothingInAFile() {
        assertEquals("exam-\nple\nnext\tone", plainText("exam\uFFFEple\r\nnext\tone\u0000\r\n"))
        assertEquals("a\nb", plainText("a\rb"))
        assertEquals("exam-\nple", plainText("exam\u0002ple"))
        assertEquals("exam-\nple", plainText("exam\u0002\r\nple"))
        assertEquals("", plainText(" \r\n\u0002 "))
    }

    @Test
    fun namesAreMadeSafeAndGetTheRightEnding() {
        assertEquals("Document.pdf", pdfName("  "))
        assertEquals("a_b.pdf", pdfName("a/b.PDF"))
        assertEquals("notes.txt", fileName("notes.txt", "txt"))
        assertEquals("report.pdf.jpg", fileName("report.pdf", "jpg"))
        assertEquals("a_b", folderName("a:b."))
        assertEquals("Document", folderName(".."))
    }
}
