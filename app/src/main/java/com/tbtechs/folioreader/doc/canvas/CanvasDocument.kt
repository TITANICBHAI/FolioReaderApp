package com.tbtechs.folioreader.doc.canvas

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import android.util.LruCache
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.doc.TextPage
import java.io.IOException

/** Shared rendering for formats drawn with Android's canvas. Pages are built on demand. */
abstract class CanvasDocument : Document {
    private val cache = LruCache<Int, CanvasPage>(12)
    private val texts = LruCache<Int, TextPage>(64)

    /** Pages that could not be built from the file, which are shown as a notice instead. */
    private val damaged = HashSet<Int>()

    protected abstract fun buildPage(page: Int): CanvasPage

    /** What a page says when the file has nothing usable for it. */
    protected open val damagedMessage: String get() = "This page is damaged and can't be shown."

    @Synchronized
    private fun page(index: Int): CanvasPage? {
        if (index !in 0 until pageCount) return null
        cache.get(index)?.let { return it }
        val built = if (index in damaged) {
            damagedPage(index)
        } else {
            try {
                buildPage(index)
            } catch (e: OutOfMemoryError) {
                // Not the file's fault: free what can be freed and let the caller try again later.
                cache.evictAll()
                texts.evictAll()
                return null
            } catch (e: IOException) {
                Log.w("Folio", "Page ${index + 1} is damaged", e)
                damaged.add(index)
                damagedPage(index)
            } catch (e: RuntimeException) {
                Log.w("Folio", "Page ${index + 1} can't be built", e)
                damaged.add(index)
                damagedPage(index)
            }
        }
        cache.put(index, built)
        return built
    }

    /** A blank page of the right size that says why there is nothing on it. */
    private fun damagedPage(index: Int): CanvasPage {
        val page = CanvasPage(pageWidth(index), pageHeight(index))
        val width = page.width * UNITS
        val height = page.height * UNITS
        val message = damagedMessage
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(0x75, 0x75, 0x75)
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = width / 30f
        val room = width * 0.9f
        val wide = paint.measureText(message)
        if (wide > room && wide > 0f) paint.textSize *= room / wide
        page.add { canvas -> canvas.drawText(message, width / 2f, height / 2f, paint) }
        return page
    }

    @Synchronized
    override fun render(page: Int, target: Bitmap, left: Int, top: Int, width: Int, height: Int): Boolean {
        val content = page(page) ?: return false
        val canvas = Canvas(target)
        canvas.drawColor(content.background)
        canvas.translate(-left.toFloat(), -top.toFloat())
        canvas.scale(width / (content.width * UNITS), height / (content.height * UNITS))
        return try {
            content.draw(canvas)
            true
        } catch (e: RuntimeException) {
            Log.w("Folio", "Page ${page + 1} can't be drawn", e)
            false
        }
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
        damaged.clear()
    }
}
