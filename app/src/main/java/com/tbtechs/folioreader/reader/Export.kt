package com.tbtechs.folioreader.reader

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.util.Log
import androidx.core.content.FileProvider
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import android.graphics.pdf.PdfDocument as PlatformPdf

private fun safeName(name: String) =
    name.replace(Regex("[/\\\\:*?\"<>|\\u0000-\\u001F]"), "_").takeLast(120).ifBlank { "document" }

private fun copyStream(context: Context, source: Uri, target: OutputStream) {
    val input = context.contentResolver.openInputStream(source) ?: throw IOException("The file can't be read.")
    input.use { it.copyTo(target, 64 * 1024) }
}

fun mimeType(context: Context, source: Uri, name: String): String =
    context.contentResolver.getType(source)?.takeIf { it != "application/octet-stream" }
        ?: when (name.substringAfterLast('.', "").lowercase()) {
            "pdf" -> "application/pdf"
            "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
            "ppt" -> "application/vnd.ms-powerpoint"
            "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
            "txt" -> "text/plain"
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            else -> "application/octet-stream"
        }

/** A copy of the file that other apps may read, through our file provider. Call off the main thread. */
fun shareableCopy(context: Context, source: Uri, name: String): Uri {
    val folder = File(context.cacheDir, "share").apply { mkdirs() }
    val target = File(folder, safeName(name))
    target.outputStream().use { copyStream(context, source, it) }
    return FileProvider.getUriForFile(context, "${context.packageName}.files", target)
}

fun sendFile(context: Context, uri: Uri, type: String) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(type)
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = ClipData.newRawUri(null, uri)
    context.startActivity(Intent.createChooser(send, null))
}

/** Opens a web, mail or phone link. Other kinds of link are not followed. */
fun openLink(context: Context, link: String): Boolean {
    val uri = Uri.parse(link.trim())
    if (uri.scheme?.lowercase() !in setOf("http", "https", "mailto", "tel")) return false
    return try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}

/** Sends the document to the system print dialog. [context] must be an activity. */
fun printDocument(context: Context, name: String, document: Document, source: Uri, password: String?) {
    val manager = context.getSystemService(PrintManager::class.java)
    val application = context.applicationContext
    val adapter = object : PrintDocumentAdapter() {
        override fun onLayout(
            oldAttributes: PrintAttributes?, newAttributes: PrintAttributes,
            cancellationSignal: CancellationSignal?, callback: LayoutResultCallback, extras: Bundle?,
        ) {
            if (cancellationSignal?.isCanceled == true) {
                callback.onLayoutCancelled()
                return
            }
            val info = PrintDocumentInfo.Builder(safeName(name))
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(document.pageCount)
                .build()
            callback.onLayoutFinished(info, oldAttributes != newAttributes)
        }

        override fun onWrite(
            pages: Array<out PageRange>, destination: ParcelFileDescriptor,
            cancellationSignal: CancellationSignal?, callback: WriteResultCallback,
        ) {
            Thread {
                try {
                    FileOutputStream(destination.fileDescriptor).use { output ->
                        if (document.kind == DocKind.PDF) {
                            writePdf(application, source, password, output)
                        } else {
                            drawPdf(document, output, stopped = { cancellationSignal?.isCanceled == true })
                        }
                    }
                    if (cancellationSignal?.isCanceled == true) {
                        callback.onWriteCancelled()
                    } else {
                        callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                    }
                } catch (e: IOException) {
                    Log.w("Folio", "Printing failed", e)
                    callback.onWriteFailed(e.message)
                } catch (e: RuntimeException) {
                    Log.w("Folio", "Printing failed", e)
                    callback.onWriteFailed(e.message)
                }
            }.start()
        }
    }
    manager.print(safeName(name), adapter, null)
}

/** The original bytes, except that an encrypted PDF is first rewritten so the printer can read it. */
private fun writePdf(context: Context, source: Uri, password: String?, output: OutputStream) {
    val pfd = context.contentResolver.openFileDescriptor(source, "r") ?: throw IOException("The file can't be read.")
    pfd.use {
        val encrypted = try {
            PdfFile.open(pfd, password).use { it.isEncrypted }
        } catch (e: IOException) {
            false
        }
        if (!encrypted) {
            copyStream(context, source, output)
            return
        }
        val folder = File(context.cacheDir, "tools").apply { mkdirs() }
        val temporary = File.createTempFile("print", ".pdf", folder)
        try {
            PdfFile.open(pfd, password).use { pdf ->
                ParcelFileDescriptor.open(temporary, ParcelFileDescriptor.MODE_WRITE_ONLY).use { target ->
                    val order = IntArray(pdf.pageCount) { it }
                    PdfTools.organize(pdf, order, IntArray(order.size), target, forceNew = true)
                }
            }
            temporary.inputStream().use { it.copyTo(output, 64 * 1024) }
        } finally {
            temporary.delete()
        }
    }
}

/** Draws every page of [document] into a new PDF. Nothing is written if [stopped] turns true on the way. */
internal fun drawPdf(
    document: Document,
    output: OutputStream,
    stopped: () -> Boolean,
    progress: (done: Int, total: Int) -> Unit = { _, _ -> },
    /** Which pages to draw, counted from 0; all of them unless said. */
    pages: IntArray = IntArray(document.pageCount) { it },
) {
    val pdf = PlatformPdf()
    try {
        for ((done, index) in pages.withIndex()) {
            if (stopped()) return
            progress(done, pages.size)
            val width = document.pageWidth(index)
            val height = document.pageHeight(index)
            // Keep pages no bigger than A4's long side; pictures can be thousands of points.
            val scale = minOf(1f, 842f / maxOf(width, height))
            val info = PlatformPdf.PageInfo.Builder(
                (width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1), index + 1,
            ).create()
            val page = pdf.startPage(info)
            val canvas: Canvas = page.canvas
            canvas.scale(scale, scale)
            document.draw(index, canvas)
            pdf.finishPage(page)
        }
        pdf.writeTo(output)
    } finally {
        pdf.close()
    }
}
