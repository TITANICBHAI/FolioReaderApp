package com.tbtechs.folioreader.engine

import android.graphics.Bitmap

/**
 * JNI bindings for folio_jni.c. PDFium is not thread safe: apart from [cancel], every call must be
 * made while holding [Pdfium.lock].
 */
internal object PdfNative {
    init {
        System.loadLibrary("folio")
        init()
    }

    private external fun init()

    external fun open(fd: Int, password: ByteArray?, error: IntArray): Long
    external fun newDocument(): Long
    external fun close(handle: Long)
    external fun cancel(handle: Long)
    external fun pageSizes(handle: Long): FloatArray?
    external fun render(
        handle: Long, page: Int, bitmap: Bitmap,
        startX: Int, startY: Int, sizeX: Int, sizeY: Int, annotations: Boolean,
    ): Int
    external fun text(handle: Long, page: Int): Array<Any?>?
    external fun links(handle: Long, page: Int): Array<Any?>?
    external fun outline(handle: Long): Array<Any?>?
    external fun meta(handle: Long, tag: String): String?
    external fun permissions(handle: Long): Long
    external fun securityRevision(handle: Long): Int
    external fun formType(handle: Long): Int
    external fun merge(handles: LongArray, outFd: Int): Int
    external fun append(handle: Long, more: Long, outFd: Int): Int
    external fun organize(handle: Long, order: IntArray, turns: IntArray, forceNew: Boolean, outFd: Int): Int
    external fun addJpegPage(handle: Long, jpegFd: Int, pageWidth: Float, pageHeight: Float, matrix: DoubleArray): Int
    external fun save(handle: Long, outFd: Int): Int
    external fun savePlain(handle: Long, outFd: Int): Int
}
