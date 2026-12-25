package com.tbtechs.folioreader.doc.pptx

import android.graphics.Paint
import android.graphics.Typeface

/**
 * How a font named in an Office file is shown with what Android has. The device font is squeezed
 * or stretched ([scaleX]) and resized ([sizeScale]) so that a line of text is about as wide as it
 * was in the original, and [lineFactor] makes the lines as tall as they were, so that text wraps
 * and fits its box the way the author saw it.
 */
internal class Face(val typeface: Typeface, val scaleX: Float, val sizeScale: Float, val lineFactor: Float)

internal object Fonts {
    /**
     * [width] is the average advance of a letter in the original font as a fraction of the font size,
     * measured on [SAMPLE]; [lineHeight] is the height of a line in the original, also per font size.
     * A zero means "no correction" (for fonts whose metrics are not known).
     */
    private class Spec(val family: String, val width: Float, val lineHeight: Float, val bold: Boolean = false)

    private class Device(val width: Float, val lineHeight: Float)

    // The measuring text; the widths in the table below were measured on the same words.
    private const val SAMPLE = "The quick brown fox jumps over the lazy dog. Quarterly revenue grew 12% year over year, " +
        "driven by strong demand in new markets and improved retention across enterprise customers. " +
        "Key priorities for next year include product quality, faster delivery, and a better experience for " +
        "everyone who uses the platform every day. Agenda: Introduction, Background, Results (2023-2024), " +
        "Discussion and Next steps. Thank you for your attention!"

    private val devices = HashMap<String, Device>()
    private val faces = HashMap<String, Face>()

    @Synchronized
    fun face(name: String, bold: Boolean, italic: Boolean): Face {
        val key = "$name|$bold|$italic"
        faces[key]?.let { return it }
        val spec = spec(name)
        val style = (if (bold || spec.bold) Typeface.BOLD else Typeface.NORMAL) or (if (italic) Typeface.ITALIC else Typeface.NORMAL)
        val typeface = Typeface.create(spec.family, style)
        val device = device(spec.family)
        var scaleX = 1f
        var sizeScale = 1f
        var lineFactor = 1f
        if (spec.width > 0f && device.width > 0f) {
            val wanted = (spec.width / device.width).coerceIn(0.7f, 1.2f)
            // Squeeze the letters a little, and make up the rest by changing the size.
            scaleX = wanted.coerceIn(0.9f, 1.05f)
            sizeScale = wanted / scaleX
            if (spec.lineHeight > 0f && device.lineHeight > 0f) {
                lineFactor = (spec.lineHeight / (device.lineHeight * sizeScale)).coerceIn(0.7f, 1.3f)
            }
        }
        val face = Face(typeface, scaleX, sizeScale, lineFactor)
        faces[key] = face
        return face
    }

    private fun device(family: String): Device {
        devices[family]?.let { return it }
        val paint = Paint()
        paint.typeface = Typeface.create(family, Typeface.NORMAL)
        paint.textSize = 100f
        val metrics = paint.fontMetrics
        val device = Device(paint.measureText(SAMPLE) / 100f / SAMPLE.length, (metrics.descent - metrics.ascent) / 100f)
        devices[family] = device
        return device
    }

    private fun spec(name: String): Spec {
        val n = name.lowercase()
        fun has(vararg parts: String): Boolean {
            for (p in parts) if (n.contains(p)) return true
            return false
        }
        return when {
            n.isEmpty() -> Spec("sans-serif", 0.4128f, 1.2207f)
            has("script", "handwriting", "corsiva", "brush", "kunstler", "freestyle") -> Spec("cursive", 0f, 0f)
            has("calibri light") -> Spec("sans-serif-light", 0.4128f, 1.2207f)
            has("segoe ui light", "segoe ui semilight") -> Spec("sans-serif-light", 0.4505f, 1.331f)
            has("calibri", "carlito", "candara", "corbel") -> Spec("sans-serif", 0.4128f, 1.2207f)
            has("arial narrow", "liberation sans narrow") -> Spec("sans-serif-condensed", 0.3679f, 1.1475f)
            has("arial black") -> Spec("sans-serif-black", 0.5339f, 1.41f)
            has("impact", "anton") -> Spec("sans-serif-condensed", 0.3606f, 1.22f, true)
            has("arial", "helvetica", "liberation sans", "microsoft sans", "swiss", "nimbus sans") -> Spec("sans-serif", 0.4485f, 1.149f)
            has("segoe") -> Spec("sans-serif", 0.4505f, 1.331f)
            has("open sans") -> Spec("sans-serif", 0.4713f, 1.362f)
            has("verdana", "dejavu sans") -> Spec("sans-serif", 0.5133f, 1.215f)
            has("tahoma") -> Spec("sans-serif", 0.4405f, 1.207f)
            has("trebuchet") -> Spec("sans-serif", 0.4572f, 1.16f)
            has("century gothic", "avant garde", "gotham", "futura") -> Spec("sans-serif", 0.5176f, 1.2f)
            has("franklin gothic") -> Spec("sans-serif", 0.4326f, 1.13f)
            has("gill sans") -> Spec("sans-serif", 0.41f, 1.15f)
            has("consolas") -> Spec("monospace", 0.5498f, 1.17f)
            has("courier", "lucida console", "monospace", "menlo", "monaco", "andale mono", "mono") -> Spec("monospace", 0.6001f, 1.1328f)
            has("times", "liberation serif", "tinos", "nimbus roman") -> Spec("serif", 0.4085f, 1.149f)
            has("cambria", "caladea", "constantia") -> Spec("serif", 0.4340f, 1.172f)
            has("georgia", "gelasio") -> Spec("serif", 0.4471f, 1.136f)
            has("garamond") -> Spec("serif", 0.3776f, 1.12f)
            has("palatino", "book antiqua", "bookman", "pala") -> Spec("serif", 0.4381f, 1.1f)
            has("century schoolbook", "century", "rockwell") -> Spec("serif", 0.47f, 1.2f)
            has("baskerville", "didot", "bodoni", "perpetua") -> Spec("serif", 0.42f, 1.15f)
            has("comic sans", "comic relief") -> Spec("casual", 0.4765f, 1.395f)
            // Fonts for Chinese, Japanese, Korean and Indian scripts: Android's own fallbacks are used as they are.
            has(
                "simsun", "simhei", "yahei", "gothic", "mincho", "meiryo", "malgun", "batang", "gulim", "dotum",
                "mingliu", "kaiti", "fangsong", "yu ", "noto sans cjk", "nirmala", "mangal", "kokila", "latha", "gautami",
                "raavi", "shruti", "tunga", "vrinda", "kartika", "arial unicode",
            ) -> Spec("sans-serif", 0f, 0f)
            has("serif") && !has("sans") -> Spec("serif", 0.4085f, 1.149f)
            has("wingdings", "webdings", "symbol") -> Spec("sans-serif", 0f, 0f)
            else -> Spec("sans-serif", 0f, 0f)
        }
    }
}
