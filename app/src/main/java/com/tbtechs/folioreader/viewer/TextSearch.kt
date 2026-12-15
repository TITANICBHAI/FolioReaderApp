package com.tbtechs.folioreader.viewer

import java.text.Normalizer

/**
 * Text reduced to what a search should compare: lower case, accents and ligatures folded, runs of
 * space collapsed and words split at line ends put back together. Each character remembers which
 * part of the original it came from, so a match can be highlighted there.
 */
class SearchableText private constructor(
    val text: String,
    private val starts: IntArray,
    private val ends: IntArray,
) {
    /** Non-overlapping matches of [query] (already folded) as ranges of the original text. */
    fun find(query: String, limit: Int = Int.MAX_VALUE): List<IntRange> {
        if (query.isEmpty()) return emptyList()
        val found = ArrayList<IntRange>()
        var from = 0
        while (found.size < limit) {
            val at = text.indexOf(query, from)
            if (at < 0) break
            found.add(starts[at] until ends[at + query.length - 1])
            from = at + query.length
        }
        return found
    }

    private class Builder(capacity: Int) {
        val text = StringBuilder(capacity)
        var starts = IntArray(capacity + 16)
        var ends = IntArray(capacity + 16)

        fun add(c: Char, from: Int, until: Int) {
            if (text.length == starts.size) {
                starts = starts.copyOf(starts.size * 2)
                ends = ends.copyOf(ends.size * 2)
            }
            starts[text.length] = from
            ends[text.length] = until
            text.append(c)
        }

        /** Makes the last character also cover [until], for marks that were folded away. */
        fun extend(until: Int) {
            if (text.isNotEmpty()) ends[text.length - 1] = until
        }
    }

    companion object {
        fun of(source: String): SearchableText {
            val out = Builder(source.length)
            var i = 0
            while (i < source.length) {
                val c = source[i]
                if (c == '\u0002' || c == '­') {
                    // A soft hyphen, or PDFium's mark for a word broken at a line end.
                    i++
                    while (i < source.length && (source[i] == '\n' || source[i] == '\r')) i++
                    continue
                }
                if ((c == '-' || c == '‐') && i + 2 < source.length && source[i + 1] == '\n' &&
                    source[i + 2].isLowerCase() && i > 0 && source[i - 1].isLetter()
                ) {
                    i += 2
                    continue
                }
                if (c.isWhitespace() || c == ' ') {
                    if (out.text.isNotEmpty() && out.text.last() == ' ') out.extend(i + 1) else out.add(' ', i, i + 1)
                    i++
                    continue
                }
                fold(c, i, out)
                i++
            }
            return SearchableText(out.text.toString(), out.starts, out.ends)
        }

        /** The query in the same form as the text it will be matched against. */
        fun query(typed: String): String = of(typed).text.trim()

        private fun fold(c: Char, at: Int, out: Builder) {
            val until = at + 1
            when {
                c.code < 0x80 -> out.add(if (c in 'A'..'Z') c + 32 else c, at, until)
                // Accents written as separate marks.
                c in '̀'..'ͯ' -> out.extend(until)
                c == '​' || c == '‌' || c == '‍' || c == '﻿' -> out.extend(until)
                c == '‘' || c == '’' || c == '‚' || c == '′' -> out.add('\'', at, until)
                c == '“' || c == '”' || c == '„' || c == '″' -> out.add('"', at, until)
                c in '‐'..'―' || c == '−' -> out.add('-', at, until)
                c == 'ﬀ' -> ligature("ff", at, out)
                c == 'ﬁ' -> ligature("fi", at, out)
                c == 'ﬂ' -> ligature("fl", at, out)
                c == 'ﬃ' -> ligature("ffi", at, out)
                c == 'ﬄ' -> ligature("ffl", at, out)
                // Full-width forms used in East Asian text.
                c in '！'..'～' -> out.add((c.code - 0xFEE0).toChar().lowercaseChar(), at, until)
                // Latin, Greek and Cyrillic letters lose their accents; other scripts keep their marks.
                c in 'À'..'ɏ' || c in 'Ḁ'..'ỿ' || c in 'Ͱ'..'ӿ' -> {
                    var added = false
                    for (part in Normalizer.normalize(c.toString(), Normalizer.Form.NFD)) {
                        if (part !in '̀'..'ͯ') {
                            out.add(part.lowercaseChar(), at, until)
                            added = true
                        }
                    }
                    if (!added) out.extend(until)
                }
                else -> out.add(c.lowercaseChar(), at, until)
            }
        }

        private fun ligature(letters: String, at: Int, out: Builder) {
            for (letter in letters) out.add(letter, at, at + 1)
        }
    }
}
