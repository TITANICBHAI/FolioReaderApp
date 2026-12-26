package com.tbtechs.folioreader.engine

import android.os.ParcelFileDescriptor
import com.tbtechs.folioreader.pdfkit.CompressReport
import com.tbtechs.folioreader.pdfkit.CompressSettings
import com.tbtechs.folioreader.pdfkit.PdfCompressor
import com.tbtechs.folioreader.pdfkit.PdfReader
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

object PdfShrink {
    /** A copy of [source] without its password, which [estimate] can be asked about many times. */
    fun unlocked(source: PdfFile, target: File) {
        ParcelFileDescriptor.open(
            target,
            ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
        ).use { PdfTools.savePlain(source, it) }
    }

    /** About the size [shrink] would give for a copy made by [unlocked]. Null if [cancelled]. */
    fun estimate(plain: File, settings: CompressSettings, cancelled: () -> Boolean = { false }): Long? =
        RandomAccessFile(plain, "r").use { input ->
            PdfCompressor(PdfReader.open(input), AndroidImageCodec, settings).estimate(plain.length(), cancelled)
        }

    /**
     * Writes a smaller copy of [source] to [target], using [workFolder] for temporary files, and opens the
     * result to make sure it has every page. Returns null if [cancelled]. The copy has no password, and it is
     * not necessarily smaller: the caller compares sizes before keeping it.
     */
    fun shrink(
        source: PdfFile,
        settings: CompressSettings,
        workFolder: File,
        target: File,
        progress: (done: Int, total: Int) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false },
    ): CompressReport? {
        workFolder.mkdirs()
        val plain = File.createTempFile("plain", ".pdf", workFolder)
        val parked = File.createTempFile("parked", ".bin", workFolder)
        try {
            ParcelFileDescriptor.open(
                plain, ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE,
            ).use { PdfTools.savePlain(source, it) }
            val report = RandomAccessFile(plain, "r").use { input ->
                RandomAccessFile(parked, "rw").use { spill ->
                    target.outputStream().use { output ->
                        PdfCompressor(PdfReader.open(input), AndroidImageCodec, settings, spill)
                            .compress(output, progress, cancelled)
                    }
                }
            } ?: return null
            ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY).use { descriptor ->
                PdfFile.open(descriptor).use { result ->
                    if (result.pageCount != source.pageCount) throw IOException("The smaller copy lost pages.")
                }
            }
            return report
        } finally {
            plain.delete()
            parked.delete()
        }
    }
}
