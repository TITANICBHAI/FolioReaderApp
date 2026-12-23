package com.tbtechs.folioreader.tools

/** Turns the text PDFium reads from a page into ordinary text. */
fun plainText(page: String): String {
    val result = StringBuilder(page.length)
    var broken = false
    for ((index, character) in page.withIndex()) {
        // The line break of a word that was split is already written.
        if (broken && (character == '\r' || character == '\n')) continue
        broken = false
        when {
            // PDFium's marks for a word split with a hyphen at the end of a line; which one depends on its build.
            character == '\u0002' || character == '\uFFFE' -> if (result.lastOrNull()?.isLetter() == true) {
                result.append("-\n")
                broken = true
            }
            character == '\r' -> if (page.getOrNull(index + 1) != '\n') result.append('\n')
            character == '\n' || character == '\t' -> result.append(character)
            character < ' ' || character == '\uFFFF' -> Unit
            else -> result.append(character)
        }
    }
    return result.toString().trim()
}
