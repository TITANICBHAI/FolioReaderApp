package com.tbtechs.folioreader.data

import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import java.io.File
import java.io.IOException
import java.security.MessageDigest

private const val MAX_THUMBNAILS = 5L * 1024 * 1024
private const val MAX_COPY = 25L * 1024 * 1024
private const val MAX_COPIES = 50L * 1024 * 1024
private const val MAX_COPY_COUNT = 10

private fun hash(text: String): String =
    MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

/** Deletes the oldest files until the folder fits both limits. */
private fun trim(folder: File, maxBytes: Long, maxFiles: Int = Int.MAX_VALUE) {
    val files = folder.listFiles()?.sortedByDescending { it.lastModified() } ?: return
    var total = 0L
    files.forEachIndexed { index, file ->
        total += file.length()
        if (total > maxBytes || index >= maxFiles) file.delete()
    }
}

/** First-page previews for the file list, kept in the cache folder. */
class Thumbnails(context: Context) {
    private val folder = File(context.cacheDir, "thumbs")

    fun file(uri: String) = File(folder, hash(uri) + ".jpg")

    fun load(uri: String): Bitmap? = file(uri).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }

    fun save(uri: String, bitmap: Bitmap) {
        folder.mkdirs()
        try {
            file(uri).outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            trim(folder, MAX_THUMBNAILS)
        } catch (e: IOException) {
            Log.w("Folio", "Could not save a preview", e)
        }
    }

    fun rename(from: String, to: String) {
        file(from).renameTo(file(to))
    }

    fun delete(uri: String) {
        file(uri).delete()
    }

    fun totalBytes(): Long = folder.listFiles()?.sumOf { it.length() } ?: 0L

    fun clear() {
        folder.listFiles()?.forEach { it.delete() }
    }
}

/**
 * Private copies of files that came from another app and cannot be reopened later. Small, few,
 * and the oldest go first.
 */
class Copies(private val context: Context) {
    private val folder = File(context.filesDir, "copies")

    fun file(name: String) = File(folder, name)

    /** Copies the file if it is small enough; returns the copy's name. */
    fun save(uri: Uri, displayName: String, size: Long): String? {
        if (size > MAX_COPY) return null
        folder.mkdirs()
        val safe = displayName.replace(Regex("[^\\p{L}\\p{N}._ -]"), "_").takeLast(60)
        val name = hash(uri.toString()).take(12) + "-" + safe
        val target = file(name)
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_COPY) throw IOException("Too large to keep")
                        output.write(buffer, 0, count)
                    }
                }
            } ?: return null
            trim(folder, MAX_COPIES, MAX_COPY_COUNT)
            name.takeIf { target.isFile }
        } catch (e: IOException) {
            target.delete()
            null
        } catch (e: SecurityException) {
            target.delete()
            null
        }
    }

    fun delete(name: String) {
        file(name).delete()
    }

    fun totalBytes(): Long = folder.listFiles()?.sumOf { it.length() } ?: 0L

    fun clear() {
        folder.listFiles()?.forEach { it.delete() }
    }
}

/** The display name and size the file's provider reports; size is -1 when unknown. */
fun describeFile(context: Context, uri: Uri): Pair<String, Long> {
    if (uri.scheme == "file") {
        val file = File(uri.path.orEmpty())
        return file.name to file.length()
    }
    var name: String? = null
    var size = -1L
    try {
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        context.contentResolver.query(uri, columns, null, null, null)?.use { cursor: Cursor ->
            if (cursor.moveToFirst()) {
                if (!cursor.isNull(0)) name = cursor.getString(0)
                if (!cursor.isNull(1)) size = cursor.getLong(1)
            }
        }
    } catch (e: RuntimeException) {
        // Providers from other apps can fail in any way; fall back to the address.
        Log.w("Folio", "Could not read file details", e)
    }
    val fallback = uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() } ?: "Document"
    return (name?.takeIf { it.isNotBlank() } ?: fallback) to size
}

fun formatSize(bytes: Long): String = when {
    bytes < 0 -> ""
    bytes < 1024 -> "$bytes B"
    bytes < 1024 * 1024 -> "${bytes / 1024} KB"
    bytes < 1024L * 1024 * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    else -> "%.2f GB".format(bytes / (1024.0 * 1024.0 * 1024.0))
}
