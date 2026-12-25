package com.tbtechs.folioreader.office

/** The three typefaces a theme names for one role (headings or body text). */
class ThemeFonts(val latin: String, val eastAsian: String, val complex: String)

/**
 * The colours, fonts and style lists of an Office theme. The style lists stay as XML because they
 * are resolved against a different "placeholder colour" each time they are used.
 */
class Theme(
    private val colors: Map<String, Int>,
    val major: ThemeFonts,
    val minor: ThemeFonts,
    val fillStyles: List<XmlNode>,
    val lineStyles: List<XmlNode>,
    val backgroundStyles: List<XmlNode>,
) {
    fun color(name: String): Int? = colors[name]

    /** Maps a typeface reference such as "+mn-lt" to a real name; other names are returned as they are. */
    fun font(reference: String?): String? {
        if (reference == null || reference.isEmpty()) return null
        if (!reference.startsWith("+")) return reference
        val set = if (reference.startsWith("+mj")) major else minor
        return when (reference.substring(reference.length - 2)) {
            "ea" -> set.eastAsian.ifEmpty { set.latin }
            "cs" -> set.complex.ifEmpty { set.latin }
            else -> set.latin
        }
    }

    companion object {
        val DEFAULT: Theme = Theme(
            mapOf(
                "dk1" to 0xFF000000.toInt(), "lt1" to 0xFFFFFFFF.toInt(), "dk2" to 0xFF44546A.toInt(), "lt2" to 0xFFE7E6E6.toInt(),
                "accent1" to 0xFF4472C4.toInt(), "accent2" to 0xFFED7D31.toInt(), "accent3" to 0xFFA5A5A5.toInt(),
                "accent4" to 0xFFFFC000.toInt(), "accent5" to 0xFF5B9BD5.toInt(), "accent6" to 0xFF70AD47.toInt(),
                "hlink" to 0xFF0563C1.toInt(), "folHlink" to 0xFF954F72.toInt(),
            ),
            ThemeFonts("Calibri Light", "", ""), ThemeFonts("Calibri", "", ""),
            emptyList(), emptyList(), emptyList(),
        )

        fun parse(root: XmlNode): Theme {
            val elements = root.child("themeElements") ?: return DEFAULT
            val colors = HashMap<String, Int>()
            elements.child("clrScheme")?.let { scheme ->
                for (entry in scheme.children) {
                    val color = entry.children.firstOrNull() ?: continue
                    val value = when (color.name) {
                        "srgbClr" -> ColorMath.parseHex(color.attr("val"))
                        "sysClr" -> ColorMath.system(color.attr("val"), color.attr("lastClr"))
                        else -> null
                    } ?: continue
                    colors[entry.name] = value
                }
            }
            for ((name, value) in DEFAULT.colors) colors.putIfAbsent(name, value)
            val fonts = elements.child("fontScheme")
            val major = fonts?.child("majorFont")?.let { readFonts(it) } ?: DEFAULT.major
            val minor = fonts?.child("minorFont")?.let { readFonts(it) } ?: DEFAULT.minor
            val formats = elements.child("fmtScheme")
            return Theme(
                colors, major, minor,
                formats?.child("fillStyleLst")?.children.orEmpty(),
                formats?.child("lnStyleLst")?.children.orEmpty(),
                formats?.child("bgFillStyleLst")?.children.orEmpty(),
            )
        }

        private fun readFonts(node: XmlNode) = ThemeFonts(
            node.child("latin")?.attr("typeface").orEmpty(),
            node.child("ea")?.attr("typeface").orEmpty(),
            node.child("cs")?.attr("typeface").orEmpty(),
        )
    }
}

/**
 * Turns colour elements into colours: scheme colours go through the colour map of the slide's
 * master, and "phClr" (the placeholder colour of a style) is whatever the style reference says.
 */
class ColorResolver(val theme: Theme, private val map: Map<String, String>) {
    fun withMap(overrides: Map<String, String>?): ColorResolver =
        if (overrides == null || overrides.isEmpty()) this else ColorResolver(theme, overrides)

    /** Resolves the colour element [el] (srgbClr, schemeClr, ...). Null if it is not a colour. */
    fun resolve(el: XmlNode?, placeholder: Int? = null): Int? {
        if (el == null) return null
        val base: Int = when (el.name) {
            "srgbClr" -> ColorMath.parseHex(el.attr("val")) ?: return null
            "schemeClr" -> scheme(el.attr("val"), placeholder) ?: return null
            "sysClr" -> ColorMath.system(el.attr("val"), el.attr("lastClr"))
            "prstClr" -> ColorMath.preset(el.attr("val")) ?: 0xFF000000.toInt()
            "hslClr" -> ColorMath.hsl(
                (el.float("hue") ?: 0f) / 60000f, (el.float("sat") ?: 0f) / 100000f, (el.float("lum") ?: 0f) / 100000f,
            )
            "scrgbClr" -> ColorMath.rgb(
                scrgb(el.float("r")), scrgb(el.float("g")), scrgb(el.float("b")),
            )
            else -> return null
        }
        return ColorMath.transform(base, el.children)
    }

    /** The first colour element among the children of [holder] (a fill, a style reference, ...). */
    fun resolveChild(holder: XmlNode?, placeholder: Int? = null): Int? {
        if (holder == null) return null
        for (c in holder.children) resolve(c, placeholder)?.let { return it }
        return null
    }

    private fun scrgb(v: Float?): Int = Math.round(((v ?: 0f) / 100000f).coerceIn(0f, 1f) * 255f)

    fun scheme(name: String?, placeholder: Int?): Int? {
        if (name == null) return null
        if (name == "phClr") return placeholder
        val mapped = map[name] ?: name
        return theme.color(mapped) ?: theme.color(name)
    }

    fun font(reference: String?): String? = theme.font(reference)

    companion object {
        val DEFAULT_MAP: Map<String, String> = mapOf(
            "bg1" to "lt1", "tx1" to "dk1", "bg2" to "lt2", "tx2" to "dk2",
            "accent1" to "accent1", "accent2" to "accent2", "accent3" to "accent3",
            "accent4" to "accent4", "accent5" to "accent5", "accent6" to "accent6",
            "hlink" to "hlink", "folHlink" to "folHlink",
        )

        /** Reads the attributes of a clrMap or overrideClrMapping element. */
        fun readMap(node: XmlNode?): Map<String, String>? {
            if (node == null) return null
            val result = HashMap<String, String>()
            for (name in DEFAULT_MAP.keys) node.attr(name)?.let { result[name] = it }
            return if (result.isEmpty()) null else result
        }
    }
}
