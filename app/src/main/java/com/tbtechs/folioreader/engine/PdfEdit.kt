package com.tbtechs.folioreader.engine

import android.os.ParcelFileDescriptor
import com.tbtechs.folioreader.pdfkit.PdfEncryption
import com.tbtechs.folioreader.pdfkit.PdfReader
import com.tbtechs.folioreader.pdfkit.PdfWriter
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

object PdfEdit {
    /** Answers [question] about [source] from a plain copy of it made in [workFolder]. */
    fun <T> read(source: PdfFile, workFolder: File, question: PdfReader.() -> T): T {
        workFolder.mkdirs()
        val plain = File.createTempFile("plain", ".pdf", workFolder)
        try {
            ParcelFileDescriptor.open(
                plain, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { PdfTools.savePlain(source, it) }
            return RandomAccessFile(plain, "r").use { PdfReader.open(it).question() }
        } finally {
            plain.delete()
        }
    }

    /**
     * Writes a copy of [source] to [target] with [change] made to it, protected by [encryption] when given,
     * using [workFolder] for temporary files. The copy is then opened, with [password], to make sure it has
     * every page. The source's own password and limits are not carried over.
     */
    fun edit(
        source: PdfFile,
        workFolder: File,
        target: File,
        encryption: PdfEncryption? = null,
        password: String? = null,
        change: PdfReader.() -> Unit = {},
    ) {
        workFolder.mkdirs()
        val plain = File.createTempFile("plain", ".pdf", workFolder)
        try {
            ParcelFileDescriptor.open(
                plain, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { PdfTools.savePlain(source, it) }
            RandomAccessFile(plain, "r").use { input ->
                val reader = PdfReader.open(input)
                reader.change()
                target.outputStream().use { PdfWriter(reader, encryption = encryption).write(it) }
            }
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfFile.open(descriptor, password).use { result ->
                    if (result.pageCount != source.pageCount) throw IOException("The new copy lost pages.")
                }
            }
        } finally {
            plain.delete()
        }
    }
}
