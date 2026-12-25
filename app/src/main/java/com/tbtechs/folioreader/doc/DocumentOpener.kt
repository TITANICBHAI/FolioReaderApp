package com.tbtechs.folioreader.doc

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import com.tbtechs.folioreader.doc.docx.WordDocument
import com.tbtechs.folioreader.doc.pptx.SlidesDocument
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.office.OpcPackage
import com.tbtechs.folioreader.office.ppt.CompoundFile
import java.io.File
import java.io.IOException

sealed interface OpenResult {
    class Success(val document: Document) : OpenResult
    class PasswordRequired(val wrongPassword: Boolean) : OpenResult
    class Failure(val message: String) : OpenResult
}

/** Thrown with a message that can be shown to the person as it is. */
class UnsupportedFileException(message: String) : IOException(message)

/** Works out what a file is from its content and opens it with the matching reader. */
object DocumentOpener {
    private const val HEADER_BYTES = 4096
    private const val MAX_COPY_BYTES = 768L * 1024 * 1024

    fun open(context: Context, uri: Uri, name: String, password: String? = null): OpenResult {
        var temporary: File? = null
        var descriptor: ParcelFileDescriptor? = null
        return try {
            var pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: return OpenResult.Failure("This file can't be opened.")
            descriptor = pfd
            // Some providers hand out pipes; the readers need to seek, so copy those first.
            if (!isSeekable(pfd)) {
                temporary = copyToCache(context, pfd)
                pfd.close()
                pfd = ParcelFileDescriptor.open(temporary, ParcelFileDescriptor.MODE_READ_ONLY)
                descriptor = pfd
            }
            val header = readHeader(pfd)
            if (header.isEmpty()) return OpenResult.Failure("This file is empty.")
            when (sniff(header, name)) {
                FileType.PDF -> OpenResult.Success(PdfDocument(PdfFile.open(pfd, password)))
                FileType.IMAGE -> {
                    val file = temporary ?: copyToCache(context, pfd).also { temporary = it }
                    OpenResult.Success(ImageDocument.open(file))
                }
                FileType.TEXT -> {
                    val file = temporary ?: copyToCache(context, pfd).also { temporary = it }
                    OpenResult.Success(TextDocument.open(file))
                }
                FileType.ZIP -> {
                    val file = temporary ?: copyToCache(context, pfd).also { temporary = it }
                    openPackage(context, file)
                }
                FileType.OLE -> {
                    val file = temporary ?: copyToCache(context, pfd).also { temporary = it }
                    openCompound(context, file)
                }
                FileType.UNKNOWN -> OpenResult.Failure("This type of file isn't supported.")
            }
        } catch (e: PdfException) {
            if (e.needsPassword) {
                OpenResult.PasswordRequired(wrongPassword = password != null)
            } else {
                OpenResult.Failure(describe(e))
            }
        } catch (e: UnsupportedFileException) {
            OpenResult.Failure(e.message.orEmpty())
        } catch (e: SecurityException) {
            OpenResult.Failure("Folio no longer has permission to read this file. Open it again from your files.")
        } catch (e: java.io.FileNotFoundException) {
            OpenResult.Failure("This file was moved or deleted.")
        } catch (e: IOException) {
            OpenResult.Failure("This file couldn't be read. It may be damaged.")
        } catch (e: OutOfMemoryError) {
            OpenResult.Failure("This file is too large to open on this device.")
        } catch (e: RuntimeException) {
            // Damaged files can trip parsers in unexpected ways; fail the file, not the app.
            OpenResult.Failure("This file couldn't be opened. It may be damaged.")
        } finally {
            try {
                descriptor?.close()
            } catch (ignored: IOException) {
            }
            // Readers keep what they need open, so the copy can be removed right away.
            temporary?.delete()
        }
    }

