package com.tbtechs.folioreader.doc

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Guesses the encoding of a text file: byte order mark first, then strict UTF-8, then Windows-1252. */
object TextDecoder {
    fun decode(bytes: ByteArray, truncated: Boolean = false): Pair<String, String> {
        fun startsWith(vararg prefix: Int) =
            bytes.size >= prefix.size && prefix.indices.all { bytes[it] == prefix[it].toByte() }

        if (startsWith(0xEF, 0xBB, 0xBF)) return String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8"
        if (startsWith(0xFF, 0xFE)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16"
        if (startsWith(0xFE, 0xFF)) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16"

        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val output = CharBuffer.allocate(bytes.size + 1)
        // A truncated file may end in the middle of a character, which is not an error.
        val result = decoder.decode(ByteBuffer.wrap(bytes), output, !truncated)
        if (!result.isError) {
            output.flip()
            return output.toString() to "UTF-8"
        }
        return String(bytes, Charset.forName("windows-1252")) to "Windows-1252"
    }
}
