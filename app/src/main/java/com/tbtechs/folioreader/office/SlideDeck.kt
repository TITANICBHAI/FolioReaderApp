package com.tbtechs.folioreader.office

import java.io.Closeable
import java.io.InputStream

/** The pictures of a presentation, by the names its shapes use for them. */
interface PartSource {
    /** The size of [part] in bytes, or -1 when there is no such part. */
    fun sizeOf(part: String): Long

    /** A fresh stream over [part], or null when there is no such part. */
    fun stream(part: String): InputStream?
}

/** A presentation that has been opened, whatever file format it came in. */
interface SlideDeck : Closeable {
    val presets: PresetLibrary

    /** The size of a slide in EMU. */
    val width: Double
    val height: Double
    val slideCount: Int
    val pictures: PartSource

    fun slide(index: Int): Slide

    fun title(index: Int): String?

    /** Name and value pairs for the file information dialog. */
    fun properties(): List<Pair<String, String>>
}
