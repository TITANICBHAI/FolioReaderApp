package com.tbtechs.folioreader.engine

import android.os.ParcelFileDescriptor
import java.io.Closeable
import kotlin.concurrent.withLock

object PdfTools {
    /** Concatenates the documents in order. */
    fun merge(sources: List<PdfFile>, output: ParcelFileDescriptor) {
        Pdfium.lock.withLock {
            val handles = LongArray(sources.size) { sources[it].requireHandle() }
            PdfException.check(PdfNative.merge(handles, output.fd))
        }
    }

    /**
     * Writes [source] with the pages of [more] after its own, without a password. Bookmarks and forms of
     * [source] stay. Neither may be used for reading afterwards.
     */
    fun append(source: PdfFile, more: PdfFile, output: ParcelFileDescriptor) {
        Pdfium.lock.withLock {
            PdfException.check(PdfNative.append(source.requireHandle(), more.requireHandle(), output.fd))
        }
    }

    /**
     * Writes a copy of [source] with no password or restrictions, laid out plainly enough for the pdfkit
     * package to rewrite. The source must have been opened with its password if it has one.
     */
    fun savePlain(source: PdfFile, output: ParcelFileDescriptor) {
        Pdfium.lock.withLock { PdfException.check(PdfNative.savePlain(source.requireHandle(), output.fd)) }
    }

    /**
     * Writes the pages in [order] (indices into [source]), each turned clockwise by [turns] quarter
     * turns. [forceNew] always writes a fresh file, which also removes encryption.
     * The source must not be used for reading afterwards.
     */
    fun organize(
        source: PdfFile, order: IntArray, turns: IntArray, output: ParcelFileDescriptor,
        forceNew: Boolean = false,
    ) {
        Pdfium.lock.withLock {
            PdfException.check(PdfNative.organize(source.requireHandle(), order, turns, forceNew, output.fd))
        }
    }
}

/** Builds a PDF with one JPEG per page. */
class ImagePdf : Closeable {
    private var handle = Pdfium.lock.withLock { PdfNative.newDocument() }

    var pageCount = 0
        private set

    init {
        if (handle == 0L) throw PdfException(PdfException.MEMORY)
    }

    /** [matrix] places the image on the page: it maps the unit square to page points (a b c d e f). */
    fun addJpeg(jpeg: ParcelFileDescriptor, pageWidth: Float, pageHeight: Float, matrix: DoubleArray) {
        Pdfium.lock.withLock {
            PdfException.check(PdfNative.addJpegPage(handle, jpeg.fd, pageWidth, pageHeight, matrix))
        }
        pageCount++
    }

    fun save(output: ParcelFileDescriptor) {
        Pdfium.lock.withLock { PdfException.check(PdfNative.save(handle, output.fd)) }
    }

    override fun close() {
        Pdfium.lock.withLock {
            if (handle != 0L) PdfNative.close(handle)
            handle = 0L
        }
    }
}
