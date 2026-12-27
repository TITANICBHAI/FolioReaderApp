package com.tbtechs.folioreader.tools

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.Log
import androidx.heifwriter.AvifWriter
import androidx.heifwriter.HeifWriter
import java.io.File
import java.io.IOException

/** HEIC and AVIF: written with this phone's own video encoders, which not every phone has. */
object ModernPictures {
    enum class Kind(val label: String) { HEIC("HEIC"), AVIF("AVIF") }

    private val known = HashMap<Kind, Boolean>()

    /**
     * Whether this phone can write [kind] and read the result back. It is found out by doing it once,
     * which takes a moment, so this is not for the main thread.
     */
    @Synchronized
    fun canWrite(context: Context, kind: Kind): Boolean = known.getOrPut(kind) {
        val sample = Bitmap.createBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            sample.eraseColor(Color.RED)
            val data = write(context, kind, sample, 90)
            val back = BitmapFactory.decodeByteArray(data, 0, data.size)
            back != null && back.width == SAMPLE_WIDTH && back.height == SAMPLE_HEIGHT &&
                Color.red(back.getPixel(SAMPLE_WIDTH / 2, SAMPLE_HEIGHT / 2)) > 150
        } catch (e: IOException) {
            Log.i(TAG, "No ${kind.label} on this phone", e)
            false
        } catch (e: RuntimeException) {
            Log.i(TAG, "No ${kind.label} on this phone", e)
            false
        } catch (e: LinkageError) {
            // An older Android without something the encoder needs.
            false
        }
    }

    /** [bitmap] as a HEIC or AVIF file. */
    fun write(context: Context, kind: Kind, bitmap: Bitmap, quality: Int): ByteArray {
        val file = File.createTempFile("picture", ".tmp", context.cacheDir)
        try {
            val w = bitmap.width
            val h = bitmap.height
            val best = quality.coerceIn(0, 100)
            when (kind) {
                Kind.HEIC -> HeifWriter.Builder(file.path, w, h, HeifWriter.INPUT_MODE_BITMAP)
                    .setQuality(best).setMaxImages(1).build().use {
                        it.start()
                        it.addBitmap(bitmap)
                        it.stop(TIMEOUT_MILLIS)
                    }
                Kind.AVIF -> AvifWriter.Builder(file.path, w, h, AvifWriter.INPUT_MODE_BITMAP)
                    .setQuality(best).setMaxImages(1).build().use {
                        it.start()
                        it.addBitmap(bitmap)
                        it.stop(TIMEOUT_MILLIS)
                    }
            }
            val data = file.readBytes()
            // Some phones write a file that nothing can open. Reading a small version of it back finds that out
            // here, and not after it has been saved.
            val back = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = 8 })
                ?: throw IOException("This phone couldn’t write the picture as ${kind.label}.")
            back.recycle()
            return data
        } catch (e: IOException) {
            throw e
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Saving the picture was interrupted.", e)
        } catch (e: Exception) {
            // The encoder reports its troubles as plain exceptions.
            throw IOException("This phone couldn’t write the picture as ${kind.label}.", e)
        } finally {
            file.delete()
        }
    }

    private const val TAG = "FolioPictures"
    private const val SAMPLE_WIDTH = 320
    private const val SAMPLE_HEIGHT = 240
    private const val TIMEOUT_MILLIS = 30_000L
}
