package com.tbtechs.folioreader

import com.tbtechs.folioreader.tools.PictureSizing
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

class PictureSizingTest {
    @Test
    fun aMissingSideFollowsTheShape() {
        assertEquals(200 to 100, PictureSizing.size(400, 200, 200, 0))
        assertEquals(200 to 100, PictureSizing.size(400, 200, 0, 100))
        assertEquals(200 to 230, PictureSizing.size(400, 200, 200, 230))
        assertEquals(400 to 200, PictureSizing.size(400, 200, 0, 0))
    }

    @Test
    fun theMiddleKeepsTheShapeAskedFor() {
        assertEquals(PictureSizing.Part(100, 0, 200, 200), PictureSizing.middle(400, 200, 50, 50))
        assertEquals(PictureSizing.Part(0, 100, 200, 200), PictureSizing.middle(200, 400, 50, 50))
        assertEquals(PictureSizing.Part(0, 0, 400, 200), PictureSizing.middle(400, 200, 40, 20))
    }

    @Test
    fun theBestQualityThatFitsIsFound() {
        val encode = { quality: Int -> ByteArray(quality * 10) }
        assertEquals(1000, PictureSizing.bestWithin(5000, 10, 100, encode)!!.size)
        assertEquals(550, PictureSizing.bestWithin(555, 10, 100, encode)!!.size)
        assertNull(PictureSizing.bestWithin(50, 10, 100, encode))
    }

    @Test
    fun theGentlestSettingUnderTheTargetIsChosen() {
        val sizes = longArrayOf(900, 700, 500, 300, 100)
        assertEquals(0, PictureSizing.gentlestWithin(5, 1000) { sizes[it] })
        assertEquals(2, PictureSizing.gentlestWithin(5, 500) { sizes[it] })
        assertEquals(3, PictureSizing.gentlestWithin(5, 499) { sizes[it] })
        // Nothing fits: the harshest.
        assertEquals(4, PictureSizing.gentlestWithin(5, 50) { sizes[it] })
    }

    @Test
    fun aSampleIsSpreadOverTheWholeList() {
        assertArrayEquals(intArrayOf(0, 1), PictureSizing.sample(2, 3))
        assertArrayEquals(intArrayOf(0, 3, 6), PictureSizing.sample(10, 3))
    }

    /** The front of a JPEG: its start, a JFIF header, and then the rest. */
    private val front = byteArrayOf(-1, -40, -1, -32, 0, 7, 'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0)
    private val rest = byteArrayOf(-1, -37, 0, 4, 1, 2, -1, -39)

    /** A PNG's eight opening bytes, one block of data and the closing block; the checksums are real. */
    private fun png(): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(-119, 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
        fun block(name: String, data: ByteArray) {
            val body = name.toByteArray(Charsets.US_ASCII) + data
            DataOutputStream(out).apply {
                writeInt(data.size)
                write(body)
                writeInt(CRC32().apply { update(body) }.value.toInt())
            }
        }
        block("IHDR", ByteArray(13))
        block("IEND", ByteArray(0))
        return out.toByteArray()
    }

    @Test
    fun aGrownJpegHoldsCommentsBetweenItsHeaderAndTheRest() {
        val data = front + rest
        for (wanted in listOf(data.size + 1, data.size + 100, 200_000)) {
            val grown = PictureSizing.padJpeg(data, wanted)
            assertTrue("$wanted: ${grown.size}", grown.size >= wanted && grown.size < wanted + 8)
            assertArrayEquals(front, grown.copyOfRange(0, front.size))
            assertArrayEquals(rest, grown.copyOfRange(grown.size - rest.size, grown.size))
            // Every block in between is a comment whose length leads to the next one.
            var at = front.size
            while (at < grown.size - rest.size) {
                assertEquals(0xFF, grown[at].toInt() and 0xFF)
                assertEquals(0xFE, grown[at + 1].toInt() and 0xFF)
                at += 2 + ((grown[at + 2].toInt() and 0xFF) shl 8 or (grown[at + 3].toInt() and 0xFF))
            }
            assertEquals(grown.size - rest.size, at)
        }
        assertArrayEquals(data, PictureSizing.padJpeg(data, 4))
    }

    @Test
    fun aGrownPngKeepsItsBlocksAndTheirChecksumsAreRight() {
        val grown = PictureSizing.padPng(png(), 5000)
        assertEquals(5000, grown.size)
        val input = DataInputStream(ByteArrayInputStream(grown))
        input.skipBytes(8)
        val names = ArrayList<String>()
        while (input.available() > 0) {
            val block = ByteArray(input.readInt() + 4)
            input.readFully(block)
            names.add(String(block, 0, 4, Charsets.US_ASCII))
            val check = CRC32().apply { update(block) }.value
            assertEquals(names.last(), check, input.readInt().toLong() and 0xFFFFFFFFL)
        }
        assertEquals(listOf("IHDR", "paDd", "IEND"), names)
        assertArrayEquals(png(), PictureSizing.padPng(png(), 10))
    }
}
