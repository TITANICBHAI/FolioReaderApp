package com.tbtechs.folioreader.office.ppt

import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The "summary information" of the old Office formats: a short table of numbered properties. */
internal object SummaryProperties {
    private const val TEXT = 30
    private const val WIDE_TEXT = 31
    private const val TIME = 64

    fun read(data: ByteArray): List<Pair<String, String>> {
        fun u16(at: Int) = if (at >= 0 && at + 2 <= data.size) {
            (data[at].toInt() and 0xFF) or (data[at + 1].toInt() and 0xFF shl 8)
        } else {
            0
        }
        fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)

        val section = u32(44)
        if (section <= 0 || section >= data.size) return emptyList()
        val offsets = HashMap<Int, Int>()
        val count = u32(section + 4).coerceIn(0, 200)
        for (i in 0 until count) offsets[u32(section + 8 + i * 8)] = section + u32(section + 12 + i * 8)

        val page = offsets[1]?.let { u16(it + 4) } ?: 1252
        val charset = when (page) {
            65001 -> Charsets.UTF_8
            1200 -> Charsets.UTF_16LE
            else -> if (Charset.isSupported("windows-$page")) Charset.forName("windows-$page") else Charsets.ISO_8859_1
        }

        fun value(id: Int): String? {
            val at = offsets[id] ?: return null
            if (at < 0 || at + 8 > data.size) return null
            return when (u32(at)) {
                TEXT, WIDE_TEXT -> {
                    val wide = u32(at) == WIDE_TEXT
                    val length = (u32(at + 4) * if (wide) 2 else 1).coerceIn(0, data.size - at - 8)
                    String(data, at + 8, length, if (wide) Charsets.UTF_16LE else charset)
                        .substringBefore('\u0000').trim().takeIf { it.isNotEmpty() }
                }
                TIME -> {
                    // Hundred-nanosecond steps since 1601.
                    val time = (u32(at + 4).toLong() and 0xFFFFFFFFL) or (u32(at + 8).toLong() shl 32)
                    val millis = time / 10_000 - 11_644_473_600_000L
                    if (millis <= 0) {
                        null
                    } else {
                        val format = SimpleDateFormat("yyyy-MM-dd", Locale.US)
                        format.timeZone = TimeZone.getTimeZone("UTC")
                        format.format(Date(millis))
                    }
                }
                else -> null
            }
        }

        return listOfNotNull(
            value(2)?.let { "Title" to it },
            value(4)?.let { "Author" to it },
            value(12)?.let { "Created" to it },
            value(13)?.let { "Modified" to it },
        )
    }
}
