package com.tbtechs.folioreader.doc

import android.graphics.Bitmap
import android.graphics.Color

/** A small picture of one page, [width] pixels wide; null if it cannot be drawn. */
fun renderThumbnail(document: Document, page: Int, width: Int): Bitmap? {
    val pageWidth = document.pageWidth(page)
    val pageHeight = document.pageHeight(page)
    if (!(pageWidth > 0f) || !(pageHeight > 0f)) return null
    val height = (width * pageHeight / pageWidth).toInt().coerceIn(width / 4, width * 3)
    return try {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        // The page view may cancel whatever is being drawn when it moves on, so try again.
        var drawn = false
        var attempts = 0
        while (!drawn && attempts++ < 3) drawn = document.render(page, bitmap, 0, 0, width, height)
        bitmap.takeIf { drawn }
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: RuntimeException) {
        null
    }
}
