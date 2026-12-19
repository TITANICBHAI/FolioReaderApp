package com.tbtechs.folioreader.office

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Colour arithmetic for DrawingML colour transforms. Colours are 0xAARRGGBB ints. */
object ColorMath {
    fun argb(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    fun rgb(r: Int, g: Int, b: Int): Int = argb(255, r, g, b)

    fun alphaOf(c: Int): Int = c ushr 24
    fun redOf(c: Int): Int = (c shr 16) and 0xFF
    fun greenOf(c: Int): Int = (c shr 8) and 0xFF
    fun blueOf(c: Int): Int = c and 0xFF

    fun withAlpha(c: Int, alpha: Float): Int = (c and 0x00FFFFFF) or ((alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24)

    /** Parses "RRGGBB" (or "#RRGGBB"); null if it is not a colour. */
    fun parseHex(text: String?): Int? {
        if (text == null) return null
        val hex = text.trim().removePrefix("#")
        if (hex.length != 6) return null
        // toIntOrNull alone would also take a sign ("-12345"), which is not a colour.
        for (ch in hex) if (ch !in '0'..'9' && ch !in 'a'..'f' && ch !in 'A'..'F') return null
        val v = hex.toIntOrNull(16) ?: return null
        return 0xFF000000.toInt() or v
    }

    /** Mixes [c] toward white by [amount] (0..1) in linear light, which is how Office lightens colours. */
    fun lighten(c: Int, amount: Float): Int = tint(c, 1f - amount)

    fun darken(c: Int, amount: Float): Int = shade(c, 1f - amount)

    /** DrawingML tint: [t] of the colour and the rest white, mixed in linear light. */
    fun tint(c: Int, t: Float): Int {
        val r = fromLinear(toLinear(redOf(c) / 255f) * t + (1f - t))
        val g = fromLinear(toLinear(greenOf(c) / 255f) * t + (1f - t))
        val b = fromLinear(toLinear(blueOf(c) / 255f) * t + (1f - t))
        return argb(alphaOf(c), (r * 255f).roundToInt(), (g * 255f).roundToInt(), (b * 255f).roundToInt())
    }

    /** DrawingML shade: [t] of the colour and the rest black, mixed in linear light. */
    fun shade(c: Int, t: Float): Int {
        val r = fromLinear(toLinear(redOf(c) / 255f) * t)
        val g = fromLinear(toLinear(greenOf(c) / 255f) * t)
        val b = fromLinear(toLinear(blueOf(c) / 255f) * t)
        return argb(alphaOf(c), (r * 255f).roundToInt(), (g * 255f).roundToInt(), (b * 255f).roundToInt())
    }

    private fun toLinear(v: Float): Float =
        if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).toDouble().pow(2.4).toFloat()

    private fun fromLinear(v: Float): Float {
        val c = v.coerceIn(0f, 1f)
        return if (c <= 0.0031308f) c * 12.92f else (1.055 * c.toDouble().pow(1.0 / 2.4) - 0.055).toFloat()
    }

    /** Hue 0..360, saturation and lightness 0..1. */
    private class Hsl(var h: Float, var s: Float, var l: Float)

    private fun toHsl(r: Float, g: Float, b: Float): Hsl {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        val l = (mx + mn) / 2f
        val d = mx - mn
        if (d == 0f) return Hsl(0f, 0f, l)
        val s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
        val h = when (mx) {
            r -> ((g - b) / d + (if (g < b) 6f else 0f))
            g -> ((b - r) / d + 2f)
            else -> ((r - g) / d + 4f)
        } * 60f
        return Hsl(h, s, l)
    }

    private fun hueToRgb(p: Float, q: Float, tIn: Float): Float {
        var t = tIn
        if (t < 0f) t += 1f
        if (t > 1f) t -= 1f
        return when {
            t < 1f / 6f -> p + (q - p) * 6f * t
            t < 1f / 2f -> q
            t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
            else -> p
        }
    }

    private fun fromHsl(hsl: Hsl): FloatArray {
        val h = ((hsl.h % 360f) + 360f) % 360f / 360f
        val s = hsl.s.coerceIn(0f, 1f)
        val l = hsl.l.coerceIn(0f, 1f)
        if (s == 0f) return floatArrayOf(l, l, l)
        val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
        val p = 2f * l - q
        return floatArrayOf(hueToRgb(p, q, h + 1f / 3f), hueToRgb(p, q, h), hueToRgb(p, q, h - 1f / 3f))
    }

    /** Builds a colour from hue (degrees), saturation and lightness (0..1). */
    fun hsl(hue: Float, saturation: Float, lightness: Float): Int {
        val rgb = fromHsl(Hsl(hue, saturation, lightness))
        return rgb(
            (rgb[0] * 255f).roundToInt(), (rgb[1] * 255f).roundToInt(), (rgb[2] * 255f).roundToInt(),
        )
    }

    private fun percent(op: XmlNode): Float = (op.float("val") ?: 0f) / 100000f

    /** Applies the colour transform elements ([ops], in order) to [base]. */
    fun transform(base: Int, ops: List<XmlNode>): Int {
        if (ops.isEmpty()) return base
        var r = redOf(base) / 255f
        var g = greenOf(base) / 255f
        var b = blueOf(base) / 255f
        var a = alphaOf(base) / 255f
        for (op in ops) {
            when (op.name) {
                "alpha" -> a = percent(op)
                "alphaMod" -> a *= percent(op)
                "alphaOff" -> a += percent(op)
                "red" -> r = percent(op)
                "redMod" -> r *= percent(op)
                "redOff" -> r += percent(op)
                "green" -> g = percent(op)
                "greenMod" -> g *= percent(op)
                "greenOff" -> g += percent(op)
                "blue" -> b = percent(op)
                "blueMod" -> b *= percent(op)
                "blueOff" -> b += percent(op)
                "hue", "hueMod", "hueOff", "sat", "satMod", "satOff", "lum", "lumMod", "lumOff" -> {
                    val hsl = toHsl(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
                    when (op.name) {
                        "hue" -> hsl.h = (op.float("val") ?: 0f) / 60000f
                        "hueMod" -> hsl.h *= percent(op)
                        "hueOff" -> hsl.h += (op.float("val") ?: 0f) / 60000f
                        "sat" -> hsl.s = percent(op)
                        "satMod" -> hsl.s *= percent(op)
                        "satOff" -> hsl.s += percent(op)
                        "lum" -> hsl.l = percent(op)
                        "lumMod" -> hsl.l *= percent(op)
                        else -> hsl.l += percent(op)
                    }
                    val out = fromHsl(hsl)
                    r = out[0]
                    g = out[1]
                    b = out[2]
                }
                "tint" -> {
                    val t = percent(op)
                    r = fromLinear(toLinear(r.coerceIn(0f, 1f)) * t + (1f - t))
                    g = fromLinear(toLinear(g.coerceIn(0f, 1f)) * t + (1f - t))
                    b = fromLinear(toLinear(b.coerceIn(0f, 1f)) * t + (1f - t))
                }
                "shade" -> {
                    val t = percent(op)
                    r = fromLinear(toLinear(r.coerceIn(0f, 1f)) * t)
                    g = fromLinear(toLinear(g.coerceIn(0f, 1f)) * t)
                    b = fromLinear(toLinear(b.coerceIn(0f, 1f)) * t)
                }
                "comp" -> {
                    val hsl = toHsl(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
                    hsl.h += 180f
                    val out = fromHsl(hsl)
                    r = out[0]
                    g = out[1]
                    b = out[2]
                }
                "inv" -> {
                    r = 1f - r
                    g = 1f - g
                    b = 1f - b
                }
                "gray" -> {
                    val y = 0.299f * r + 0.587f * g + 0.114f * b
                    r = y
                    g = y
                    b = y
                }
            }
        }
        return argb(
            (a.coerceIn(0f, 1f) * 255f).roundToInt(),
            (r.coerceIn(0f, 1f) * 255f).roundToInt(),
            (g.coerceIn(0f, 1f) * 255f).roundToInt(),
            (b.coerceIn(0f, 1f) * 255f).roundToInt(),
        )
    }

    /** A colour with its lightness changed by [delta] (-1..1); used for pattern and table shading. */
    fun adjustLightness(c: Int, delta: Float): Int {
        val hsl = toHsl(redOf(c) / 255f, greenOf(c) / 255f, blueOf(c) / 255f)
        hsl.l = (hsl.l + delta).coerceIn(0f, 1f)
        val out = fromHsl(hsl)
        return argb(alphaOf(c), (out[0] * 255f).roundToInt(), (out[1] * 255f).roundToInt(), (out[2] * 255f).roundToInt())
    }

    /** Relative luminance 0..1, for choosing readable text over a fill. */
    fun luminance(c: Int): Float =
        0.2126f * toLinear(redOf(c) / 255f) + 0.7152f * toLinear(greenOf(c) / 255f) + 0.0722f * toLinear(blueOf(c) / 255f)

    fun distance(a: Int, b: Int): Int = abs(redOf(a) - redOf(b)) + abs(greenOf(a) - greenOf(b)) + abs(blueOf(a) - blueOf(b))

    private val presets: Map<String, Int> = mapOf(
        "black" to 0x000000, "white" to 0xFFFFFF, "red" to 0xFF0000, "green" to 0x008000, "blue" to 0x0000FF,
        "yellow" to 0xFFFF00, "cyan" to 0x00FFFF, "aqua" to 0x00FFFF, "magenta" to 0xFF00FF, "fuchsia" to 0xFF00FF,
        "gray" to 0x808080, "grey" to 0x808080, "silver" to 0xC0C0C0, "maroon" to 0x800000, "olive" to 0x808000,
        "lime" to 0x00FF00, "teal" to 0x008080, "navy" to 0x000080, "purple" to 0x800080, "orange" to 0xFFA500,
        "pink" to 0xFFC0CB, "brown" to 0xA52A2A, "gold" to 0xFFD700, "indigo" to 0x4B0082, "violet" to 0xEE82EE,
        "dkRed" to 0x8B0000, "dkGreen" to 0x006400, "dkBlue" to 0x00008B, "dkCyan" to 0x008B8B, "dkMagenta" to 0x8B008B,
        "dkGray" to 0xA9A9A9, "dkGrey" to 0xA9A9A9, "ltGray" to 0xD3D3D3, "ltGrey" to 0xD3D3D3, "ltBlue" to 0xADD8E6,
        "ltGreen" to 0x90EE90, "ltYellow" to 0xFFFFE0, "ltPink" to 0xFFB6C1, "ltCyan" to 0xE0FFFF, "dimGray" to 0x696969,
        "dimGrey" to 0x696969, "whiteSmoke" to 0xF5F5F5, "gainsboro" to 0xDCDCDC, "slateGray" to 0x708090,
        "darkGray" to 0xA9A9A9, "lightGray" to 0xD3D3D3, "darkBlue" to 0x00008B, "lightBlue" to 0xADD8E6,
        "darkGreen" to 0x006400, "lightGreen" to 0x90EE90, "darkRed" to 0x8B0000, "skyBlue" to 0x87CEEB,
        "steelBlue" to 0x4682B4, "royalBlue" to 0x4169E1, "tomato" to 0xFF6347, "salmon" to 0xFA8072, "coral" to 0xFF7F50,
        "crimson" to 0xDC143C, "khaki" to 0xF0E68C, "tan" to 0xD2B48C, "beige" to 0xF5F5DC, "ivory" to 0xFFFFF0,
        "lavender" to 0xE6E6FA, "turquoise" to 0x40E0D0, "chocolate" to 0xD2691E, "sienna" to 0xA0522D,
        "forestGreen" to 0x228B22, "limeGreen" to 0x32CD32, "seaGreen" to 0x2E8B57, "midnightBlue" to 0x191970,
        "dodgerBlue" to 0x1E90FF, "deepSkyBlue" to 0x00BFFF, "hotPink" to 0xFF69B4, "deepPink" to 0xFF1493,
        "orangeRed" to 0xFF4500, "firebrick" to 0xB22222, "snow" to 0xFFFAFA, "linen" to 0xFAF0E6, "wheat" to 0xF5DEB3,
    )

    fun preset(name: String?): Int? = presets[name]?.let { 0xFF000000.toInt() or it }

    /** The system colours Office files name; [last] is the value the file recorded for it. */
    fun system(name: String?, last: String?): Int {
        parseHex(last)?.let { return it }
        return when (name) {
            "window", "menu", "btnHighlight", "3dLight", "highlightText", "infoBk", "captionText" -> 0xFFFFFFFF.toInt()
            "highlight" -> 0xFF3399FF.toInt()
            "btnFace", "3dFace", "scrollBar", "background" -> 0xFFF0F0F0.toInt()
            "btnShadow", "gray" -> 0xFF808080.toInt()
            "grayText" -> 0xFF6D6D6D.toInt()
            else -> 0xFF000000.toInt()
        }
    }
}
