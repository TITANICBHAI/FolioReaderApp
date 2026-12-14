package com.tbtechs.folioreader.doc

import android.graphics.Bitmap
import android.util.LruCache
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile

class PdfDocument(val file: PdfFile) : Document {
    private val texts = LruCache<Int, TextPage>(64)
    private val links = LruCache<Int, List<PageLink>>(64)

    override val kind = DocKind.PDF
    override val pageCount get() = file.pageCount
    override fun pageWidth(page: Int) = file.width(page)
    override fun pageHeight(page: Int) = file.height(page)

    override fun render(page: Int, target: Bitmap, left: Int, top: Int, width: Int, height: Int): Boolean =
        file.render(page, target, -left, -top, width, height) == PdfException.OK

    override fun cancelRender() = file.cancelRender()

    override fun textPage(page: Int): TextPage? =
        texts.get(page) ?: file.textPage(page)?.also { texts.put(page, it) }

    override fun links(page: Int): List<PageLink> =
        links.get(page) ?: file.links(page).also { links.put(page, it) }

    override fun outline(): List<OutlineItem> = file.outline()

    override val canCopy get() = file.canCopy
    override val canPrint get() = file.canPrint

    override val notice: String?
        get() = if (file.isXfa) "This PDF uses XFA forms, which only Adobe's software can display." else null

    override fun properties(): List<Pair<String, String>> = buildList {
        for ((tag, label) in listOf(
            "Title" to "Title", "Author" to "Author", "Subject" to "Subject",
            "Creator" to "Created with", "Producer" to "PDF producer",
        )) {
            file.meta(tag)?.let { add(label to it) }
        }
        for ((tag, label) in listOf("CreationDate" to "Created", "ModDate" to "Modified")) {
            file.meta(tag)?.let { add(label to formatPdfDate(it)) }
        }
        if (file.isEncrypted) add("Security" to "Encrypted")
    }

    override fun close() = file.close()

    /** Turns "D:20240131120000+05'30'" into "2024-01-31 12:00". */
    private fun formatPdfDate(value: String): String {
        val digits = value.removePrefix("D:").takeWhile(Char::isDigit)
        if (digits.length < 8) return value
        val date = "${digits.substring(0, 4)}-${digits.substring(4, 6)}-${digits.substring(6, 8)}"
        return if (digits.length >= 12) "$date ${digits.substring(8, 10)}:${digits.substring(10, 12)}" else date
    }
}
