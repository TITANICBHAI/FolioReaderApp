package com.tbtechs.folioreader.office.ppt

/** The record types of the binary PowerPoint format that the reader looks at. */
internal object Type {
    const val DOCUMENT = 0x03E8
    const val DOCUMENT_ATOM = 0x03E9
    const val SLIDE = 0x03EE
    const val SLIDE_ATOM = 0x03EF
    const val NOTES = 0x03F0
    const val ENVIRONMENT = 0x03F2
    const val SLIDE_PERSIST = 0x03F3
    const val SLIDE_SHOW_INFO = 0x03F9
    const val MAIN_MASTER = 0x03F8
    const val DRAWING_GROUP = 0x040B
    const val DRAWING = 0x040C
    const val FONT_COLLECTION = 0x07D5
    const val COLOR_SCHEME = 0x07F0
    const val PLACEHOLDER = 0x0BC3
    const val OUTLINE_TEXT_REF = 0x0F9E
    const val TEXT_HEADER = 0x0F9F
    const val TEXT_CHARS = 0x0FA0
    const val STYLE_TEXT = 0x0FA1
    const val MASTER_STYLE = 0x0FA3
    const val TEXT_BYTES = 0x0FA8
    const val TEXT_RULER = 0x0FA6
    const val FONT_ENTITY = 0x0FB7
    const val CSTRING = 0x0FBA
    const val SLIDE_NUMBER_FIELD = 0x0FD8
    const val HEADERS_FOOTERS = 0x0FD9
    const val HEADERS_FOOTERS_ATOM = 0x0FDA
    const val INTERACTIVE_INFO = 0x0FF2
    const val INTERACTIVE_ATOM = 0x0FF3
    const val TEXT_INTERACTIVE = 0x0FDF
    const val SLIDE_LIST = 0x0FF0
    const val USER_EDIT = 0x0FF5
    const val DATE_FIELD = 0x0FF7
    const val GENERIC_DATE_FIELD = 0x0FF8
    const val HEADER_FIELD = 0x0FF9
    const val FOOTER_FIELD = 0x0FFA
    const val EXTERNAL_LIST = 0x0409
    const val EXTERNAL_HYPERLINK = 0x0FD7
    const val EXTERNAL_HYPERLINK_ATOM = 0x0FD3
    const val PERSIST_DIRECTORY = 0x1772

    // The drawing records, shared by the old Office formats.
    const val DGG_CONTAINER = 0xF000
    const val BLIP_STORE = 0xF001
    const val DG_CONTAINER = 0xF002
    const val GROUP = 0xF003
    const val SHAPE = 0xF004
    const val BLIP_ENTRY = 0xF007
    const val GROUP_BOUNDS = 0xF009
    const val SHAPE_ATOM = 0xF00A
    const val PROPERTIES = 0xF00B
    const val TEXTBOX = 0xF00D
    const val CHILD_ANCHOR = 0xF00F
    const val CLIENT_ANCHOR = 0xF010
    const val CLIENT_DATA = 0xF011
    const val SECONDARY_PROPERTIES = 0xF121
    const val TERTIARY_PROPERTIES = 0xF122
}

/** One record: an 8 byte header and a body that, for containers, is more records. */
internal class Record(
    val data: ByteArray,
    val type: Int,
    val instance: Int,
    val version: Int,
    /** Where the body starts, and how long it is. */
    val start: Int,
    val length: Int,
) {
    val isContainer get() = version == 0xF
    val end get() = start + length

    val children: List<Record> by lazy { if (isContainer) parse(data, start, end) else emptyList() }

    fun child(type: Int): Record? = children.firstOrNull { it.type == type }

    fun child(type: Int, instance: Int): Record? = children.firstOrNull { it.type == type && it.instance == instance }

    fun all(type: Int): List<Record> = children.filter { it.type == type }

    fun u8(at: Int): Int = if (at in 0 until length) data[start + at].toInt() and 0xFF else 0

    fun u16(at: Int): Int = u8(at) or (u8(at + 1) shl 8)

    fun s16(at: Int): Int = u16(at).toShort().toInt()

    fun u32(at: Int): Int = u16(at) or (u16(at + 2) shl 16)

    fun bytes(): ByteArray = data.copyOfRange(start, end)

    fun utf16(): String = String(data, start, length and 1.inv(), Charsets.UTF_16LE)

    companion object {
        /** The record whose header is at [at], if there is one that fits before [limit]. */
        fun at(data: ByteArray, at: Int, limit: Int = data.size): Record? {
            if (at < 0 || at > limit - 8 || limit > data.size) return null
            fun u16(i: Int) = (data[i].toInt() and 0xFF) or (data[i + 1].toInt() and 0xFF shl 8)
            val first = u16(at)
            val long = u16(at + 4) or (u16(at + 6) shl 16)
            // A length that runs past what holds the record is cut there.
            val length = if (long < 0 || long > limit - at - 8) limit - at - 8 else long
            return Record(data, u16(at + 2), first shr 4, first and 0xF, at + 8, length)
        }

        fun parse(data: ByteArray, from: Int, to: Int): List<Record> {
            val result = ArrayList<Record>()
            var at = from
            while (result.size < 100_000) {
                val record = at(data, at, to) ?: break
                result.add(record)
                at = record.end
            }
            return result
        }
    }
}
