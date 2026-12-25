package com.tbtechs.folioreader.engine

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.tbtechs.folioreader.pdfkit.ImageCodec
import com.tbtechs.folioreader.pdfkit.Recoded
import java.io.ByteArrayOutputStream
import kotlin.math.min

/** The phone's own picture decoder and JPEG encoder, for the PDF compressor. */
object AndroidImageCodec : ImageCodec {
    override fun fromJpeg(jpeg: ByteArray, maxWidth: Int, maxHeight: Int, quality: Int): Recoded? = guarded {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@guarded null
        // Reading only every second (or fourth...) dot saves memory when the result is much smaller anyway.
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxWidth && bounds.outHeight / (sample * 2) >= maxHeight) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return@guarded null
        encode(bitmap, maxWidth, maxHeight, quality)
    }

    override fun fromSamples(
        samples: ByteArray, width: Int, height: Int, components: Int,
        maxWidth: Int, maxHeight: Int, quality: Int,
    ): Recoded? = guarded {
        val colors = IntArray(width * height)
        for (i in colors.indices) {
            val at = i * components
            val red = samples[at].toInt() and 0xFF
            colors[i] = if (components == 1) {
                Color.rgb(red, red, red)
            } else {
                Color.rgb(red, samples[at + 1].toInt() and 0xFF, samples[at + 2].toInt() and 0xFF)
            }
        }
        encode(Bitmap.createBitmap(colors, width, height, Bitmap.Config.ARGB_8888), maxWidth, maxHeight, quality)
    }

    /** Scales [bitmap] down to fit and encodes it; the bitmap is recycled. */
    private fun encode(bitmap: Bitmap, maxWidth: Int, maxHeight: Int, quality: Int): Recoded? {
        var current = bitmap
        // Halving step by step averages all the dots; one big jump would skip most of them.
        while (current.width >= maxWidth * 2 && current.height >= maxHeight * 2) {
            current = scaled(current, current.width / 2, current.height / 2)
        }
        if (current.width > maxWidth || current.height > maxHeight) {
            current = scaled(current, min(current.width, maxWidth), min(current.height, maxHeight))
        }
        val out = ByteArrayOutputStream()
        val written = current.compress(Bitmap.CompressFormat.JPEG, quality, out)
        val result = if (written) Recoded(out.toByteArray(), current.width, current.height) else null
        current.recycle()
        return result
    }

    private fun scaled(bitmap: Bitmap, width: Int, height: Int): Bitmap {
        val result = Bitmap.createScaledBitmap(bitmap, width, height, true)
        if (result !== bitmap) bitmap.recycle()
        return result
    }

    /** A picture the phone can't manage is left as it is rather than stopping the whole document. */
    private inline fun guarded(block: () -> Recoded?): Recoded? = try {
        block()
    } catch (e: OutOfMemoryError) {
        null
    } catch (e: RuntimeException) {
        null
    }
}
