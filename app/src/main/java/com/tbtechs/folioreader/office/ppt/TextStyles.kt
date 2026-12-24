package com.tbtechs.folioreader.office.ppt

/*
 * Text formatting as the binary format stores it: runs of paragraph and character attributes, each
 * only naming what differs from the master's style for that kind of text and indent level.
 */

/** Paragraph attributes; null means "as inherited". Distances are in master units (576 to the inch). */
internal data class ParaProps(
    val hasBullet: Boolean? = null,
    val ownBulletFont: Boolean? = null,
    val ownBulletColor: Boolean? = null,
    val ownBulletSize: Boolean? = null,
    val bulletChar: Int? = null,
    val bulletFont: Int? = null,
    val bulletSize: Int? = null,
    val bulletColor: Int? = null,
    val align: Int? = null,
    val lineSpacing: Int? = null,
    val spaceBefore: Int? = null,
    val spaceAfter: Int? = null,
    val leftMargin: Int? = null,
    val indent: Int? = null,
    val tabSize: Int? = null,
    val rtl: Boolean? = null,
) {
    fun over(base: ParaProps) = ParaProps(
        hasBullet ?: base.hasBullet,
        ownBulletFont ?: base.ownBulletFont,
        ownBulletColor ?: base.ownBulletColor,
        ownBulletSize ?: base.ownBulletSize,
        bulletChar ?: base.bulletChar,
        bulletFont ?: base.bulletFont,
        bulletSize ?: base.bulletSize,
        bulletColor ?: base.bulletColor,
        align ?: base.align,
        lineSpacing ?: base.lineSpacing,
        spaceBefore ?: base.spaceBefore,
        spaceAfter ?: base.spaceAfter,
        leftMargin ?: base.leftMargin,
        indent ?: base.indent,
        tabSize ?: base.tabSize,
        rtl ?: base.rtl,
    )
}

/** Character attributes; null means "as inherited". */
internal data class CharProps(
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Boolean? = null,
    val font: Int? = null,
    val size: Int? = null,
    val color: Int? = null,
    /** How far the text is raised, as a percentage of its size. */
    val position: Int? = null,
) {
    fun over(base: CharProps) = CharProps(
        bold ?: base.bold,
        italic ?: base.italic,
        underline ?: base.underline,
        font ?: base.font,
        size ?: base.size,
        color ?: base.color,
        position ?: base.position,
    )
}

internal class LevelStyle(val para: ParaProps = ParaProps(), val chars: CharProps = CharProps()) {
    fun over(base: LevelStyle) = LevelStyle(para.over(base.para), chars.over(base.chars))
}

internal const val LEVELS = 5

/** A run of [count] characters with the same attributes. */
internal class ParaRun(val count: Int, val level: Int, val props: ParaProps)

internal class CharRun(val count: Int, val props: CharProps)

/** Reads fields one after another out of a record's body. */
internal class Cursor(private val record: Record, var at: Int = 0) {
    val done get() = at >= record.length

    fun u16(): Int = record.u16(at).also { at += 2 }

    fun s16(): Int = record.s16(at).also { at += 2 }

    fun u32(): Int = record.u32(at).also { at += 4 }

    fun skip(count: Int) {
        at += count.coerceAtLeast(0)
    }
}

