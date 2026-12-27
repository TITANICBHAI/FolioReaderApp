package com.tbtechs.folioreader

import com.tbtechs.folioreader.office.PackageShrink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class PackageShrinkTest {
    private val large = ByteArray(100_000) { (it % 251).toByte() }
    private val small = ByteArray(100) { it.toByte() }
    private val slide = "<slide/>".repeat(2000).toByteArray(Charsets.US_ASCII)

    private fun archive(parts: List<Pair<String, ByteArray>>): File {
        val file = File.createTempFile("package", ".zip").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, data) in parts) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun unpack(data: ByteArray): List<Pair<String, ByteArray>> {
        val parts = ArrayList<Pair<String, ByteArray>>()
        ZipInputStream(ByteArrayInputStream(data)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                parts.add(entry.name to zip.readBytes())
            }
        }
        return parts
    }

    @Test
    fun theEstimateTakesOffWhatThePicturesWouldSave() {
        val source = archive(listOf("ppt/media/image1.jpg" to large, "ppt/media/image2.jpg" to large))
        // Halving two pictures of 100,000 bytes takes 100,000 off the file.
        val estimate = PackageShrink.estimate(source) { _, data -> data.copyOf(data.size / 2) }
        assertEquals((source.length() - 100_000).coerceAtLeast(1024), estimate)
        val without = archive(listOf("a.xml" to small))
        assertEquals(without.length(), PackageShrink.estimate(without) { _, _ -> null })
    }

    @Test
    fun onlyLargePicturesAreOfferedAndEveryPartStaysInPlace() {
        val source = archive(
            listOf(
                "[Content_Types].xml" to small,
                "ppt/slides/slide1.xml" to slide,
                "ppt/media/image1.JPG" to large,
                "ppt/media/image2.png" to small,
                "ppt/media/movie.mp4" to large,
            ),
        )
        val offered = ArrayList<String>()
        val out = ByteArrayOutputStream()
        val report = PackageShrink.shrink(source, out) { name, _ ->
            offered.add(name)
            byteArrayOf(1, 2, 3)
        }
        assertEquals(listOf("ppt/media/image1.JPG"), offered)
        assertEquals(1, report.picturesSeen)
        assertEquals(1, report.picturesShrunk)
        val parts = unpack(out.toByteArray())
        assertEquals(
            listOf(
                "[Content_Types].xml", "ppt/slides/slide1.xml", "ppt/media/image1.JPG",
                "ppt/media/image2.png", "ppt/media/movie.mp4",
            ),
            parts.map { it.first },
        )
        assertArrayEquals(slide, parts[1].second)
        assertArrayEquals(byteArrayOf(1, 2, 3), parts[2].second)
        assertArrayEquals(large, parts[4].second)
    }

    @Test
    fun aPictureThatDoesNotGetSmallerIsKept() {
        val source = archive(listOf("ppt/media/image1.png" to large))
        val out = ByteArrayOutputStream()
        val report = PackageShrink.shrink(source, out) { _, data -> data + 0 }
        assertEquals(0, report.picturesShrunk)
        assertArrayEquals(large, unpack(out.toByteArray())[0].second)
    }

    @Test
    fun theCameraNotesOfAPhotoAreCarriedOver() {
        // Start, an Exif block of 10 bytes, and the start of the picture.
        val exif = byteArrayOf(-1, -31, 0, 10, 'E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0, 7, 8)
        val original = byteArrayOf(-1, -40) + exif + byteArrayOf(-1, -38, 0, 2, -1, -39)
        val remade = byteArrayOf(-1, -40, -1, -38, 0, 2, -1, -39)
        assertArrayEquals(
            byteArrayOf(-1, -40) + exif + byteArrayOf(-1, -38, 0, 2, -1, -39),
            PackageShrink.keepExif(original, remade),
        )
        assertArrayEquals(remade, PackageShrink.keepExif(remade, remade))
    }
}
