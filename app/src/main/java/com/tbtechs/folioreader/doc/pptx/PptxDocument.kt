package com.tbtechs.folioreader.doc.pptx

import android.content.Context
import android.graphics.Canvas
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.OutlineItem
import com.tbtechs.folioreader.doc.UnsupportedFileException
import com.tbtechs.folioreader.doc.canvas.CanvasDocument
import com.tbtechs.folioreader.doc.canvas.CanvasPage
import com.tbtechs.folioreader.office.EMU_PER_POINT
import com.tbtechs.folioreader.office.OpcPackage
import com.tbtechs.folioreader.office.PptxReader
import com.tbtechs.folioreader.office.PresetLibrary
import java.io.IOException

private val MEDIA_WITH_PLAYBACK = setOf("mp4", "m4v", "mov", "wmv", "avi", "mpg", "mpeg", "mkv", "webm", "mp3", "wav", "m4a", "wma", "aac", "ogg")

/** A PowerPoint presentation (.pptx, .ppsx, .potx), drawn slide by slide. */
class PptxDocument private constructor(
    private val reader: PptxReader,
    private val pictures: Pictures,
    override val notice: String?,
    private val info: List<Pair<String, String>>,
) : CanvasDocument() {
    private val mode = RenderMode()
    private val renderer = SlideRenderer(reader, pictures, mode)
    private var titles: List<OutlineItem>? = null

    override val kind = DocKind.SLIDES
    override val pageCount: Int get() = reader.slideCount
    override fun pageWidth(page: Int): Float = (reader.width / EMU_PER_POINT).toFloat()
    override fun pageHeight(page: Int): Float = (reader.height / EMU_PER_POINT).toFloat()

    override fun buildPage(page: Int): CanvasPage = renderer.render(reader.slide(page))

    override val damagedMessage: String get() = "This slide is damaged and can't be shown."

    /** Printing and saving as PDF draw pictures sharper and leave out blurred shadows. */
    @Synchronized
    override fun draw(page: Int, canvas: Canvas) {
        mode.export = true
        try {
            super.draw(page, canvas)
        } finally {
            mode.export = false
        }
    }

    @Synchronized
    override fun outline(): List<OutlineItem> {
        titles?.let { return it }
        val list = List(pageCount) { i -> OutlineItem(reader.title(i) ?: "Slide ${i + 1}", 0, i, 0f) }
        titles = list
        return list
    }

    override fun properties(): List<Pair<String, String>> = reader.properties() + info

    @Synchronized
    override fun close() {
        super.close()
        pictures.clear()
        reader.opc.close()
    }

    companion object {
        @Volatile
        private var presets: PresetLibrary? = null

        private fun presetsOf(context: Context): PresetLibrary {
            presets?.let { return it }
            synchronized(this) {
                presets?.let { return it }
                val text = context.applicationContext.assets.open("presets.txt").bufferedReader().use { it.readText() }
                return PresetLibrary(text).also { presets = it }
            }
        }

        /**
         * Opens the presentation in [pkg], which the document then owns: it is closed with the document,
         * or at once if the presentation can't be opened.
         */
        fun open(context: Context, pkg: OpcPackage): PptxDocument {
            try {
                val reader = PptxReader.open(pkg, presetsOf(context))
                return PptxDocument(reader, Pictures(pkg), noticeFor(pkg), coreProperties(pkg))
            } catch (e: IOException) {
                pkg.close()
                throw UnsupportedFileException(e.message ?: "This presentation is damaged and can't be opened.")
            } catch (e: RuntimeException) {
                pkg.close()
                throw e
            }
        }

        /** What the file contains that the reader can't show, found without reading any slide. */
        internal fun noticeFor(pkg: OpcPackage): String? {
            val names = pkg.names()
            val missing = ArrayList<String>()
            if (names.any { it.startsWith("ppt/charts/") && it.endsWith(".xml") }) missing.add("charts")
            if (names.any { it.startsWith("ppt/diagrams/data") } && names.none { it.startsWith("ppt/diagrams/drawing") }) missing.add("SmartArt graphics")
            if (names.any { it.startsWith("ppt/media/") && it.substringAfterLast('.') in MEDIA_WITH_PLAYBACK }) missing.add("videos and audio")
            if (names.any { it.startsWith("ppt/media/") && (it.endsWith(".emf") || it.endsWith(".wmf")) }) missing.add("some picture formats")
            if (names.any { it.startsWith("ppt/ink/") }) missing.add("handwriting")
            if (missing.isEmpty()) return null
            val list = if (missing.size == 1) missing[0] else missing.dropLast(1).joinToString(", ") + " and " + missing.last()
            return "This presentation has $list that can't be shown."
        }

        private fun coreProperties(pkg: OpcPackage): List<Pair<String, String>> {
            val out = ArrayList<Pair<String, String>>()
            try {
                val part = pkg.relationships("").first("core-properties")?.target ?: "docProps/core.xml"
                val root = pkg.xml(part) ?: return out
                fun text(name: String): String? = root.child(name)?.text?.trim()?.takeIf { it.isNotEmpty() }
                text("title")?.let { out.add("Title" to it) }
                text("creator")?.let { out.add("Author" to it) }
                text("created")?.let { out.add("Created" to dateOf(it)) }
                text("modified")?.let { out.add("Modified" to dateOf(it)) }
            } catch (e: IOException) {
                // The file information is a courtesy; leave it out if it can't be read.
            }
            return out
        }

        private fun dateOf(stamp: String): String =
            if (stamp.length >= 10 && stamp[4] == '-' && stamp[7] == '-') stamp.substring(0, 10) else stamp
    }
}
