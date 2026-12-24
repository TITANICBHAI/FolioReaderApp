package com.tbtechs.folioreader.doc.pptx

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.tbtechs.folioreader.office.OpcPackage
import com.tbtechs.folioreader.office.PartSource
import java.io.BufferedInputStream
import java.io.IOException

private const val MAX_PIXELS = 3_000_000L

/**
 * Pictures from inside an Office file, decoded when a page is drawn and kept within a fixed
 * amount of memory. Pictures are shrunk while they are decoded so that a 40 megapixel photo
 * never needs 160 MB.
 */
internal class Pictures(private val parts: PartSource) {
    /** A picture decoded for [side], or (with [w] and [h] set) a piece of one cut out at [x], [y]. */
    private class Key(val part: String, val side: Int, val x: Int = 0, val y: Int = 0, val w: Int = 0, val h: Int = 0) {
        override fun equals(other: Any?) =
            other is Key && other.part == part && other.side == side && other.x == x && other.y == y && other.w == w && other.h == h

        override fun hashCode(): Int {
            var hash = part.hashCode()
            for (v in intArrayOf(side, x, y, w, h)) hash = hash * 31 + v
            return hash
        }
    }

    private val cache = object : LruCache<Key, Bitmap>(budget()) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }

    /** Parts that failed to decode, so that every redraw does not try again. */
    private val failed = HashSet<String>()

    private val sizes = HashMap<String, IntArray>()

    /**
     * The picture [part], decoded so that its longer side is at most [wantedSide] pixels (and never
     * much more than needed), or null if the picture can't be decoded.
     */
    @Synchronized
    fun get(part: String, wantedSide: Int): Bitmap? {
        if (part in failed) return null
        val side = bucket(wantedSide)
        val key = Key(part, side)
        cache.get(key)?.let { return it }
        // A larger version that is already decoded is good enough for a smaller request.
        var larger = side * 2
        while (larger <= 2048) {
            cache.get(Key(part, larger))?.let { return it }
            larger *= 2
        }
        val decoded = try {
            decode(part, side)
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            null
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
        if (decoded == null) {
            failed.add(part)
            return null
        }
        cache.put(key, decoded)
        return decoded
    }

    /**
     * The pixels [x], [y], [width] x [height] of [bitmap] (the picture [part] as [get] returned it) as
     * a bitmap of their own. Stretched on its own it never blends in the pixels next to the piece, which
     * is what drawing a part of a bigger bitmap would do along the cut. Null if it can't be made.
     */
    @Synchronized
    fun piece(part: String, bitmap: Bitmap, x: Int, y: Int, width: Int, height: Int): Bitmap? {
        if (x < 0 || y < 0 || width <= 0 || height <= 0 || x + width > bitmap.width || y + height > bitmap.height) return null
        val key = Key(part, bitmap.width, x, y, width, height)
        cache.get(key)?.let { return it }
        val copy = try {
            Bitmap.createBitmap(bitmap, x, y, width, height)
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            null
        } catch (e: RuntimeException) {
            null
        } ?: return null
        cache.put(key, copy)
        return copy
    }

    /** The size of the picture [part] in pixels as stored in the file (width, height), or null if it can't be read. */
    @Synchronized
    fun dimensions(part: String): IntArray? {
        sizes[part]?.let { return it }
        if (part in failed) return null
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        try {
            val input = parts.stream(part) ?: return null
            input.use { BitmapFactory.decodeStream(BufferedInputStream(it, 64 * 1024), null, bounds) }
        } catch (e: IOException) {
            return null
        } catch (e: RuntimeException) {
            return null
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val size = intArrayOf(bounds.outWidth, bounds.outHeight)
        sizes[part] = size
        return size
    }

    @Synchronized
    fun clear() {
        cache.evictAll()
        failed.clear()
        sizes.clear()
    }

    private fun bucket(side: Int): Int {
        var b = 256
        while (b < side && b < 2048) b *= 2
        return b
    }

    private fun decode(part: String, side: Int): Bitmap? {
        val size = parts.sizeOf(part)
        if (size <= 0L || size > OpcPackage.MAX_MEDIA) return null
        val bounds = BitmapFactory.Options()
        bounds.inJustDecodeBounds = true
        val input = parts.stream(part) ?: return null
        input.use { BitmapFactory.decodeStream(BufferedInputStream(it, 64 * 1024), null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / (sample * 2) >= side || bounds.outWidth.toLong() * bounds.outHeight / (sample.toLong() * sample) > MAX_PIXELS) {
            sample *= 2
        }
        val options = BitmapFactory.Options()
        options.inSampleSize = sample
        val again = parts.stream(part) ?: return null
        return again.use { BitmapFactory.decodeStream(BufferedInputStream(it, 64 * 1024), null, options) }
    }

    private fun budget(): Int {
        val max = Runtime.getRuntime().maxMemory()
        return (max / 10).coerceIn(8L * 1024 * 1024, 48L * 1024 * 1024).toInt()
    }
}
