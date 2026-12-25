package com.tbtechs.folioreader.office.ppt

import com.tbtechs.folioreader.office.AutoShape
import com.tbtechs.folioreader.office.PartSource
import com.tbtechs.folioreader.office.PresetLibrary
import com.tbtechs.folioreader.office.Slide
import com.tbtechs.folioreader.office.SlideDeck
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** Why a presentation can't be opened, in words that can be shown to the person. */
class PptException(message: String) : IOException(message)

private const val MASTER_UNIT = 1587.5
private const val MOST_DOCUMENT = 256 * 1024 * 1024

/** The text of one text box or outline entry, with the records that format it. */
internal class TextSource(val kind: Int, val atoms: List<Record>) {
    val text: String by lazy {
        val chars = atoms.firstOrNull { it.type == Type.TEXT_CHARS }
        chars?.utf16() ?: atoms.firstOrNull { it.type == Type.TEXT_BYTES }?.let {
            String(it.data, it.start, it.length, Charsets.ISO_8859_1)
        }.orEmpty()
    }

    fun atom(type: Int): Record? = atoms.firstOrNull { it.type == type }

    companion object {
        /** Splits a run of records at every text header. */
        fun of(records: List<Record>): List<TextSource> {
            val result = ArrayList<TextSource>()
            var kind = -1
            var atoms = ArrayList<Record>()
            for (record in records) {
                if (record.type == Type.TEXT_HEADER) {
                    if (kind >= 0) result.add(TextSource(kind, atoms))
                    kind = record.u32(0).coerceIn(0, 8)
                    atoms = ArrayList()
                } else if (kind >= 0) {
                    atoms.add(record)
                }
            }
            if (kind >= 0) result.add(TextSource(kind, atoms))
            return result
        }
    }
}

/** A slide, master or notes page as the document lists it. */
internal class Listed(val persistId: Int, val slideId: Int, records: List<Record>) {
    val texts: List<TextSource> by lazy { TextSource.of(records) }
}

internal class Master(
    val scheme: IntArray,
    /** The text styles for each of the nine kinds of text. */
    val styles: Array<Array<LevelStyle>>,
    val drawing: Drawing,
    /** The master's shapes by their id, for the shapes that take after them. */
    val byId: Map<Int, RawShape>,
    /** For a title master, the main master behind it. */
    val parent: Master?,
    val followsParentShapes: Boolean,
)

/** What the header and footer settings ask for. */
internal class Footers(val flags: Int, val date: String?, val header: String?, val footer: String?) {
    companion object {
        fun of(record: Record?): Footers? {
            val atom = record?.child(Type.HEADERS_FOOTERS_ATOM) ?: return null
            fun text(instance: Int) = record.child(Type.CSTRING, instance)?.utf16()?.trimEnd('\u0000')
            return Footers(atom.u16(2), text(0), text(1), text(2))
        }

        val NONE = Footers(0, null, null, null)
    }
}

/**
 * Reads a presentation in the format of PowerPoint 97 to 2003 (.ppt, .pps, .pot). The file is a small
 * file system holding one stream of nested records and another with the pictures.
 */
