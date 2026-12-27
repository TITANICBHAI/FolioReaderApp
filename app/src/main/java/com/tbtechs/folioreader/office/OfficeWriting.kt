package com.tbtechs.folioreader.office

import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** What the writers of Word and PowerPoint files share. */

internal const val XML_HEAD = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n"
internal const val PACKAGE_RELS = "http://schemas.openxmlformats.org/package/2006/relationships"
internal const val OFFICE_RELS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
internal const val DRAWING_NS = "http://schemas.openxmlformats.org/drawingml/2006/main"

/** [text] as it may stand in XML: markup escaped and the characters XML can't hold left out. */
internal fun escapeXml(text: String): String {
    val result = StringBuilder(text.length)
    var i = 0
    while (i < text.length) {
        val c = text[i]
        when {
            c == '&' -> result.append("&amp;")
            c == '<' -> result.append("&lt;")
            c == '>' -> result.append("&gt;")
            c == '"' -> result.append("&quot;")
            c.isHighSurrogate() -> if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                result.append(c).append(text[i + 1])
                i++
            }
            c.isLowSurrogate() -> Unit
            c < ' ' && c != '\t' && c != '\n' && c != '\r' -> Unit
            c == '\uFFFE' || c == '\uFFFF' -> Unit
            else -> result.append(c)
        }
        i++
    }
    return result.toString()
}

internal fun ZipOutputStream.part(name: String, bytes: ByteArray) {
    putNextEntry(ZipEntry(name))
    write(bytes)
    closeEntry()
}

internal fun ZipOutputStream.part(name: String, xml: String) = part(name, (XML_HEAD + xml).toByteArray(Charsets.UTF_8))

/** One link of a .rels part. */
internal fun relationship(id: String, kind: String, target: String) =
    "<Relationship Id=\"$id\" Type=\"$OFFICE_RELS/$kind\" Target=\"$target\"/>"

internal fun relationships(links: String) = "<Relationships xmlns=\"$PACKAGE_RELS\">$links</Relationships>"

/** The endings a picture in an Office file may have, and what they are. */
internal val PICTURE_DEFAULTS =
    "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
        "<Default Extension=\"jpg\" ContentType=\"image/jpeg\"/>" +
        "<Default Extension=\"png\" ContentType=\"image/png\"/>"