    /** A zip file: an Office document if it is one, otherwise something Folio can't read. */
    private fun openPackage(context: Context, file: File): OpenResult {
        val pkg = try {
            OpcPackage.open(file)
        } catch (e: IOException) {
            return OpenResult.Failure("This file is damaged, or it is a compressed file that Folio can't read.")
        }
        var owned = false
        try {
            val main = pkg.mainPart()
            return when {
                main != null && main.startsWith("ppt/") -> {
                    owned = true
                    OpenResult.Success(SlidesDocument.open(context, pkg))
                }
                main != null && main.startsWith("word/") -> {
                    owned = true
                    OpenResult.Success(WordDocument.open(pkg))
                }
                main != null && main.startsWith("xl/") -> OpenResult.Failure("Spreadsheets can't be opened. Folio reads documents, slides, PDFs, pictures and text.")
                pkg.has("mimetype") && String(pkg.bytes("mimetype", 512) ?: ByteArray(0), Charsets.US_ASCII).startsWith("application/epub") ->
                    OpenResult.Failure("E-books can't be opened. Folio reads documents, slides, PDFs, pictures and text.")
                pkg.has("mimetype") -> OpenResult.Failure("OpenDocument files can't be opened yet. Save the file as Word, PowerPoint or PDF first.")
                else -> OpenResult.Failure("This type of file isn't supported.")
            }
        } finally {
            if (!owned) pkg.close()
        }
    }

    /** A file of the older Office formats, or a protected newer one: what is in it says which. */
    private fun openCompound(context: Context, file: File): OpenResult {
        val names = try {
            CompoundFile.open(file).use { it.names().toSet() }
        } catch (e: IOException) {
            return OpenResult.Failure("This file is damaged and can't be opened.")
        }
        return when {
            "PowerPoint Document" in names || "PP40" in names -> OpenResult.Success(SlidesDocument.openOld(context, file))
            "EncryptedPackage" in names -> OpenResult.Failure("This file is password protected, which Folio can't open yet.")
            "WordDocument" in names -> OpenResult.Failure("Old Word files (.doc) can't be opened yet. Save the file as .docx or PDF first.")
            "Workbook" in names || "Book" in names ->
                OpenResult.Failure("Spreadsheets can't be opened. Folio reads documents, slides, PDFs, pictures and text.")
            else -> OpenResult.Failure("This type of file isn't supported.")
        }
    }

    private fun describe(e: PdfException) = when (e.code) {
        PdfException.FILE -> "This file is empty or couldn't be read."
        PdfException.SECURITY -> "This PDF is protected in a way that isn't supported."
        PdfException.MEMORY -> "Not enough memory to open this file."
        else -> "This PDF is damaged and can't be opened."
    }

    /** Opens a PDF for the tools. Throws [PdfException] (see [PdfException.needsPassword]), [UnsupportedFileException] or an IOException. */
    fun openPdf(context: Context, uri: Uri, name: String, password: String? = null): PdfFile {
        var temporary: File? = null
        var descriptor: ParcelFileDescriptor? = null
        try {
            var pfd = context.contentResolver.openFileDescriptor(uri, "r")
                ?: throw java.io.FileNotFoundException()
            descriptor = pfd
            if (!isSeekable(pfd)) {
                temporary = copyToCache(context, pfd)
                pfd.close()
                pfd = ParcelFileDescriptor.open(temporary, ParcelFileDescriptor.MODE_READ_ONLY)
                descriptor = pfd
            }
            val header = readHeader(pfd)
            if (header.isEmpty()) throw UnsupportedFileException("This file is empty.")
            if (sniff(header, name) != FileType.PDF) throw UnsupportedFileException("This isn't a PDF file.")
            return PdfFile.open(pfd, password)
        } finally {
            try {
                descriptor?.close()
            } catch (ignored: IOException) {
            }
            temporary?.delete()
        }
    }

    /** What to tell the person when [openPdf] or other file work fails. */
    fun explain(e: Throwable): String = when (e) {
        is PdfException -> if (e.needsPassword) "This PDF needs a password." else describe(e)
        is UnsupportedFileException -> e.message.orEmpty()
        is SecurityException -> "Folio can't read this file any more. Choose it again."
        is java.io.FileNotFoundException -> "This file was moved or deleted."
        is IOException -> "This file couldn't be read or written."
        is OutOfMemoryError -> "There isn't enough memory for this. Try fewer or smaller files."
        else -> "Something went wrong. The file may be damaged."
    }

