package com.tbtechs.folioreader.engine

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import com.tbtechs.folioreader.doc.OutlineItem
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.TextPage
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One lock for everything that touches PDFium. Fair, so a waiting page is not starved. */
object Pdfium {
    val lock = ReentrantLock(true)
}

class PdfException(val code: Int) : IOException("PDF error $code") {
    val needsPassword get() = code == PASSWORD

    companion object {
        const val OK = 0
        const val UNKNOWN = 1
        const val FILE = 2
        const val FORMAT = 3
        const val PASSWORD = 4
        const val SECURITY = 5
        const val PAGE = 6
        const val MEMORY = 7
        const val IO = 8
        const val CANCELLED = 9

        fun check(code: Int) {
            if (code != OK) throw PdfException(code)
        }
    }
}

/** An open PDF. Safe to use from any thread; calls are serialised on [Pdfium.lock]. */
class PdfFile private constructor(
    private var handle: Long,
    private val sizes: FloatArray,
    private val permissions: Long,
    val isEncrypted: Boolean,
    private val formType: Int,
) : Closeable {
    private val closeGuard = Any()

    val pageCount: Int get() = sizes.size / 2
    fun width(page: Int): Float = sizes[page * 2]
    fun height(page: Int): Float = sizes[page * 2 + 1]

    val canPrint get() = permissions and 0x4L != 0L
    val canCopy get() = permissions and 0x10L != 0L
    /** Whether the pages' content may be changed. */
    val canModify get() = permissions and 0x8L != 0L
    /** Whether pages may be rearranged or taken into another file. */
    val canAssemble get() = permissions and (0x8L or 0x400L) != 0L
    /** XFA forms need an engine PDFium does not ship with; only a placeholder page shows. */
    val isXfa get() = formType >= 2

    internal fun requireHandle(): Long = handle.also { check(it != 0L) { "Document is closed" } }

    private inline fun <T> locked(block: (Long) -> T): T? = Pdfium.lock.withLock {
        val current = handle
        if (current == 0L) null else block(current)
    }

    fun render(
        page: Int, target: Bitmap, startX: Int, startY: Int, sizeX: Int, sizeY: Int,
        annotations: Boolean = true,
    ): Int = locked { PdfNative.render(it, page, target, startX, startY, sizeX, sizeY, annotations) }
        ?: PdfException.UNKNOWN

    /** Stops the render in progress. Callable from any thread. */
    fun cancelRender() {
        synchronized(closeGuard) { if (handle != 0L) PdfNative.cancel(handle) }
    }

    fun textPage(page: Int): TextPage? = locked { current ->
        val result = PdfNative.text(current, page) ?: return@locked null
        TextPage(result[0] as String, result[1] as FloatArray)
    }

    fun links(page: Int): List<PageLink> = locked { current ->
        val result = PdfNative.links(current, page) ?: return@locked null
        val rects = result[0] as FloatArray
        val pages = result[1] as IntArray
        val offsets = result[2] as FloatArray
        val uris = result[3] as Array<*>
        List(pages.size) { i ->
            PageLink(
                RectF(rects[i * 4], rects[i * 4 + 1], rects[i * 4 + 2], rects[i * 4 + 3]),
                pages[i], offsets[i], (uris[i] as? ByteArray)?.toString(Charsets.UTF_8),
            )
        }
    } ?: emptyList()

    fun outline(): List<OutlineItem> = locked { current ->
        val result = PdfNative.outline(current) ?: return@locked null
        val titles = result[0] as Array<*>
        val levels = result[1] as IntArray
        val pages = result[2] as IntArray
        val offsets = result[3] as FloatArray
        val uris = result[4] as Array<*>
        List(levels.size) { i ->
            OutlineItem(
                (titles[i] as? String).orEmpty(), levels[i], pages[i], offsets[i],
                (uris[i] as? ByteArray)?.toString(Charsets.UTF_8),
            )
        }
    } ?: emptyList()

    fun meta(tag: String): String? = locked { PdfNative.meta(it, tag)?.takeIf(String::isNotBlank) }

    override fun close() {
        Pdfium.lock.withLock {
            val current = synchronized(closeGuard) { handle.also { handle = 0L } }
            if (current != 0L) PdfNative.close(current)
        }
    }

    companion object {
        /**
         * Opens a seekable file; the descriptor stays owned by the caller.
         * Throws [PdfException], with [PdfException.needsPassword] set when a password is wanted.
         */
        fun open(file: ParcelFileDescriptor, password: String? = null): PdfFile = Pdfium.lock.withLock {
            val error = IntArray(1)
            val handle = PdfNative.open(file.fd, password?.toByteArray(Charsets.UTF_8), error)
            if (handle == 0L) throw PdfException(error[0])
            val sizes = PdfNative.pageSizes(handle)
            if (sizes == null || sizes.isEmpty()) {
                PdfNative.close(handle)
                throw PdfException(PdfException.MEMORY)
            }
            PdfFile(
                handle, sizes, PdfNative.permissions(handle),
                PdfNative.securityRevision(handle) >= 0, PdfNative.formType(handle),
            )
        }
    }
}
