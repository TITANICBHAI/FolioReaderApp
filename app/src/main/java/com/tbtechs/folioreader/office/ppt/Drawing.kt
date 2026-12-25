package com.tbtechs.folioreader.office.ppt

/** The properties of a shape: numbers by property id, some with a block of data of their own. */
internal class Properties private constructor(
    private val values: Map<Int, Int>,
    private val blocks: Map<Int, ByteArray>,
) {
    fun get(id: Int): Int? = values[id]

    fun get(id: Int, fallback: Int): Int = values[id] ?: fallback

    fun block(id: Int): ByteArray? = blocks[id]

    /** A yes/no property packed with its neighbours: [bit] of [id], or null when the shape doesn't say. */
    fun flag(id: Int, bit: Int): Boolean? {
        val value = values[id] ?: return null
        if (value and (bit shl 16) == 0) return null
        return value and bit != 0
    }

    /** These properties where the shape has them, [base]'s where it doesn't. */
    fun over(base: Properties): Properties {
        val merged = HashMap(base.values)
        for ((id, value) in values) {
            val below = merged[id]
            // Packed yes/no properties are merged bit by bit.
            merged[id] = if (id and 0x3F == 0x3F && below != null) {
                val named = value ushr 16
                (below and (named shl 16 or named).inv()) or value
            } else {
                value
            }
        }
        return Properties(merged, base.blocks + blocks)
    }

    companion object {
        val NONE = Properties(emptyMap(), emptyMap())

        /** Reads the property records among the children of a shape. */
        fun of(shape: Record): Properties {
            val values = HashMap<Int, Int>()
            val blocks = HashMap<Int, ByteArray>()
            for (record in shape.children) {
                if (record.type != Type.PROPERTIES && record.type != Type.SECONDARY_PROPERTIES &&
                    record.type != Type.TERTIARY_PROPERTIES
                ) {
                    continue
                }
                val count = minOf(record.instance, record.length / 6)
                var extra = count * 6
                for (i in 0 until count) {
                    val head = record.u16(i * 6)
                    val id = head and 0x3FFF
                    val value = record.u32(i * 6 + 2)
                    values[id] = value
                    if (head and 0x8000 != 0 && value > 0) {
                        // Arrays sometimes leave their own 6 byte header out of the stated size.
                        var size = value
                        if (extra + 6 <= record.length) {
                            val elements = record.u16(extra)
                            val width = record.u16(extra + 4).let { if (it == 0xFFF0) 4 else it }
                            if (elements * width == size && id in ARRAYS) size += 6
                        }
                        if (size < 0 || extra + size > record.length) break
                        blocks[id] = record.data.copyOfRange(record.start + extra, record.start + extra + size)
                        extra += size
                    }
                }
            }
            return Properties(values, blocks)
        }

        private val ARRAYS = setOf(0x145, 0x146, 0x151, 0x197, 0x1CF)
    }
}

/** One shape as the drawing stores it, before it is placed and styled. */
internal class RawShape(
    val kind: Int,
    val id: Int,
    val flags: Int,
    val properties: Properties,
    /** Left, top, right, bottom in the coordinates of what holds the shape, or null. */
    val anchor: IntArray?,
    /** The coordinates a group gives its own members. */
    val groupBounds: IntArray?,
    val textbox: Record?,
    val clientData: Record?,
    val members: List<RawShape>,
) {
    val isGroup get() = flags and 0x1 != 0
    val flipH get() = flags and 0x40 != 0
    val flipV get() = flags and 0x80 != 0
    val deleted get() = flags and 0x8 != 0

    /** Where the shape stands in for something of the master's: title, body, footer... 0 when it doesn't. */
    val placement: Int get() = clientData?.child(Type.PLACEHOLDER)?.u8(4) ?: 0
}

/** The drawing of one slide or master. */
internal class Drawing(val shapes: List<RawShape>, val background: RawShape?) {
    companion object {
        private const val MOST_DEPTH = 32

        val EMPTY = Drawing(emptyList(), null)

        fun of(container: Record): Drawing {
            val drawing = container.child(Type.DRAWING)?.child(Type.DG_CONTAINER) ?: return EMPTY
            // The outermost group is the slide itself; its first member only describes it.
            val root = drawing.child(Type.GROUP)?.let { group(it, 0) }
            val background = drawing.all(Type.SHAPE).map { shape(it, emptyList()) }.firstOrNull { it.flags and 0x400 != 0 }
            return Drawing(root?.members.orEmpty(), background)
        }

        private fun group(record: Record, depth: Int): RawShape? {
            val children = record.children
            val first = children.firstOrNull() ?: return null
            if (first.type != Type.SHAPE || depth > MOST_DEPTH) return null
            val members = ArrayList<RawShape>()
            for (i in 1 until children.size) {
                val child = children[i]
                if (child.type == Type.SHAPE) {
                    members.add(shape(child, emptyList()))
                } else if (child.type == Type.GROUP) {
                    group(child, depth + 1)?.let(members::add)
                }
            }
            return shape(first, members)
        }

        private fun shape(record: Record, members: List<RawShape>): RawShape {
            val atom = record.child(Type.SHAPE_ATOM)
            val client = record.child(Type.CLIENT_ANCHOR)
            val inner = record.child(Type.CHILD_ANCHOR)
            val anchor = when {
                inner != null && inner.length >= 16 -> IntArray(4) { inner.u32(it * 4) }
                client != null && client.length == 8 ->
                    // Stored as top, left, right, bottom.
                    intArrayOf(client.s16(2), client.s16(0), client.s16(4), client.s16(6))
                client != null && client.length >= 16 ->
                    intArrayOf(client.u32(4), client.u32(0), client.u32(8), client.u32(12))
                else -> null
            }
            val bounds = record.child(Type.GROUP_BOUNDS)?.takeIf { it.length >= 16 }
            return RawShape(
                atom?.instance ?: 0,
                atom?.u32(0) ?: 0,
                atom?.u32(4) ?: 0,
                Properties.of(record),
                anchor,
                bounds?.let { b -> IntArray(4) { b.u32(it * 4) } },
                record.child(Type.TEXTBOX),
                record.child(Type.CLIENT_DATA),
                members,
            )
        }
    }
}
