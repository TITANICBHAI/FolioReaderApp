package com.tbtechs.folioreader.tools

/** Reads the pages a person typed, such as "1-3, 8". */
object PageRanges {
    private val PART = Regex("(\\d{1,7})(?:\\s*[-–]\\s*(\\d{1,7}))?")

    /**
     * The pages named by [typed] as indices from 0, in the order given and each only once; every page
     * when nothing is typed. Null when the text can't be read or names a page outside 1..[count].
     */
    fun parse(typed: String, count: Int): IntArray? {
        if (typed.isBlank()) return IntArray(count) { it }
        val groups = groups(typed, count) ?: return null
        val pages = LinkedHashSet<Int>()
        groups.forEach { group -> group.forEach { pages.add(it) } }
        return pages.toIntArray()
    }

    /**
     * Each part of [typed] by itself, as indices from 0: "1-3, 8" is two groups. Null when nothing is
     * typed, the text can't be read, or it names a page outside 1..[count].
     */
    fun groups(typed: String, count: Int): List<IntArray>? {
        val groups = ArrayList<IntArray>()
        for (part in typed.split(',', ';')) {
            if (part.isBlank()) continue
            val match = PART.matchEntire(part.trim()) ?: return null
            val first = match.groupValues[1].toInt()
            val last = match.groupValues[2].ifEmpty { match.groupValues[1] }.toInt()
            if (first !in 1..count || last !in 1..count) return null
            val pages = if (first <= last) first..last else first downTo last
            groups.add(pages.map { it - 1 }.toIntArray())
        }
        return groups.ifEmpty { null }
    }

    /** The pages of [count] cut into runs of [every]; the last may be shorter. */
    fun runs(count: Int, every: Int): List<IntArray> =
        (0 until count).chunked(every.coerceAtLeast(1)).map { it.toIntArray() }
}
