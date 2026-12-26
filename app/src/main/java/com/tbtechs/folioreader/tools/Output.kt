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

const val PDF_TYPE = "application/pdf"
const val TEXT_TYPE = "text/plain"
const val DOCX_TYPE = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
const val PPTX_TYPE = "application/vnd.openxmlformats-officedocument.presentationml.presentation"

private fun extensionFor(type: String) = when (type) {
    "image/jpeg" -> "jpg"
    "image/png" -> "png"
    "image/webp" -> "webp"
    "image/heic" -> "heic"
    "image/avif" -> "avif"
    "image/gif" -> "gif"
    "image/bmp" -> "bmp"
    "image/tiff" -> "tif"
    "image/x-icon" -> "ico"
    TEXT_TYPE -> "txt"
    DOCX_TYPE -> "docx"
    PPTX_TYPE -> "pptx"
    "application/vnd.openxmlformats-officedocument.presentationml.slideshow" -> "ppsx"
    "application/vnd.openxmlformats-officedocument.presentationml.template" -> "potx"
    "application/vnd.ms-powerpoint.presentation.macroEnabled.12" -> "pptm"
    else -> "pdf"
}

/** A file the tools wrote into the Downloads folder. */
class SavedPdf(val uri: Uri, val name: String, val size: Long)

/**
 * A file being written into Downloads/Folio. It stays hidden from other apps until [commit], and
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

        /**
         * Starts a new file, inside the folder [folder] of Downloads/Folio when one is given; the system
         * adds a number to the name when the name is taken.
         */
        fun create(context: Context, name: String, type: String = PDF_TYPE, folder: String? = null): PendingPdf {
            val path = Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER + folder?.let { "/" + folderName(it) }.orEmpty()
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(name, extensionFor(type)))
                put(MediaStore.MediaColumns.MIME_TYPE, type)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IOException("The Downloads folder can't be written to.")
            return PendingPdf(context, uri)
        }
    }
}

private fun cleanName(typed: String) =
    typed.replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_").trim().trim('.')

/** A file name the person typed, made safe and ending in .[extension]. */
fun fileName(typed: String, extension: String): String {
    val stem = cleanName(typed).removeSuffix(".$extension").removeSuffix(".${extension.uppercase()}")
        .trim().take(100).ifBlank { "Document" }
    return "$stem.$extension"
}

fun pdfName(typed: String): String = fileName(typed, "pdf")

fun folderName(typed: String): String = cleanName(typed).take(100).trim().ifBlank { "Document" }

/** The most data one tool run may hold in memory: PDF files are written only once complete. */
fun memoryBudget(context: Context): Long {
    val info = ActivityManager.MemoryInfo()
    context.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
    return (info.totalMem / 8).coerceIn(96L shl 20, 768L shl 20)
}
