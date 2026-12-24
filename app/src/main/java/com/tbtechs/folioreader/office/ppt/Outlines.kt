package com.tbtechs.folioreader.office.ppt

import com.tbtechs.folioreader.office.FillMode
import com.tbtechs.folioreader.office.GeoCmd
import com.tbtechs.folioreader.office.GeoDef
import com.tbtechs.folioreader.office.GeoSpec
import com.tbtechs.folioreader.office.PathDef

/** The outlines of shapes: the old format's numbered kinds as the preset names of the new one. */
internal object Outlines {
    private val PRESETS: Map<Int, String> = mapOf(
        1 to "rect", 2 to "roundRect", 3 to "ellipse", 4 to "diamond", 5 to "triangle", 6 to "rtTriangle",
        7 to "parallelogram", 8 to "trapezoid", 9 to "hexagon", 10 to "octagon", 11 to "plus", 12 to "star5",
        13 to "rightArrow", 15 to "homePlate", 16 to "cube", 19 to "arc", 20 to "line", 21 to "plaque",
        22 to "can", 23 to "donut", 32 to "straightConnector1", 33 to "bentConnector2", 34 to "bentConnector3",
        35 to "bentConnector4", 36 to "bentConnector5", 37 to "curvedConnector2", 38 to "curvedConnector3",
        39 to "curvedConnector4", 40 to "curvedConnector5", 41 to "callout1", 42 to "callout2", 43 to "callout3",
        44 to "accentCallout1", 45 to "accentCallout2", 46 to "accentCallout3", 47 to "borderCallout1",
        48 to "borderCallout2", 49 to "borderCallout3", 50 to "accentBorderCallout1", 51 to "accentBorderCallout2",
        52 to "accentBorderCallout3", 53 to "ribbon", 54 to "ribbon2", 55 to "chevron", 56 to "pentagon",
        57 to "noSmoking", 58 to "star8", 59 to "star16", 60 to "star32", 61 to "wedgeRectCallout",
        62 to "wedgeRoundRectCallout", 63 to "wedgeEllipseCallout", 64 to "wave", 65 to "foldedCorner",
        66 to "leftArrow", 67 to "downArrow", 68 to "upArrow", 69 to "leftRightArrow", 70 to "upDownArrow",
        71 to "irregularSeal1", 72 to "irregularSeal2", 73 to "lightningBolt", 74 to "heart", 76 to "quadArrow",
        77 to "leftArrowCallout", 78 to "rightArrowCallout", 79 to "upArrowCallout", 80 to "downArrowCallout",
        81 to "leftRightArrowCallout", 82 to "upDownArrowCallout", 83 to "quadArrowCallout", 84 to "bevel",
        85 to "leftBracket", 86 to "rightBracket", 87 to "leftBrace", 88 to "rightBrace", 89 to "leftUpArrow",
        90 to "bentUpArrow", 91 to "bentArrow", 92 to "star24", 93 to "stripedRightArrow",
        94 to "notchedRightArrow", 95 to "blockArc", 96 to "smileyFace", 97 to "verticalScroll",
        98 to "horizontalScroll", 99 to "circularArrow", 101 to "uturnArrow", 102 to "curvedRightArrow",
        103 to "curvedLeftArrow", 104 to "curvedUpArrow", 105 to "curvedDownArrow", 106 to "cloudCallout",
        107 to "ellipseRibbon", 108 to "ellipseRibbon2", 109 to "flowChartProcess", 110 to "flowChartDecision",
        111 to "flowChartInputOutput", 112 to "flowChartPredefinedProcess", 113 to "flowChartInternalStorage",
        114 to "flowChartDocument", 115 to "flowChartMultidocument", 116 to "flowChartTerminator",
        117 to "flowChartPreparation", 118 to "flowChartManualInput", 119 to "flowChartManualOperation",
        120 to "flowChartConnector", 121 to "flowChartPunchedCard", 122 to "flowChartPunchedTape",
        123 to "flowChartSummingJunction", 124 to "flowChartOr", 125 to "flowChartCollate", 126 to "flowChartSort",
        127 to "flowChartExtract", 128 to "flowChartMerge", 129 to "flowChartOfflineStorage",
        130 to "flowChartOnlineStorage", 131 to "flowChartMagneticTape", 132 to "flowChartMagneticDisk",
        133 to "flowChartMagneticDrum", 134 to "flowChartDisplay", 135 to "flowChartDelay",
        176 to "flowChartAlternateProcess", 177 to "flowChartOffpageConnector", 182 to "leftRightUpArrow",
        183 to "sun", 184 to "moon", 185 to "bracketPair", 186 to "bracePair", 187 to "star4", 188 to "doubleWave",
        189 to "actionButtonBlank", 190 to "actionButtonHome", 191 to "actionButtonHelp",
        192 to "actionButtonInformation", 193 to "actionButtonForwardNext", 194 to "actionButtonBackPrevious",
        195 to "actionButtonEnd", 196 to "actionButtonBeginning", 197 to "actionButtonReturn",
        198 to "actionButtonDocument", 199 to "actionButtonSound", 200 to "actionButtonMovie",
    )

