package com.tbtechs.folioreader.tools

/** Turns the text PDFium reads from a page into ordinary text. */
fun plainText(page: String): String {
    val result = StringBuilder(page.length)
    for ((index, character) in page.withIndex()) {
        when {
            // PDFium puts this where a word was split with a hyphen at the end of a line.
            character == '\uFFFE' -> result.append("-\n")
            character == '\r' -> if (page.getOrNull(index + 1) != '\n') result.append('\n')
            character == '\n' || character == '\t' -> result.append(character)
            character < ' ' || character == '\uFFFF' -> Unit
            else -> result.append(character)
        }
    }
    return result.toString().trim()
}
