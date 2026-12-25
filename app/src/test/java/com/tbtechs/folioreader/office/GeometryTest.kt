package com.tbtechs.folioreader.office

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeometryTest {
    private val presets = TestFiles.presets()

    // 1000 by 500 layout units: a layout unit is 1270 EMU.
    private val width = 1270000.0
    private val height = 635000.0

    private fun build(name: String, overrides: Map<String, String>? = null, w: Double = width, h: Double = height): GeoResult {
        val def = presets.get(name) ?: error("No preset named $name")
        return Geometry.build(def, w, h, overrides)
    }

    private fun custom(pathXml: String, rect: String = """<a:rect l="l" t="t" r="r" b="b"/>"""): GeoDef =
        GeoDef.fromXml(
            Xml.parse("""<a:custGeom xmlns:a="${TestFiles.NS_A}"><a:avLst/><a:gdLst/>$rect<a:pathLst>$pathXml</a:pathLst></a:custGeom>"""),
        )

    /** Every coordinate of every path, as (x, y) pairs. */
    private fun points(result: GeoResult): List<Pair<Float, Float>> {
        val list = ArrayList<Pair<Float, Float>>()
        for (path in result.paths) {
            var i = 0
            while (i < path.points.size) {
                list.add(path.points[i] to path.points[i + 1])
                i += 2
            }
        }
        return list
    }

    /** How many coordinates the operations of a path need. */
    private fun pointsExpectedBy(ops: ByteArray): Int {
        var count = 0
        for (op in ops) {
            count += when (op) {
                GeoPath.MOVE, GeoPath.LINE -> 2
                GeoPath.CUBIC -> 6
                GeoPath.QUAD -> 4
                else -> 0
            }
        }
        return count
    }

    @Test
    fun theBundledLibraryHasTheCommonShapes() {
        val names = listOf(
            "rect", "roundRect", "ellipse", "triangle", "rtTriangle", "diamond", "parallelogram", "trapezoid", "pentagon",
            "hexagon", "octagon", "star5", "rightArrow", "leftArrow", "upArrow", "downArrow", "wedgeRectCallout", "cloud",
            "heart", "line", "plus", "flowChartProcess", "flowChartDecision", "can", "cube", "chevron", "homePlate",
            "mathPlus", "straightConnector1", "bentConnector3", "curvedConnector3", "donut", "frame", "smileyFace", "sun",
        )
        for (name in names) assertNotNull("preset $name", presets.get(name))
        assertNull(presets.get("notAShape"))
        assertNull(presets.get(""))
        assertTrue(TestFiles.presetsText.lines().count { it.startsWith("@") } >= 180)
    }

    @Test
    fun aRectangleIsTheWholeBox() {
        val result = build("rect")
        assertEquals(1, result.paths.size)
        val pts = points(result)
        assertEquals(setOf(0f to 0f, 1000f to 0f, 1000f to 500f, 0f to 500f), pts.toSet())
        assertEquals(0f, result.textLeft, 1e-3f)
        assertEquals(0f, result.textTop, 1e-3f)
        assertEquals(1000f, result.textRight, 1e-3f)
        assertEquals(500f, result.textBottom, 1e-3f)
        val ops = result.paths[0].ops
        assertEquals(GeoPath.MOVE, ops.first())
        assertEquals(GeoPath.CLOSE, ops.last())
    }

    @Test
    fun aRoundedRectangleUsesItsAdjustValueForTheCorners() {
        // The default corner radius is 16.667% of the shorter side; text starts 29.289% of that in.
        val normal = build("roundRect")
        assertEquals(500f * 0.16667f * 0.29289f, normal.textLeft, 0.05f)
        assertEquals(1000f - 500f * 0.16667f * 0.29289f, normal.textRight, 0.05f)
        assertEquals(normal.textLeft, normal.textTop, 1e-3f)
        val round = build("roundRect", mapOf("adj" to "val 50000"))
        assertEquals(250f * 0.29289f, round.textLeft, 0.05f)
        val square = build("roundRect", mapOf("adj" to "val 0"))
        assertEquals(0f, square.textLeft, 1e-3f)
        // Values beyond the legal range are pinned to it.
        val pinned = build("roundRect", mapOf("adj" to "val 900000"))
        assertEquals(round.textLeft, pinned.textLeft, 1e-3f)
    }

    @Test
    fun anEllipseKeepsTextInsideItsInscribedRectangle() {
        val result = build("ellipse")
        val inset = 0.5f - 0.70711f / 2f
        assertEquals(1000f * inset, result.textLeft, 0.05f)
        assertEquals(1000f * (1f - inset), result.textRight, 0.05f)
        assertEquals(500f * inset, result.textTop, 0.05f)
        assertEquals(500f * (1f - inset), result.textBottom, 0.05f)
        // Four quarter arcs, each one curve.
        val ops = result.paths[0].ops
        assertEquals(4, ops.count { it == GeoPath.CUBIC })
        val pts = points(result)
        assertEquals(0f, pts.minOf { it.first }, 0.01f)
        assertEquals(1000f, pts.maxOf { it.first }, 0.01f)
    }

    @Test
    fun everyPresetBuildsSensibleGeometryWithItsDefaults() {
        var count = 0
        for (line in TestFiles.presetsText.lines()) {
            if (!line.startsWith("@")) continue
            val name = line.substring(1)
            val result = build(name)
            count++
            assertTrue("$name has no path", result.paths.isNotEmpty())
            for (path in result.paths) {
                assertEquals("$name: points do not match operations", pointsExpectedBy(path.ops), path.points.size)
                assertTrue("$name: a path with no operations", path.ops.isNotEmpty())
            }
            for ((x, y) in points(result)) {
                assertTrue("$name: x=$x", x.isFinite() && x > -width && x < 2 * width)
                assertTrue("$name: y=$y", y.isFinite() && y > -height && y < 2 * height)
            }
            assertTrue("$name: text rectangle", result.textRight >= result.textLeft && result.textBottom >= result.textTop)
        }
        assertTrue("only $count presets", count >= 180)
    }

    @Test
    fun absurdAdjustValuesNeverProduceBrokenCoordinates() {
        val values = listOf("val -2147483648", "val -100000", "val 0", "val 1", "val 50000", "val 2147483647", "val 1e30", "val 1e999", "val NaN")
        for (line in TestFiles.presetsText.lines()) {
            if (!line.startsWith("@")) continue
            val name = line.substring(1)
            val def = presets.get(name)!!
            for (value in values) {
                val overrides = def.adjusts.associate { it.first to value }
                val result = Geometry.build(def, width, height, overrides)
                for ((x, y) in points(result)) {
                    assertTrue("$name with $value: ($x, $y)", x.isFinite() && y.isFinite() && x in -2.0e6f..2.0e6f && y in -2.0e6f..2.0e6f)
                }
                assertTrue("$name with $value: text", result.textLeft.isFinite() && result.textRight.isFinite() && result.textTop.isFinite() && result.textBottom.isFinite())
            }
        }
    }

    @Test
    fun emptyAndHugeBoxesStayFinite() {
        for ((w, h) in listOf(0.0 to 0.0, 1.0 to 1.0, 0.0 to 635000.0, 6.0e8 to 6.0e8)) {
            for (name in listOf("rect", "roundRect", "ellipse", "rightArrow", "star5", "cloud", "wedgeRectCallout")) {
                val result = build(name, null, w, h)
                for ((x, y) in points(result)) assertTrue("$name $w x $h: ($x, $y)", x.isFinite() && y.isFinite())
            }
        }
    }

    @Test
    fun customOutlinesAreScaledFromTheirOwnCoordinateSpace() {
        val def = custom(
            """<a:path w="100" h="100"><a:moveTo><a:pt x="0" y="100"/></a:moveTo><a:lnTo><a:pt x="50" y="0"/></a:lnTo>""" +
                """<a:lnTo><a:pt x="100" y="100"/></a:lnTo><a:close/></a:path>""",
        )
        val result = Geometry.build(def, width, height)
        val path = result.paths.single()
        assertEquals(listOf(GeoPath.MOVE, GeoPath.LINE, GeoPath.LINE, GeoPath.CLOSE), path.ops.toList())
        assertEquals(listOf(0f to 500f, 500f to 0f, 1000f to 500f), points(result))
        assertTrue(path.stroke)
    }

    @Test
    fun customPathsCanTurnOffFillAndStroke() {
        val def = custom("""<a:path fill="none" stroke="0"><a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:lnTo><a:pt x="10" y="10"/></a:lnTo></a:path>""")
        val path = Geometry.build(def, width, height).paths.single()
        assertEquals(FillMode.NONE, path.fill)
        assertEquals(false, path.stroke)
    }

    @Test
    fun aFullCircleArcIsFourCurvesThatCloseUp() {
        val def = custom(
            """<a:path w="100" h="100"><a:moveTo><a:pt x="100" y="50"/></a:moveTo>""" +
                """<a:arcTo wR="50" hR="50" stAng="0" swAng="21600000"/></a:path>""",
        )
        val path = Geometry.build(def, 1000 * 1270.0, 1000 * 1270.0).paths.single()
        assertEquals(listOf(GeoPath.MOVE) + List(4) { GeoPath.CUBIC }, path.ops.toList())
        val n = path.points.size
        assertEquals(2 + 4 * 6, n)
        assertEquals(path.points[0], path.points[n - 2], 0.01f)
        assertEquals(path.points[1], path.points[n - 1], 0.01f)
        // The curve stays on the circle: each quarter ends 500 units from the centre.
        for (k in 0 until 4) {
            val x = path.points[2 + k * 6 + 4]
            val y = path.points[2 + k * 6 + 5]
            val r = Math.hypot((x - 500f).toDouble(), (y - 500f).toDouble())
            assertEquals(500.0, r, 0.5)
        }
    }

    @Test
    fun arcsWithAbsurdAnglesAreCutToOneTurn() {
        for (sweep in listOf("2147483647", "-2147483647", "1e999", "NaN")) {
            val def = custom(
                """<a:path w="100" h="100"><a:moveTo><a:pt x="100" y="50"/></a:moveTo>""" +
                    """<a:arcTo wR="50" hR="50" stAng="0" swAng="$sweep"/></a:path>""",
            )
            val path = Geometry.build(def, width, height).paths.single()
            assertTrue("sweep $sweep gave ${path.ops.size} operations", path.ops.size <= 5)
            for (p in path.points) assertTrue(p.isFinite())
        }
    }

    @Test
    fun anEllipticalArcFollowsTheVisualAngle() {
        // A quarter of a wide ellipse, from the right end (0 degrees) to the bottom (90 degrees).
        val def = custom(
            """<a:path w="200" h="100"><a:moveTo><a:pt x="200" y="50"/></a:moveTo>""" +
                """<a:arcTo wR="100" hR="50" stAng="0" swAng="5400000"/></a:path>""",
        )
        val path = Geometry.build(def, 2000 * 1270.0, 1000 * 1270.0).paths.single()
        val n = path.points.size
        // Ends at the bottom of the ellipse: x at the centre, y at the bottom.
        assertEquals(1000f, path.points[n - 2], 0.5f)
        assertEquals(1000f, path.points[n - 1], 0.5f)

        // At 45 degrees the point lies on the diagonal from the centre, which is not the 45 degree point of the
        // parameter: x and y are the same distance from the centre.
        val diagonal = custom(
            """<a:path w="200" h="100"><a:moveTo><a:pt x="200" y="50"/></a:moveTo>""" +
                """<a:arcTo wR="100" hR="50" stAng="0" swAng="2700000"/></a:path>""",
        )
        val half = Geometry.build(diagonal, 2000 * 1270.0, 1000 * 1270.0).paths.single()
        val m = half.points.size
        assertEquals(1000f + 447.2f, half.points[m - 2], 0.5f)
        assertEquals(500f + 447.2f, half.points[m - 1], 0.5f)
        assertEquals(half.points[m - 2] - 1000f, half.points[m - 1] - 500f, 0.5f)
    }

    @Test
    fun theEndsOfAPathGiveTheDirectionForArrowHeads() {
        val line = build("line").paths.single()
        assertEquals(listOf(0f, 0f, 1000f, 500f), line.startSegment()!!.toList())
        assertEquals(listOf(0f, 0f, 1000f, 500f), line.endSegment()!!.toList())

        // A curve whose first controls sit on its start point points toward the first control that differs.
        val def = custom(
            """<a:path w="100" h="100"><a:moveTo><a:pt x="0" y="0"/></a:moveTo><a:cubicBezTo><a:pt x="0" y="0"/><a:pt x="0" y="0"/>""" +
                """<a:pt x="100" y="100"/></a:cubicBezTo></a:path>""",
        )
        val curve = Geometry.build(def, width, height).paths.single()
        val start = curve.startSegment()!!
        assertEquals(0f, start[0], 1e-3f)
        assertEquals(1000f, start[2], 1e-3f)
        assertEquals(500f, start[3], 1e-3f)

        val lonely = Geometry.build(custom("""<a:path><a:moveTo><a:pt x="1" y="1"/></a:moveTo></a:path>"""), width, height).paths.single()
        assertNull(lonely.startSegment())
        assertNull(lonely.endSegment())
    }

    @Test
    fun guideFormulasFollowTheOfficeDefinitions() {
        val ctx = Geometry.GuideContext(1000.0, 400.0)
        fun v(formula: String) = ctx.eval(formula)
        assertEquals(40.0, v("*/ 10 20 5"), 1e-9)
        assertEquals(0.0, v("*/ 10 20 0"), 0.0)
        assertEquals(11.0, v("+- 10 3 2"), 1e-9)
        assertEquals(4.0, v("+/ 10 6 4"), 1e-9)
        assertEquals(0.0, v("+/ 10 6 0"), 0.0)
        assertEquals(7.0, v("?: 1 7 9"), 0.0)
        assertEquals(9.0, v("?: 0 7 9"), 0.0)
        assertEquals(9.0, v("?: -1 7 9"), 0.0)
        assertEquals(5.0, v("abs -5"), 0.0)
        assertEquals(4.0, v("sqrt 16"), 1e-9)
        assertEquals(0.0, v("sqrt -4"), 0.0)
        assertEquals(9.0, v("max 3 9"), 0.0)
        assertEquals(3.0, v("min 3 9"), 0.0)
        assertEquals(5.0, v("pin 0 5 10"), 0.0)
        assertEquals(0.0, v("pin 0 -5 10"), 0.0)
        assertEquals(10.0, v("pin 0 50 10"), 0.0)
        assertEquals(13.0, v("mod 3 4 12"), 1e-9)
        assertEquals(100.0, v("sin 100 5400000"), 1e-9)
        assertEquals(100.0, v("cos 100 0"), 1e-9)
        assertEquals(-100.0, v("cos 100 10800000"), 1e-9)
        assertEquals(100.0, v("tan 100 2700000"), 1e-9)
        assertEquals(2700000.0, v("at2 1 1"), 1e-6)
        assertEquals(100.0 * Math.cos(Math.atan2(1.0, 1.0)), v("cat2 100 1 1"), 1e-9)
        assertEquals(100.0 * Math.sin(Math.atan2(1.0, 1.0)), v("sat2 100 1 1"), 1e-9)
        assertEquals(0.0, v("unknownOperator 1 2 3"), 0.0)
        assertEquals(0.0, v(""), 0.0)
        assertEquals(0.0, v("*/ 1e999 1e999 1"), 0.0)
    }

    @Test
    fun builtInGuideNamesAreKnown() {
        val ctx = Geometry.GuideContext(1000.0, 400.0)
        assertEquals(1000.0, ctx.value("w"), 0.0)
        assertEquals(1000.0, ctx.value("r"), 0.0)
        assertEquals(400.0, ctx.value("h"), 0.0)
        assertEquals(400.0, ctx.value("b"), 0.0)
        assertEquals(0.0, ctx.value("l"), 0.0)
        assertEquals(0.0, ctx.value("t"), 0.0)
        assertEquals(500.0, ctx.value("hc"), 0.0)
        assertEquals(200.0, ctx.value("vc"), 0.0)
        assertEquals(400.0, ctx.value("ss"), 0.0)
        assertEquals(1000.0, ctx.value("ls"), 0.0)
        assertEquals(500.0, ctx.value("wd2"), 0.0)
        assertEquals(125.0, ctx.value("wd8"), 0.0)
        assertEquals(100.0, ctx.value("hd4"), 0.0)
        assertEquals(200.0, ctx.value("ssd2"), 0.0)
        assertEquals(10800000.0, ctx.value("cd2"), 0.0)
        assertEquals(5400000.0, ctx.value("cd4"), 0.0)
        assertEquals(16200000.0, ctx.value("3cd4"), 0.0)
        assertEquals(13500000.0, ctx.value("5cd8"), 0.0)
        assertEquals(-8333.0, ctx.value("-8333"), 0.0)
        assertEquals(0.5, ctx.value(".5"), 0.0)
        assertEquals(0.0, ctx.value("neverDefined"), 0.0)
        assertEquals(0.0, ctx.value("1e999"), 0.0)
        ctx.vars["adj"] = 50000.0
        assertEquals(500.0, ctx.eval("*/ w adj 100000"), 1e-9)
    }

    @Test
    fun theShorterAndLongerSidesAreSwappedForTallBoxes() {
        val tall = Geometry.GuideContext(300.0, 900.0)
        assertEquals(300.0, tall.value("ss"), 0.0)
        assertEquals(900.0, tall.value("ls"), 0.0)
        assertEquals(150.0, tall.value("ssd2"), 0.0)
    }
}
