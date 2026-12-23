package com.tbtechs.folioreader.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.net.Uri
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/** A point of a drawn signature, in the pixels of the pad it was drawn on. */
data class InkPoint(val x: Float, val y: Float)

enum class Ink(val label: String, val rgb: Int) {
    BLACK("Black", 0x111111),
    BLUE("Blue", 0x14378C),
}

/** Makes the picture of a signature, with nothing but the ink in it, from a drawing, a name or a photo. */
object Signature {
    private const val MOST_SIDE = 1200

    fun drawn(strokes: List<List<InkPoint>>, width: Int, height: Int, ink: Ink): Bitmap? {
        if (width <= 0 || height <= 0 || strokes.all { it.isEmpty() }) return null
        val scale = minOf(1f, MOST_SIDE.toFloat() / max(width, height))
        val bitmap = Bitmap.createBitmap(
            (width * scale).roundToInt().coerceAtLeast(1),
            (height * scale).roundToInt().coerceAtLeast(1),
            Bitmap.Config.ARGB_8888,
        )
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF000000.toInt() or ink.rgb
            style = Paint.Style.STROKE
            strokeWidth = height / 40f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        for (stroke in strokes) {
            val first = stroke.firstOrNull() ?: continue
            val path = Path()
            path.moveTo(first.x, first.y)
            if (stroke.size == 1) path.lineTo(first.x + 0.1f, first.y)
            // Curves through the middles of the steps take the corners out of the line.
            for (i in 1 until stroke.size) {
                val before = stroke[i - 1]
                val point = stroke[i]
                path.quadTo(before.x, before.y, (before.x + point.x) / 2, (before.y + point.y) / 2)
            }
            if (stroke.size > 1) path.lineTo(stroke.last().x, stroke.last().y)
            canvas.drawPath(path, pen)
        }
        return trimmed(bitmap)
    }

    fun typed(name: String, ink: Ink): Bitmap? {
        val words = name.trim()
        if (words.isEmpty()) return null
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.create("cursive", Typeface.NORMAL)
            textSize = 160f
            color = 0xFF000000.toInt() or ink.rgb
        }
        val long = paint.measureText(words)
        if (long > MOST_SIDE - 80) paint.textSize = 160f * (MOST_SIDE - 80) / long
        val metrics = paint.fontMetrics
        // Script letters reach past the width they claim, hence the wide margins.
        val bitmap = Bitmap.createBitmap(
            ceil(paint.measureText(words)).toInt() + 80,
            ceil(metrics.bottom - metrics.top).toInt() + 40,
            Bitmap.Config.ARGB_8888,
        )
        Canvas(bitmap).drawText(words, 40f, 20f - metrics.top, paint)
        return trimmed(bitmap)
    }

    /** A signature from a photo of it on paper: the paper is made see-through. */
    fun photographed(context: Context, uri: Uri): Bitmap? {
        val photo = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val long = max(info.size.width, info.size.height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            if (long > MOST_SIDE) {
                decoder.setTargetSize(
                    (info.size.width * MOST_SIDE / long).coerceAtLeast(1),
                    (info.size.height * MOST_SIDE / long).coerceAtLeast(1),
                )
            }
        }
        val width = photo.width
        val height = photo.height
        val pixels = IntArray(width * height)
        photo.getPixels(pixels, 0, width, 0, 0, width, height)
        photo.recycle()
        InkFilter.clearPaper(pixels)
        return trimmed(Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888))
    }

    /** [signature] with [date] written small underneath. */
    fun dated(signature: Bitmap, date: String, ink: Ink): Bitmap {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (signature.width / 14f).coerceIn(14f, 72f)
            color = 0xFF000000.toInt() or ink.rgb
        }
        val metrics = paint.fontMetrics
        val line = ceil(metrics.bottom - metrics.top).toInt()
        val width = max(signature.width, ceil(paint.measureText(date)).toInt() + 2)
        val result = Bitmap.createBitmap(width, signature.height + line, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawBitmap(signature, (width - signature.width) / 2f, 0f, null)
        canvas.drawText(date, (width - paint.measureText(date)) / 2f, signature.height - metrics.top, paint)
        return result
    }

    /** [bitmap] cut down to what is drawn on it, or null when nothing is. */
    private fun trimmed(bitmap: Bitmap): Bitmap? {
        val width = bitmap.width
        val height = bitmap.height
        val row = IntArray(width)
        var left = width
        var right = -1
        var top = height
        var bottom = -1
        for (y in 0 until height) {
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            for (x in 0 until width) {
                if (row[x] ushr 24 > 16) {
                    if (x < left) left = x
                    if (x > right) right = x
                    if (y < top) top = y
                    bottom = y
                }
            }
        }
        if (right < left || bottom < top) return null
        return Bitmap.createBitmap(bitmap, left, top, right - left + 1, bottom - top + 1)
    }
}
