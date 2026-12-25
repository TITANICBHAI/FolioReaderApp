package com.tbtechs.folioreader.doc.docx

import com.tbtechs.folioreader.office.docx.Block
import com.tbtechs.folioreader.office.docx.Paragraph
import com.tbtechs.folioreader.office.docx.Section
import com.tbtechs.folioreader.office.docx.Table
import com.tbtechs.folioreader.doc.canvas.UNITS
import kotlin.math.max

private const val MAX_PAGES = 5000
private const val SEPARATOR = 12f * UNITS

/** Turns blocks into bands: the spacing between paragraphs and the rules about what stays together. */
internal fun flow(blocks: List<Block>, width: Float, setting: Setting): List<Band> {
    val paragraphs = ParagraphLayout(setting) { note, noteWidth -> Stack(flow(note.blocks, noteWidth, setting)) }
    val tables = TableLayout({ inside, insideWidth -> flow(inside, insideWidth, setting) }, setting.maxHeight)
    val result = ArrayList<Band>()
    var after = 0f
    var previous: Paragraph? = null
    var keep = false
    var pending = ArrayList<String>()
    for (block in blocks) {
        when (block) {
            is Paragraph -> {
                val format = block.format
                val bands = paragraphs.bands(block, width)
                val first = bands.firstOrNull()
                if (first == null) {
                    pending.addAll(block.bookmarks)
                    continue
                }
                val same = previous?.let { it.format.style == format.style && (it.format.contextualSpacing || format.contextualSpacing) } == true
                first.gap = if (same) 0f else after + format.spaceBefore * UNITS
                first.canBreakBefore = !keep
                if (format.pageBreakBefore) first.newPage = true
                first.bookmarks = pending + block.bookmarks
                pending = ArrayList()
                if (format.outlineLevel >= 0) {
                    val title = block.plainText().replace('\n', ' ').replace('\t', ' ').trim()
                    val number = block.marker?.text
                    if (title.isNotEmpty()) first.heading = (if (number != null && number.length > 1) "$number $title" else title) to format.outlineLevel
                }
                if (format.keepNext) bands.forEachIndexed { i, band -> if (i > 0) band.canBreakBefore = false }
                after = format.spaceAfter * UNITS
                keep = format.keepNext
                previous = block
                result.addAll(bands)
            }
            is Table -> {
                val bands = tables.bands(block, width)
                val first = bands.firstOrNull() ?: continue
                first.gap = after
                if (keep) first.canBreakBefore = false
                if (pending.isNotEmpty()) {
                    first.bookmarks = pending + first.bookmarks
                    pending = ArrayList()
                }
                after = 0f
                keep = false
                previous = null
                result.addAll(bands)
            }
        }
    }
    return result
}

internal class Placed(val band: Band, val x: Float, val y: Float)

/** One page: where everything on it goes, in layout units. */
internal class WordPage(
    val section: Section,
    /** The number written by page fields. */
    val number: Int,
    val firstOfSection: Boolean,
    val top: Float,
    val bottom: Float,
) {
    val items = ArrayList<Placed>()
    val notes = ArrayList<Stack>()
    var lowest = top

    val noteHeight: Float get() = if (notes.isEmpty()) 0f else SEPARATOR + notes.sumOf { it.height.toDouble() }.toFloat()

    val notesTop: Float get() = bottom - noteHeight
}

/** Puts the bands of every section onto pages. */
internal class Paginator(private val setting: Setting) {
    val pages = ArrayList<WordPage>()
    var cutShort = false
        private set

    fun add(section: Section) {
        val setup = section.setup
        val width = setup.width * UNITS
        val height = setup.height * UNITS
        val left = setup.left * UNITS
        val textWidth = max(width - left - setup.right * UNITS, 72f * UNITS)
        val gap = setup.columnGap * UNITS
        val columnWidth = max((textWidth - gap * (setup.columns - 1)) / setup.columns, 36f * UNITS)
        val bands = flow(section.blocks, columnWidth, setting)

        // A tall header or footer pushes the text away from the edge.
        val headerBottom = setup.headerDistance * UNITS + Stack(flow(section.header, textWidth, setting)).height
        val footerTop = setup.footerDistance * UNITS + Stack(flow(section.footer, textWidth, setting)).height
        val top = minOf(max(setup.top * UNITS, headerBottom), height * 0.6f)
        val bottom = max(height - max(setup.bottom * UNITS, footerTop), top + height * 0.2f)

        var firstOfSection = true
        fun newPage(): WordPage {
            val number = if (firstOfSection && section.firstPageNumber != null) section.firstPageNumber else (pages.lastOrNull()?.number ?: 0) + 1
            return WordPage(section, number, firstOfSection, top, bottom).also {
                pages.add(it)
                firstOfSection = false
            }
        }

        val before = pages.lastOrNull()
        val joins = section.continuous && before != null &&
            before.section.setup.width == setup.width && before.section.setup.height == setup.height
        var page = if (joins) before!! else newPage()
        if (joins) firstOfSection = false
        var regionTop = if (joins) page.lowest else page.top
        var column = 0
        var y = regionTop
        var i = 0
        var columnStart = 0

        fun advance(toNewPage: Boolean) {
            column++
            if (toNewPage || column >= setup.columns) {
                page = newPage()
                regionTop = page.top
                column = 0
            }
            y = regionTop
            columnStart = i
            val band = bands[i]
            val x = left + column * (columnWidth + gap)
            for (again in band.repeat) {
                page.items.add(Placed(again, x, y))
                y += again.height
            }
        }

        while (i < bands.size) {
            if (pages.size >= MAX_PAGES) {
                cutShort = true
                return
            }
            val band = bands[i]
            val atTop = i == columnStart
            val emptyPage = page.items.isEmpty()
            if (band.newPage && !emptyPage) {
                band.newPage = false
                advance(true)
                continue
            }
            if (band.newColumn && !atTop) {
                band.newColumn = false
                advance(false)
                continue
            }
            val space = if (atTop) 0f else band.gap
            val noteHeight = if (band.notes.isEmpty()) 0f else {
                band.notes.sumOf { it.height.toDouble() }.toFloat() + if (page.notes.isEmpty()) SEPARATOR else 0f
            }
            // Something too tall for any page is placed anyway, at the head of one.
            val canMove = !atTop || column > 0 || regionTop > page.top
            if (canMove && y + space + band.height > page.bottom - page.noteHeight - noteHeight + 1f) {
                if (atTop) {
                    advance(false)
                    continue
                }
                var cut = i
                while (cut > columnStart && !bands[cut].canBreakBefore) cut--
                if (cut > columnStart && cut < i) {
                    repeat(i - cut) {
                        val removed = page.items.removeAt(page.items.size - 1)
                        for (note in removed.band.notes) page.notes.remove(note)
                    }
                    i = cut
                }
                advance(false)
                continue
            }
            y += space
            page.items.add(Placed(band, left + column * (columnWidth + gap), y))
            y += band.height
            page.notes.addAll(band.notes)
            page.lowest = max(page.lowest, y)
            i++
        }
    }
}
