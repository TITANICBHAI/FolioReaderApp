package com.tbtechs.folioreader.office

/** Symbol fonts such as Wingdings are not on Android; their usual bullets are shown with ordinary characters. */
internal fun bulletText(char: String, font: String?): String {
    val f = font?.lowercase() ?: ""
    if (char.isEmpty()) return "\u2022"
    if (!(f.startsWith("wingdings") || f == "symbol" || f.startsWith("webdings"))) return char
    var code = char[0].code
    if (code in 0xF020..0xF0FF) code -= 0xF000
    return when (code.toChar()) {
        '\u00A7' -> "\u25AA"
        '\u00D8' -> "\u27A2"
        '\u00FC' -> "\u2713"
        'q' -> "\u2751"
        'v' -> "\u2756"
        'l' -> "\u25CF"
        'n' -> "\u25A0"
        'o' -> "\u25A1"
        'u' -> "\u25C6"
        '\u00F0' -> "\u2794"
        '\u00FE' -> "\u2611"
        else -> "\u2022"
    }
}