    /** The space shape coordinates and adjust values are in unless the shape says otherwise. */
    private const val UNIT = 21600

    fun of(shape: RawShape): GeoSpec {
        freeform(shape.properties)?.let { return GeoSpec(null, it, emptyMap()) }
        val preset = PRESETS[shape.kind] ?: return GeoSpec.RECT
        val adjust = shape.properties.get(0x147)
        // Only the adjust values that mean the same in both formats are carried over.
        val adjusts = if (adjust != null && (preset == "roundRect" || preset == "triangle") && adjust in 0..UNIT) {
            mapOf("adj" to "val ${adjust.toLong() * 100_000 / UNIT}")
        } else {
            emptyMap()
        }
        return GeoSpec(preset, null, adjusts)
    }

    /** An outline given point by point, or null when the shape has none. */
    private fun freeform(properties: Properties): GeoDef? {
        val vertices = properties.block(0x145) ?: return null
        val points = points(vertices) ?: return null
        if (points.size < 2) return null
        val left = properties.get(0x140, 0)
        val top = properties.get(0x141, 0)
        val width = properties.get(0x142, UNIT) - left
        val height = properties.get(0x143, UNIT) - top
        if (width < 0 || height < 0) return null
        for (i in points.indices) points[i] = points[i].first - left to points[i].second - top

        val commands = ArrayList<GeoCmd>()
        var next = 0
        fun take(op: Char, count: Int): Boolean {
            if (next + count > points.size) return false
            val args = ArrayList<String>(count * 2)
            repeat(count) {
                args.add(points[next].first.toString())
                args.add(points[next].second.toString())
                next++
            }
            commands.add(GeoCmd(op, args))
            return true
        }

        val segments = properties.block(0x146)
        if (segments != null && segments.size >= 6) {
            val count = minOf(u16(segments, 0), (segments.size - 6) / 2)
            for (i in 0 until count) {
                val segment = u16(segments, 6 + i * 2)
                val kind = segment ushr 13
                val times = (segment and 0x1FFF).coerceAtLeast(1)
                when (kind) {
                    0 -> repeat(times) { take('L', 1) }
                    1 -> repeat(times) { take('C', 3) }
                    2 -> take('M', 1)
                    3 -> commands.add(GeoCmd('Z', emptyList()))
                    // Escapes change how a path is painted and use up points of their own.
                    5 -> if (segment ushr 8 and 0x1F in 1..8) next += segment and 0xFF
                }
            }
        } else {
            val how = properties.get(0x144, 1)
            take('M', 1)
            if (how >= 2 && how <= 3) {
                while (take('C', 3)) Unit
            } else {
                while (take('L', 1)) Unit
            }
            if (how == 1 || how == 3) commands.add(GeoCmd('Z', emptyList()))
        }
        if (commands.isEmpty() || commands[0].op != 'M') return null
        val path = PathDef(width.toDouble(), height.toDouble(), FillMode.NORMAL, true, commands)
        return GeoDef(emptyList(), emptyList(), null, listOf(path))
    }

    private fun points(array: ByteArray): MutableList<Pair<Int, Int>>? {
        if (array.size < 6) return null
        val stated = u16(array, 4)
        val size = if (stated == 0xFFF0) 4 else stated
        if (size != 4 && size != 8) return null
        val count = minOf(u16(array, 0), (array.size - 6) / size, MOST_POINTS)
        val result = ArrayList<Pair<Int, Int>>(count)
        for (i in 0 until count) {
            val at = 6 + i * size
            val x = if (size == 4) u16(array, at).toShort().toInt() else u32(array, at)
            val y = if (size == 4) u16(array, at + 2).toShort().toInt() else u32(array, at + 4)
            // A coordinate with the top bit set names a formula, which is not worked out here.
            if (size == 8 && (x ushr 16 == 0x8000 || y ushr 16 == 0x8000)) return null
            result.add(x to y)
        }
        return result
    }

    private fun u16(data: ByteArray, at: Int) = (data[at].toInt() and 0xFF) or (data[at + 1].toInt() and 0xFF shl 8)

    private fun u32(data: ByteArray, at: Int) = u16(data, at) or (u16(data, at + 2) shl 16)

    private const val MOST_POINTS = 20_000
}
