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
        val pages = LinkedHashSet<Int>()
        for (part in typed.split(',', ';')) {
            if (part.isBlank()) continue
            val match = PART.matchEntire(part.trim()) ?: return null
            val first = match.groupValues[1].toInt()
            val last = match.groupValues[2].ifEmpty { match.groupValues[1] }.toInt()
            if (first !in 1..count || last !in 1..count) return null
            for (page in if (first <= last) first..last else first downTo last) pages.add(page - 1)
        }
        return if (pages.isEmpty()) null else pages.toIntArray()
    }
}
