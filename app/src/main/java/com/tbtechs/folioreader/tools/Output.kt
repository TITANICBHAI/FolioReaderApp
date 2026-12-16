package com.tbtechs.folioreader.tools

import android.app.ActivityManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import com.tbtechs.folioreader.data.describeFile
import java.io.IOException

/** A file the tools wrote into the Downloads folder. */
class SavedPdf(val uri: Uri, val name: String, val size: Long)

/**
 * A PDF being written into Downloads/Folio. It stays hidden from other apps until [commit], and
 * [abandon] removes it again if the work fails half way.
 */
class PendingPdf private constructor(private val context: Context, private val uri: Uri) {
    fun openForWriting(): ParcelFileDescriptor =
        context.contentResolver.openFileDescriptor(uri, "w") ?: throw IOException("The file can't be written.")

    fun commit(): SavedPdf {
        val visible = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        context.contentResolver.update(uri, visible, null, null)
        val (name, size) = describeFile(context, uri)
        return SavedPdf(uri, name, size)
    }

    fun abandon() {
        try {
            context.contentResolver.delete(uri, null, null)
        } catch (e: RuntimeException) {
            // Nothing more can be done for a file that cannot be removed.
        }
    }

    companion object {
        const val FOLDER = "Folio"

        /** Starts a new file; the system adds a number to the name when the name is taken. */
        fun create(context: Context, name: String): PendingPdf {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, pdfName(name))
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("The Downloads folder can't be written to.")
            return PendingPdf(context, uri)
        }
    }
}

/** A file name the person typed, made safe and ending in .pdf. */
fun pdfName(typed: String): String {
    val cleaned = typed.replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_").trim().trim('.')
    val stem = cleaned.removeSuffix(".pdf").removeSuffix(".PDF").trim().take(100).ifBlank { "Document" }
    return "$stem.pdf"
}

/** The most data one tool run may hold in memory: PDF files are written only once complete. */
fun memoryBudget(context: Context): Long {
    val info = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return (info.totalMem / 8).coerceIn(96L shl 20, 768L shl 20)
}