    private fun isSeekable(pfd: ParcelFileDescriptor): Boolean {
        if (pfd.statSize < 0) return false
        return try {
            Os.lseek(pfd.fileDescriptor, 0, OsConstants.SEEK_CUR)
            true
        } catch (e: ErrnoException) {
            false
        }
    }

    private fun copyToCache(context: Context, source: ParcelFileDescriptor): File {
        val folder = File(context.cacheDir, "open").apply { mkdirs() }
        val target = File.createTempFile("doc", null, folder)
        try {
            val duplicate = ParcelFileDescriptor.dup(source.fileDescriptor)
            ParcelFileDescriptor.AutoCloseInputStream(duplicate).use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > MAX_COPY_BYTES) throw UnsupportedFileException("This file is too large to open.")
                        output.write(buffer, 0, count)
                    }
                }
            }
            return target
        } catch (e: IOException) {
            target.delete()
            throw e
        }
    }

    private fun readHeader(pfd: ParcelFileDescriptor): ByteArray {
        val buffer = ByteArray(HEADER_BYTES)
        var read = 0
        try {
            while (read < buffer.size) {
                val count = Os.pread(pfd.fileDescriptor, buffer, read, buffer.size - read, read.toLong())
                if (count <= 0) break
                read += count
            }
        } catch (e: ErrnoException) {
            throw IOException(e)
        }
        return buffer.copyOf(read)
    }

    private enum class FileType { PDF, ZIP, OLE, IMAGE, TEXT, UNKNOWN }

    private fun sniff(header: ByteArray, name: String): FileType {
        fun startsWith(offset: Int, vararg bytes: Int) =
            header.size >= offset + bytes.size && bytes.indices.all { header[offset + it] == bytes[it].toByte() }

        val textName = name.endsWith(".txt", ignoreCase = true)
        return when {
            startsWith(0, 0x50, 0x4B, 0x03, 0x04) -> FileType.ZIP
            startsWith(0, 0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1) -> FileType.OLE
            startsWith(0, 0xFF, 0xD8, 0xFF) || startsWith(0, 0x89, 0x50, 0x4E, 0x47) ||
                startsWith(0, 0x47, 0x49, 0x46, 0x38) || (startsWith(0, 0x52, 0x49, 0x46, 0x46) && startsWith(8, 0x57, 0x45, 0x42, 0x50)) ||
                (startsWith(4, 0x66, 0x74, 0x79, 0x70) && isHeif(header)) -> FileType.IMAGE
            startsWith(0, 0x25, 0x50, 0x44, 0x46, 0x2D) -> FileType.PDF
            // A PDF may carry junk before its header, within the first kilobyte.
            !textName && hasPdfMarker(header) -> FileType.PDF
            looksLikeText(header) -> FileType.TEXT
            name.endsWith(".pdf", ignoreCase = true) -> FileType.PDF
            else -> FileType.UNKNOWN
        }
    }

    private fun isHeif(header: ByteArray): Boolean {
        if (header.size < 12) return false
        val brand = String(header, 8, 4, Charsets.US_ASCII)
        return brand in setOf("heic", "heix", "mif1", "msf1", "avif", "hevc")
    }

    private fun hasPdfMarker(header: ByteArray): Boolean =
        String(header, 0, minOf(header.size, 1024), Charsets.ISO_8859_1).contains("%PDF-")

    private fun looksLikeText(header: ByteArray): Boolean {
        if (header.size >= 2) {
            val a = header[0].toInt() and 0xFF
            val b = header[1].toInt() and 0xFF
            if ((a == 0xFF && b == 0xFE) || (a == 0xFE && b == 0xFF)) return true
        }
        var controls = 0
        for (byte in header) {
            val value = byte.toInt() and 0xFF
            if (value == 0) return false
            if (value < 0x20 && value != 9 && value != 10 && value != 12 && value != 13 && value != 27) controls++
        }
        return controls * 20 < header.size
    }
}
