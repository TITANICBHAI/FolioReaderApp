package com.tbtechs.folioreader.office.docx

import com.tbtechs.folioreader.office.XmlNode
import com.tbtechs.folioreader.office.bulletText

private const val LEVELS = 9

internal class ListLevel(
    val start: Int,
    val format: String,
    val text: String,
    val legal: Boolean,
    val paragraph: XmlNode?,
    val run: XmlNode?,
    /** What follows the number: "tab", "space" or "nothing". */
    val suffix: String,
)

/** The list definitions of the document (`numbering.xml`) and the running numbers. */
internal class Numbering(root: XmlNode?) {
    private class Instance(val abstractId: String, val levels: Map<Int, ListLevel>, val restarts: Map<Int, Int>)

    private val abstracts = HashMap<String, Map<Int, ListLevel>>()
    private val instances = HashMap<String, Instance>()

    /** Counters are kept per abstract list, as Word continues a list across the instances that share one. */
    private val counters = HashMap<String, IntArray>()
    private val started = HashSet<String>()

    init {
        for (node in root?.all("abstractNum").orEmpty()) {
            val id = node.attr("abstractNumId") ?: continue
            val levels = HashMap<Int, ListLevel>()
            for (level in node.all("lvl")) {
                val index = level.attr("ilvl")?.toIntOrNull() ?: continue
                if (index in 0 until LEVELS) levels[index] = levelOf(level)
            }
            abstracts[id] = levels
        }
        for (node in root?.all("num").orEmpty()) {
            val id = node.attr("numId") ?: continue
            val abstractId = node.value("abstractNumId") ?: continue
            val levels = HashMap<Int, ListLevel>(abstracts[abstractId].orEmpty())
            val restarts = HashMap<Int, Int>()
            for (override in node.all("lvlOverride")) {
                val index = override.attr("ilvl")?.toIntOrNull() ?: continue
                if (index !in 0 until LEVELS) continue
                override.child("lvl")?.let { levels[index] = levelOf(it) }
                override.value("startOverride")?.toIntOrNull()?.let { restarts[index] = it }
            }
            instances[id] = Instance(abstractId, levels, restarts)
        }
    }

    private fun levelOf(node: XmlNode): ListLevel = ListLevel(
        start = node.value("start")?.toIntOrNull() ?: 1,
        format = node.value("numFmt") ?: "decimal",
        text = node.value("lvlText") ?: "",
        legal = node.on("isLgl") == true,
        paragraph = node.child("pPr"),
        run = node.child("rPr"),
        suffix = node.value("suff") ?: "tab",
    )

    fun level(numberingId: String?, level: Int): ListLevel? = instances[numberingId]?.levels?.get(level)

    /** Moves the list on by one item at [level] and returns the text that goes in front of it. */
    fun next(numberingId: String, level: Int, font: String?): String? {
        val instance = instances[numberingId] ?: return null
        val definition = instance.levels[level] ?: return null
        val values = counters.getOrPut(instance.abstractId) { IntArray(LEVELS) { Int.MIN_VALUE } }
        // A start override takes effect the first time this instance is used.
        for ((index, start) in instance.restarts) {
            if (started.add("$numberingId/$index")) values[index] = start - 1
        }
        for (i in 0..level) {
            val parent = instance.levels[i]
            if (values[i] == Int.MIN_VALUE) values[i] = (parent?.start ?: 1) - (if (i == level) 1 else 0)
        }
        values[level]++
        for (i in level + 1 until LEVELS) values[i] = Int.MIN_VALUE

        if (definition.format == "bullet") return bulletText(definition.text.take(1), font)
        if (definition.format == "none" && '%' !in definition.text) return definition.text
        val out = StringBuilder()
        var i = 0
        val text = definition.text
        while (i < text.length) {
            val c = text[i]
            val ref = if (c == '%' && i + 1 < text.length) text[i + 1] - '1' else -1
            if (ref in 0 until LEVELS) {
                val other = instance.levels[ref]
                val value = if (values[ref] == Int.MIN_VALUE) other?.start ?: 1 else values[ref]
                val format = if (definition.legal && ref != level) "decimal" else other?.format ?: "decimal"
                out.append(number(value, format))
                i += 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    companion object {
        fun number(value: Int, format: String): String = when (format) {
            "lowerLetter" -> letters(value)
            "upperLetter" -> letters(value).uppercase()
            "lowerRoman" -> roman(value).lowercase()
            "upperRoman" -> roman(value)
            "decimalZero" -> if (value in 0..9) "0$value" else value.toString()
            "ordinal" -> value.toString() + ordinalEnding(value)
            "none", "bullet" -> ""
            else -> value.toString()
        }

        /** a, b, ... z, aa, bb, ... as Word counts. */
        private fun letters(value: Int): String {
            if (value < 1 || value > 780) return value.toString()
            val letter = 'a' + (value - 1) % 26
            return letter.toString().repeat((value - 1) / 26 + 1)
        }

        private fun roman(value: Int): String {
            if (value < 1 || value > 3999) return value.toString()
            val values = intArrayOf(1000, 900, 500, 400, 100, 90, 50, 40, 10, 9, 5, 4, 1)
            val names = arrayOf("M", "CM", "D", "CD", "C", "XC", "L", "XL", "X", "IX", "V", "IV", "I")
            var rest = value
            val out = StringBuilder()
            for (i in values.indices) {
                while (rest >= values[i]) {
                    out.append(names[i])
                    rest -= values[i]
                }
            }
            return out.toString()
        }

        private fun ordinalEnding(value: Int): String = when {
            value % 100 in 11..13 -> "th"
            value % 10 == 1 -> "st"
            value % 10 == 2 -> "nd"
            value % 10 == 3 -> "rd"
            else -> "th"
        }
    }
}