class PptReader private constructor(
    private val file: CompoundFile,
    override val presets: PresetLibrary,
    private val data: ByteArray,
    private val persisted: Map<Int, Int>,
    document: Record,
) : SlideDeck {
    override val width: Double
    override val height: Double
    private val firstSlideNumber: Int
    internal val fonts = HashMap<Int, String>()
    private val defaults: LevelStyle
    private val otherStyle: Array<LevelStyle>
    private val slides: List<Listed>
    private val masterList: List<Listed>
    private val notesList: Map<Int, Listed>
    private val documentFooters: Footers
    internal val hyperlinks = HashMap<Int, Pair<String?, String?>>()
    private val masters = HashMap<Int, Master?>()
    private val blips: PptPictures
    override val pictures: PartSource get() = blips
    internal val today: String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date())

    override val slideCount: Int get() = slides.size

    init {
        val atom = document.child(Type.DOCUMENT_ATOM) ?: throw PptException(DAMAGED)
        width = atom.u32(0).coerceIn(1, MOST_SIZE) * MASTER_UNIT
        height = atom.u32(4).coerceIn(1, MOST_SIZE) * MASTER_UNIT
        firstSlideNumber = atom.u16(32)

        val environment = document.child(Type.ENVIRONMENT)
        for (entity in environment?.child(Type.FONT_COLLECTION)?.all(Type.FONT_ENTITY).orEmpty()) {
            val name = String(entity.data, entity.start, minOf(entity.length, 64) and 1.inv(), Charsets.UTF_16LE)
            fonts[entity.instance] = name.substringBefore('\u0000')
        }
        val characters = environment?.child(CHARACTER_DEFAULTS)?.let { TextStyles.character(Cursor(it)) } ?: CharProps()
        val paragraphs = environment?.child(PARAGRAPH_DEFAULTS)?.let { TextStyles.paragraph(Cursor(it, 2)) } ?: ParaProps()
        defaults = LevelStyle(paragraphs, characters)
        val other = environment?.child(Type.MASTER_STYLE, OTHER_TEXT)
        val plain = Array(LEVELS) { defaults }
        otherStyle = other?.let { TextStyles.master(it, plain) } ?: plain

        fun list(instance: Int): List<Listed> {
            val children = document.child(Type.SLIDE_LIST, instance)?.children.orEmpty()
            val starts = children.indices.filter { children[it].type == Type.SLIDE_PERSIST }
            return starts.mapIndexed { n, at ->
                val entry = children[at]
                val end = starts.getOrElse(n + 1) { children.size }
                Listed(entry.u32(0), entry.u32(12), children.subList(at + 1, end))
            }
        }
        slides = list(0)
        masterList = list(1)
        notesList = list(2).associateBy { it.slideId }
        documentFooters = Footers.of(document.child(Type.HEADERS_FOOTERS, 3)) ?: Footers.NONE

        for (link in document.child(Type.EXTERNAL_LIST)?.all(Type.EXTERNAL_HYPERLINK).orEmpty()) {
            val id = link.child(Type.EXTERNAL_HYPERLINK_ATOM)?.u32(0) ?: continue
            fun text(instance: Int) = link.child(Type.CSTRING, instance)?.utf16()?.trimEnd('\u0000')
            hyperlinks[id] = text(1) to text(3)
        }
        blips = PptPictures(file, document.child(Type.DRAWING_GROUP))
    }

    private fun persistedRecord(id: Int): Record? = persisted[id]?.let { Record.at(data, it) }

    private fun schemeOf(container: Record): IntArray? {
        val atom = container.child(Type.COLOR_SCHEME, 1)?.takeIf { it.length >= 32 } ?: return null
        return IntArray(8) { i ->
            val value = atom.u32(i * 4)
            0xFF000000.toInt() or (value and 0xFF shl 16) or (value and 0xFF00) or (value ushr 16 and 0xFF)
        }
    }

    @Synchronized
    private fun master(slideId: Int, depth: Int = 0): Master? {
        if (masters.containsKey(slideId)) return masters[slideId]
        masters[slideId] = null
        val listed = masterList.firstOrNull { it.slideId == slideId } ?: return null
        val record = persistedRecord(listed.persistId) ?: return null
        val atom = record.child(Type.SLIDE_ATOM)
        val flags = atom?.u16(20) ?: 0
        // A title master is stored like a slide and builds on a main master.
        val parent = if (record.type == Type.SLIDE && depth == 0) atom?.let { master(it.u32(12), depth + 1) } else null

        val styles = Array(TEXT_KINDS) { Array(LEVELS) { defaults } }
        styles[OTHER_TEXT] = otherStyle
        for (kind in BUILD_ORDER) {
            // Centred, half and quarter body text build on body text; centred titles on titles.
            val base = parent?.styles?.get(kind) ?: when (kind) {
                5, 7, 8 -> styles[1]
                6 -> styles[0]
                OTHER_TEXT -> otherStyle
                else -> styles[kind]
            }
            val own = record.child(Type.MASTER_STYLE, kind)
            styles[kind] = own?.let { TextStyles.master(it, base) } ?: base
        }

        val drawing = Drawing.of(record)
        val byId = HashMap<Int, RawShape>(parent?.byId.orEmpty())
        fun index(shapes: List<RawShape>) {
            for (shape in shapes) {
                byId[shape.id] = shape
                index(shape.members)
            }
        }
        index(drawing.shapes)
        val scheme = if (flags and FOLLOW_SCHEME != 0 && parent != null) parent.scheme else schemeOf(record) ?: parent?.scheme ?: DEFAULT_SCHEME
        return Master(scheme, styles, drawing, byId, parent, flags and FOLLOW_SHAPES != 0).also { masters[slideId] = it }
    }

    private fun plainMaster(): Master = Master(
        DEFAULT_SCHEME, Array(TEXT_KINDS) { if (it == OTHER_TEXT) otherStyle else Array(LEVELS) { defaults } },
        Drawing.EMPTY, emptyMap(), null, false,
    )

    @Synchronized
    override fun slide(index: Int): Slide {
        val listed = slides[index]
        val record = persistedRecord(listed.persistId)?.takeIf { it.type == Type.SLIDE } ?: throw PptException(DAMAGED)
        val atom = record.child(Type.SLIDE_ATOM) ?: throw PptException(DAMAGED)
        val flags = atom.u16(20)
        val master = master(atom.u32(12))
            ?: masterList.firstNotNullOfOrNull { master(it.slideId) }
            ?: plainMaster()
        val scheme = if (flags and FOLLOW_SCHEME != 0) master.scheme else schemeOf(record) ?: master.scheme
        val drawing = Drawing.of(record)
        val footers = Footers.of(record.child(Type.HEADERS_FOOTERS)) ?: documentFooters

        val builder = SlideBuilder(this, scheme, master, footers, firstSlideNumber + index, listed.texts)
        val background = if (flags and FOLLOW_BACKGROUND != 0) {
            builder.background(master.drawing.background)
        } else {
            builder.background(drawing.background)
        }
        if (flags and FOLLOW_SHAPES != 0) {
            val own = drawing.shapes.map { it.placement }.filter { it != 0 }.toSet()
            master.parent?.takeIf { master.followsParentShapes }?.let { builder.decorations(it.drawing, own) }
            builder.decorations(master.drawing, own)
        }
        builder.add(drawing.shapes)

        // Not every program fills in the outline list; some keep the words on the slide only.
        val title = tidyTitle(
            outlineTitle(listed)
                ?: builder.shapes.filterIsInstance<AutoShape>().firstOrNull { it.isTitle }?.text?.plainText(),
        )
        return Slide(
            index, width, height, background, builder.shapes, title, emptySet(),
            notesOf(atom.u32(16)),
        )
    }

    private fun notesOf(id: Int): String? {
        val listed = notesList[id] ?: return null
        val record = persistedRecord(listed.persistId)?.takeIf { it.type == Type.NOTES } ?: return null
        val body = Drawing.of(record).shapes.firstOrNull { it.placement == NOTES_BODY || it.placement == MASTER_NOTES_BODY }
        val text = body?.textbox?.let { box -> TextSource.of(box.children).firstOrNull()?.text }
        return text?.replace('\r', '\n')?.replace('\u000B', '\n')?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun outlineTitle(listed: Listed): String? = listed.texts.firstOrNull { it.kind == 0 || it.kind == 6 }?.text

    private fun tidyTitle(text: String?): String? =
        text?.replace('\r', ' ')?.replace('\n', ' ')?.replace('\u000B', ' ')?.trim()?.takeIf { it.isNotEmpty() }

    override fun title(index: Int): String? {
        val listed = slides.getOrNull(index) ?: return null
        tidyTitle(outlineTitle(listed))?.let { return it }
        return try {
            slide(index).title
        } catch (e: IOException) {
            null
        } catch (e: RuntimeException) {
            null
        }
    }

    override fun properties(): List<Pair<String, String>> {
        val result = ArrayList<Pair<String, String>>()
        result.add("Slides" to slideCount.toString())
        result.add("Slide size" to "%.1f × %.1f in".format(width / 914400.0, height / 914400.0))
        return result + summary()
    }

    /** What the file says it contains that can't be shown. */
    fun missing(): List<String> {
        val result = ArrayList<String>()
        if (blips.hasUnreadableKinds()) result.add("some picture formats")
        return result
    }

    /** Title and author, from the property stream every Office file of that time has. */
    private fun summary(): List<Pair<String, String>> = try {
        val bytes = file.bytes("\u0005SummaryInformation", 1 shl 20)
        if (bytes == null) emptyList() else SummaryProperties.read(bytes)
    } catch (e: IOException) {
        emptyList()
    } catch (e: RuntimeException) {
        emptyList()
    }

    override fun close() = file.close()

    companion object {
        private const val DAMAGED = "This presentation is damaged and can't be opened."
        private const val TOO_OLD = "This presentation is in a format older than PowerPoint 97, which Folio can't open."
        private const val PROTECTED = "This presentation is password protected, which Folio can't open yet."
        private const val ENCRYPTED_MARK = 0xF3D1C4DF.toInt()
        private const val CHARACTER_DEFAULTS = 0x0FA4
        private const val PARAGRAPH_DEFAULTS = 0x0FA5
        private const val OTHER_TEXT = 4
        private const val TEXT_KINDS = 9
        private const val NOTES_BODY = 12
        private const val MASTER_NOTES_BODY = 6
        private const val MOST_SIZE = 100_000
        private const val FOLLOW_SHAPES = 1
        private const val FOLLOW_SCHEME = 2
        private const val FOLLOW_BACKGROUND = 4
        private val BUILD_ORDER = intArrayOf(0, 1, 2, 4, 5, 6, 7, 8)
        private val DEFAULT_SCHEME = intArrayOf(
            -1, 0xFF000000.toInt(), 0xFF808080.toInt(), 0xFF000000.toInt(), 0xFFBBE0E3.toInt(),
            0xFF333399.toInt(), 0xFF009999.toInt(), 0xFF99CC00.toInt(),
        )

        /** Opens the presentation in [source]. The reader keeps the file open until it is closed. */
        fun open(source: File, presets: PresetLibrary): PptReader {
            val file = CompoundFile.open(source)
            try {
                return read(file, presets)
            } catch (e: IOException) {
                file.close()
                throw e
            } catch (e: RuntimeException) {
                file.close()
                throw PptException(DAMAGED)
            }
        }

        private fun read(file: CompoundFile, presets: PresetLibrary): PptReader {
            // A file saved for both old and new PowerPoint keeps the new version in a folder of its own.
            val dual = file.enter("PP97_DUALSTORAGE")
            // PowerPoint 95 and earlier kept a directory of their own beside the document.
            if (!dual && "PersistentStorage Directory" in file.names()) throw PptException(TOO_OLD)
            val user = file.bytes("Current User", 1 shl 20)?.let { Record.at(it, 0) }
            if (user != null && user.u32(4) == ENCRYPTED_MARK) throw PptException(PROTECTED)
            if (file.size("PowerPoint Document") < 0) {
                throw PptException(TOO_OLD)
            }
            val data = file.bytes("PowerPoint Document", MOST_DOCUMENT)
                ?: throw PptException("This presentation is too large to open.")

            val persisted = HashMap<Int, Int>()
            var documentId = follow(data, user?.u32(8) ?: 0, persisted)
            var top: List<Record>? = null
            if (documentId < 0) {
                // The pointer to the newest save is damaged: look for the saves themselves.
                top = Record.parse(data, 0, data.size)
                val last = top.lastOrNull { it.type == Type.USER_EDIT }
                if (last != null) documentId = follow(data, last.start - 8, persisted)
            }
            val document = persisted[documentId]?.let { Record.at(data, it) }?.takeIf { it.type == Type.DOCUMENT }
                ?: (top ?: Record.parse(data, 0, data.size)).lastOrNull { it.type == Type.DOCUMENT }
                ?: throw PptException(DAMAGED)
            return PptReader(file, presets, data, persisted, document)
        }

        /**
         * Walks the saves from the newest, at [from], to the oldest, noting where each object was last
         * written. Returns the id of the document, or -1 when [from] doesn't point at a save.
         */
        private fun follow(data: ByteArray, from: Int, persisted: HashMap<Int, Int>): Int {
            var offset = from
            var document = -1
            val seen = HashSet<Int>()
            while (seen.add(offset)) {
                val edit = Record.at(data, offset)?.takeIf { it.type == Type.USER_EDIT } ?: break
                if (edit.length >= 32 && edit.u32(28) != 0) throw PptException(PROTECTED)
                if (document < 0) document = edit.u32(16)
                val directory = Record.at(data, edit.u32(12))?.takeIf { it.type == Type.PERSIST_DIRECTORY }
                if (directory != null) {
                    var at = 0
                    while (at + 4 <= directory.length) {
                        val head = directory.u32(at)
                        at += 4
                        val first = head and 0xFFFFF
                        var n = 0
                        while (n < head ushr 20 && at + 4 <= directory.length) {
                            persisted.getOrPut(first + n) { directory.u32(at) }
                            at += 4
                            n++
                        }
                    }
                }
                offset = edit.u32(8)
                if (offset <= 0) break
            }
            return document
        }
    }
}
