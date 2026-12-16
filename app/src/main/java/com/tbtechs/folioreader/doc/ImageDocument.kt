package com.tbtechs.folioreader.doc

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.media.ExifInterface
import java.io.File
import java.io.IOException

/** A single picture shown as one page. Large images are scaled down while decoding. */
class ImageDocument private constructor(private val image: Bitmap) : Document {
    override val kind = DocKind.IMAGE
    override val pageCount = 1
    override fun pageWidth(page: Int) = image.width.toFloat()
    override fun pageHeight(page: Int) = image.height.toFloat()
    override val canCopy = false

    override fun render(page: Int, target: Bitmap, left: Int, top: Int, width: Int, height: Int): Boolean {
        val canvas = Canvas(target)
        val destination = RectF(-left.toFloat(), -top.toFloat(), (width - left).toFloat(), (height - top).toFloat())
        canvas.drawBitmap(image, null, destination, Paint(Paint.FILTER_BITMAP_FLAG))
        return true
    }

    override fun draw(page: Int, canvas: Canvas) {
        canvas.drawBitmap(image, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
    }

    override fun textPage(page: Int): TextPage = TextPage.EMPTY

    override fun properties() = listOf("Size" to "${image.width} × ${image.height} pixels")

    override fun close() {}

    companion object {
        fun open(file: File): ImageDocument =
            ImageDocument(decodeImage(file.path) ?: throw IOException("This picture could not be read."))
    }
}

/** Decodes a picture at most [maxSide] pixels on its long side, upright according to its EXIF data. */
fun decodeImage(path: String, maxSide: Int = 4096): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(path, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample }
    val decoded = BitmapFactory.decodeFile(path, options) ?: return null
    val matrix = exifMatrix(exifOrientation(path))
    if (matrix.isIdentity) return decoded
    return Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
}

fun exifOrientation(path: String): Int = try {
    ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
} catch (e: IOException) {
    ExifInterface.ORIENTATION_NORMAL
}

internal fun exifMatrix(orientation: Int) = Matrix().apply {
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
    }
}