internal object TextStyles {
    fun paragraph(c: Cursor): ParaProps {
        val mask = c.u32()
        fun has(bit: Int) = mask and bit != 0
        val flags = if (mask and 0xF != 0) c.u16() else 0
        fun flag(bit: Int): Boolean? = if (has(bit)) flags and bit != 0 else null
        val bulletChar = if (has(0x80)) c.u16() else null
        val bulletFont = if (has(0x10)) c.u16() else null
        val bulletSize = if (has(0x40)) c.s16() else null
        val bulletColor = if (has(0x20)) c.u32() else null
        val align = if (has(0x800)) c.u16() else null
        val lineSpacing = if (has(0x1000)) c.s16() else null
        val spaceBefore = if (has(0x2000)) c.s16() else null
        val spaceAfter = if (has(0x4000)) c.s16() else null
        val leftMargin = if (has(0x100)) c.s16() else null
        val indent = if (has(0x400)) c.s16() else null
        val tabSize = if (has(0x8000)) c.s16() else null
        if (has(0x100000)) {
            val tabs = c.u16()
            c.skip(tabs * 4)
        }
        if (has(0x10000)) c.u16()
        if (mask and 0xE0000 != 0) c.u16()
        val direction = if (has(0x200000)) c.u16() else null
        return ParaProps(
            flag(0x1), flag(0x2), flag(0x4), flag(0x8), bulletChar, bulletFont, bulletSize, bulletColor,
            align, lineSpacing, spaceBefore, spaceAfter, leftMargin, indent, tabSize, direction?.let { it == 1 },
        )
    }

    fun character(c: Cursor): CharProps {
        val mask = c.u32()
        fun has(bit: Int) = mask and bit != 0
        val style = if (mask and 0xFFFF != 0) c.u16() else 0
        fun flag(bit: Int): Boolean? = if (has(bit)) style and bit != 0 else null
        val font = if (has(0x10000)) c.u16() else null
        if (has(0x200000)) c.u16()
        if (has(0x400000)) c.u16()
        if (has(0x800000)) c.u16()
        val size = if (has(0x20000)) c.u16() else null
        val color = if (has(0x40000)) c.u32() else null
        val position = if (has(0x80000)) c.s16() else null
        return CharProps(flag(0x1), flag(0x2), flag(0x4), font, size, color, position)
    }

    /** The paragraph and character runs that format a text of [length] characters. */
    fun runs(record: Record, length: Int): Pair<List<ParaRun>, List<CharRun>> {
        val c = Cursor(record)
        val paragraphs = ArrayList<ParaRun>()
        var covered = 0
        // One more than the text: the end of the last paragraph counts as a character.
        while (covered <= length && !c.done) {
            val count = c.u32()
            if (count <= 0) break
            val level = c.u16()
            paragraphs.add(ParaRun(count, level.coerceIn(0, LEVELS - 1), paragraph(c)))
            covered += count
        }
        val characters = ArrayList<CharRun>()
        covered = 0
        while (covered <= length && !c.done) {
            val count = c.u32()
            if (count <= 0) break
            characters.add(CharRun(count, character(c)))
            covered += count
        }
        return paragraphs to characters
    }

    /** A master's style for one kind of text: what each indent level looks like, starting from [base]. */
    fun master(record: Record, base: Array<LevelStyle>): Array<LevelStyle> {
        val c = Cursor(record)
        val result = base.copyOf()
        val count = c.u16().coerceIn(0, LEVELS)
        var above: LevelStyle? = null
        for (i in 0 until count) {
            if (c.done) break
            val level = if (record.instance >= 5) c.u16().coerceIn(0, LEVELS - 1) else i
            val own = LevelStyle(paragraph(c), character(c))
            // A level builds on the one above it, over what was there for this level before.
            val built = own.over(above?.over(base[level]) ?: base[level])
            result[level] = built
            above = built
        }
        for (level in count until LEVELS) above?.let { result[level] = base[level].over(it) }
        return result
    }

    /** The margins and indents a text box sets for itself, per level. */
    fun ruler(record: Record): Array<ParaProps> {
        val c = Cursor(record)
        val mask = c.u32()
        if (mask and 0x2 != 0) c.u16()
        val tabSize = if (mask and 0x1 != 0) c.s16() else null
        if (mask and 0x4 != 0) {
            val tabs = c.u16()
            c.skip(tabs * 4)
        }
        return Array(LEVELS) { level ->
            val left = if (mask and (0x8 shl level) != 0) c.s16() else null
            val indent = if (mask and (0x100 shl level) != 0) c.s16() else null
            ParaProps(leftMargin = left, indent = indent, tabSize = tabSize)
        }
    }
}
