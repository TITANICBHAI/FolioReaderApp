package com.tbtechs.folioreader.doc.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.LruCache
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.TextPage

/** Shared rendering for formats drawn with Android's canvas. Pages are built on demand. */
abstract class CanvasDocument : Document {
    private val cache = LruCache<Int, CanvasPage>(12)
    private val texts = LruCache<Int, TextPage>(64)

    protected abstract fun buildPage(page: Int): CanvasPage

    @Synchronized
    private fun page(index: Int): CanvasPage? {
        if (index !in 0 until pageCount) return null
        return cache.get(index) ?: buildPage(index).also { cache.put(index, it) }
    }

    @Synchronized
    override fun render(page: Int, target: Bitmap, left: Int, top: Int, width: Int, height: Int): Boolean {
        val content = page(page) ?: return false
        val canvas = Canvas(target)
        canvas.drawColor(content.background)
        canvas.translate(-left.toFloat(), -top.toFloat())
        canvas.scale(width / (content.width * UNITS), height / (content.height * UNITS))
        content.draw(canvas)
        return true
    }

    @Synchronized
    override fun draw(page: Int, canvas: Canvas) {
        val content = page(page) ?: return
        canvas.save()
        canvas.scale(1f / UNITS, 1f / UNITS)
        content.draw(canvas)
        canvas.restore()
    }

    @Synchronized
    override fun textPage(page: Int): TextPage? {
        texts.get(page)?.let { return it }
        val content = page(page) ?: return null
        return content.textPage().also { texts.put(page, it) }
    }

    @Synchronized
    override fun links(page: Int): List<PageLink> = page(page)?.links.orEmpty()

    @Synchronized
    override fun close() {
        cache.evictAll()
        texts.evictAll()
    }
}
