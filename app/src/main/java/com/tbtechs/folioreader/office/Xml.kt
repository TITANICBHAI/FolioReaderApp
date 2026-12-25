package com.tbtechs.folioreader.office

import java.io.IOException
import java.nio.charset.Charset

class XmlException(message: String) : IOException(message)

private val NO_ATTRIBUTES = arrayOf<String>()

/**
 * One element of an XML file. [name] is the local name, [ns] the namespace it belongs to. Attributes
 * are looked up by local name, except those in the relationships namespace (r:id, r:embed), which
 * are looked up as "r:id", "r:embed", so that they cannot be mistaken for a plain `id`.
 * [text] is the character data of an element that has no child elements.
 */
class XmlNode internal constructor(val name: String, val ns: String, private val pairs: Array<String>) {
    private var kids: ArrayList<XmlNode>? = null

    val children: List<XmlNode> get() = kids ?: emptyList()

    var text: String = ""
        internal set

    internal fun addChild(node: XmlNode) {
        val list = kids ?: ArrayList<XmlNode>(4).also { kids = it }
        list.add(node)
    }

    fun attr(key: String): String? {
        var i = 0
        while (i < pairs.size) {
            if (pairs[i] == key) return pairs[i + 1]
            i += 2
        }
        return null
    }

    fun has(key: String): Boolean = attr(key) != null

    fun int(key: String): Int? {
        val v = attr(key) ?: return null
        return v.toIntOrNull() ?: v.toDoubleOrNull()?.takeIf { it.isFinite() }?.toInt()
    }

    fun long(key: String): Long? {
        val v = attr(key) ?: return null
        return v.toLongOrNull() ?: v.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
    }

    // "NaN" and "1e999" parse as numbers, but nothing in an Office file can mean them.
    fun double(key: String): Double? = attr(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }

    fun float(key: String): Float? = attr(key)?.toFloatOrNull()?.takeIf { it.isFinite() }

    fun bool(key: String, default: Boolean = false): Boolean = when (attr(key)) {
        "1", "true", "on" -> true
        "0", "false", "off" -> false
        else -> default
    }

    fun child(name: String): XmlNode? {
        val list = kids ?: return null
        for (c in list) if (c.name == name) return c
        return null
    }

    fun all(name: String): List<XmlNode> {
        val list = kids ?: return emptyList()
        val result = ArrayList<XmlNode>()
        for (c in list) if (c.name == name) result.add(c)
        return result
    }

    /** The element reached by following [names] one child at a time. */
    fun path(vararg names: String): XmlNode? {
        var node: XmlNode = this
        for (n in names) node = node.child(n) ?: return null
        return node
    }

    fun firstDescendant(name: String): XmlNode? {
        val list = kids ?: return null
        for (c in list) {
            if (c.name == name) return c
            c.firstDescendant(name)?.let { return it }
        }
        return null
    }

    /** All the text below this element, in document order. */
    fun allText(): String {
        if (kids == null) return text
        val sb = StringBuilder()
        collectText(sb)
        return sb.toString()
    }

    private fun collectText(sb: StringBuilder) {
        val list = kids
        if (list == null) sb.append(text) else for (c in list) c.collectText(sb)
    }

    override fun toString() = "<$name>"
}

/**
 * A small namespace aware XML reader for Office files. It builds the whole tree, ignores document
 * type declarations (so nothing is ever fetched or expanded) and refuses very deeply nested input.
 */
object Xml {
    const val REL_NS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"

    fun parse(bytes: ByteArray): XmlNode = XmlParser(decode(bytes)).document()

    fun parse(text: String): XmlNode = XmlParser(text).document()

    private fun decode(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if (b0 == 0xFF && b1 == 0xFE) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            if (b0 == 0xFE && b1 == 0xFF) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        }
        var start = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        // The declaration is plain ASCII even when the rest is not; it names the encoding.
        val head = String(bytes, start, minOf(200, bytes.size - start), Charsets.ISO_8859_1)
        val declared = Regex("""^\s*<\?xml[^>]*encoding\s*=\s*["']([A-Za-z0-9._-]+)["']""").find(head)?.groupValues?.get(1)
        val charset: Charset = try {
            if (declared == null) Charsets.UTF_8 else Charset.forName(declared)
        } catch (e: IllegalArgumentException) {
            Charsets.UTF_8
        }
        return String(bytes, start, bytes.size - start, charset)
    }
}

private const val MAX_DEPTH = 120

private class XmlFrame(val node: XmlNode, val marks: Int) {
    var text: StringBuilder? = null
}

private class XmlParser(private val s: String) {
    private var i = 0
    private val n = s.length
    private var selfClosed = false

    // Namespace declarations in scope, innermost last.
    private val prefixes = ArrayList<String>()
    private val uris = ArrayList<String>()

    private var root: XmlNode? = null
    private val stack = ArrayList<XmlFrame>()

    fun document(): XmlNode {
        try {
            readNodes()
        } catch (e: XmlException) {
            // A file that stops in the middle of a tag is a truncated file: keep what came before the cut.
            if (root == null || e.message?.startsWith("Unterminated") != true) throw e
        }
        // A truncated file keeps what was read before the cut.
        while (stack.isNotEmpty()) close(stack)
        return root ?: throw XmlException("No root element")
    }

    private fun readNodes() {
        while (i < n) {
            val lt = s.indexOf('<', i)
            if (lt < 0) {
                if (stack.isNotEmpty()) text(stack[stack.size - 1], i, n)
                return
            }
            if (stack.isNotEmpty() && lt > i) text(stack[stack.size - 1], i, lt)
            i = lt
            if (s.startsWith("<!--", i)) {
                skipTo("-->", 4)
            } else if (s.startsWith("<![CDATA[", i)) {
                val end = s.indexOf("]]>", i + 9)
                if (end < 0) throw XmlException("Unterminated CDATA section")
                if (stack.isNotEmpty()) {
                    val frame = stack[stack.size - 1]
                    val sb = frame.text ?: StringBuilder().also { frame.text = it }
                    sb.append(s, i + 9, end)
                }
                i = end + 3
            } else if (s.startsWith("<?", i)) {
                skipTo("?>", 2)
            } else if (s.startsWith("<!", i)) {
                skipDeclaration()
            } else if (s.startsWith("</", i)) {
                val end = s.indexOf('>', i)
                if (end < 0) throw XmlException("Unterminated end tag")
                i = end + 1
                if (stack.isEmpty()) throw XmlException("Unexpected end tag")
                close(stack)
                if (stack.isEmpty()) return
            } else {
                if (stack.isEmpty() && root != null) return
                val frame = open(stack)
                if (root == null) root = frame.node
                stack.add(frame)
                if (selfClosed) {
                    close(stack)
                    if (stack.isEmpty()) return
                }
            }
        }
    }

    private fun skipTo(end: String, skip: Int) {
        val at = s.indexOf(end, i + skip)
        if (at < 0) throw XmlException("Unterminated markup")
        i = at + end.length
    }

    /** Skips a <!DOCTYPE ...> including any internal subset; nothing in it is ever used. */
    private fun skipDeclaration() {
        var depth = 0
        var j = i + 2
        while (j < n) {
            val c = s[j]
            if (c == '[') {
                depth++
            } else if (c == ']') {
                depth--
            } else if (c == '>' && depth <= 0) {
                i = j + 1
                return
            } else if (c == '"' || c == '\'') {
                val q = s.indexOf(c, j + 1)
                if (q < 0) throw XmlException("Unterminated declaration")
                j = q
            }
            j++
        }
        throw XmlException("Unterminated declaration")
    }

    private fun text(frame: XmlFrame, from: Int, to: Int) {
        val sb = frame.text ?: StringBuilder().also { frame.text = it }
        decodeEntities(from, to, sb)
    }

    private fun decodeEntities(from: Int, to: Int, sb: StringBuilder) {
        var j = from
        while (j < to) {
            val amp = find('&', j, to)
            if (amp < 0) {
                sb.append(s, j, to)
                return
            }
            sb.append(s, j, amp)
            // No entity this reader knows is longer than ten characters.
            val semi = find(';', amp + 1, minOf(to, amp + 11))
            if (semi < 0) {
                sb.append('&')
                j = amp + 1
                continue
            }
            val name = s.substring(amp + 1, semi)
            if (name == "amp") {
                sb.append('&')
            } else if (name == "lt") {
                sb.append('<')
            } else if (name == "gt") {
                sb.append('>')
            } else if (name == "quot") {
                sb.append('"')
            } else if (name == "apos") {
                sb.append('\'')
            } else if (name.startsWith("#x") || name.startsWith("#X")) {
                appendCode(sb, name.substring(2).toIntOrNull(16), amp, semi)
            } else if (name.startsWith("#")) {
                appendCode(sb, name.substring(1).toIntOrNull(), amp, semi)
            } else {
                sb.append(s, amp, semi + 1)
            }
            j = semi + 1
        }
    }

    /**
     * Where [c] is between [from] and [until], or -1. String.indexOf has no end, and looking on past the
     * piece being read made large files with few of these characters take minutes.
     */
    private fun find(c: Char, from: Int, until: Int): Int {
        for (k in from until until) if (s[k] == c) return k
        return -1
    }

    private fun appendCode(sb: StringBuilder, code: Int?, amp: Int, semi: Int) {
        if (code != null && code in 0..0x10FFFF && (code < 0xD800 || code > 0xDFFF)) {
            sb.appendCodePoint(code)
        } else {
            sb.append(s, amp, semi + 1)
        }
    }

    private fun close(stack: ArrayList<XmlFrame>) {
        val frame = stack.removeAt(stack.size - 1)
        while (prefixes.size > frame.marks) {
            prefixes.removeAt(prefixes.size - 1)
            uris.removeAt(uris.size - 1)
        }
        if (frame.node.children.isEmpty()) frame.node.text = frame.text?.toString().orEmpty()
    }

    private fun lookup(prefix: String): String {
        var k = prefixes.size - 1
        while (k >= 0) {
            if (prefixes[k] == prefix) return uris[k]
            k--
        }
        return ""
    }

    private fun open(stack: ArrayList<XmlFrame>): XmlFrame {
        if (stack.size >= MAX_DEPTH) throw XmlException("Elements are nested too deeply")
        var j = i + 1
        val nameStart = j
        while (j < n && !s[j].isWhitespace() && s[j] != '/' && s[j] != '>') j++
        if (j == nameStart) throw XmlException("Bad element name")
        val qname = s.substring(nameStart, j)
        val marks = prefixes.size
        val names = ArrayList<String>(4)
        val values = ArrayList<String>(4)
        selfClosed = false
        while (true) {
            while (j < n && s[j].isWhitespace()) j++
            if (j >= n) throw XmlException("Unterminated start tag")
            val c = s[j]
            if (c == '>') {
                j++
                break
            }
            if (c == '/') {
                selfClosed = true
                j = s.indexOf('>', j)
                if (j < 0) throw XmlException("Unterminated start tag")
                j++
                break
            }
            val an = j
            while (j < n && !s[j].isWhitespace() && s[j] != '=' && s[j] != '>' && s[j] != '/') j++
            val attrName = s.substring(an, j)
            while (j < n && s[j].isWhitespace()) j++
            if (j >= n || s[j] != '=') {
                // An attribute without a value; keep reading.
                if (attrName.isEmpty()) j++
                continue
            }
            j++
            while (j < n && s[j].isWhitespace()) j++
            if (j >= n || (s[j] != '"' && s[j] != '\'')) throw XmlException("Unquoted attribute")
            val quote = s[j]
            val end = s.indexOf(quote, j + 1)
            if (end < 0) throw XmlException("Unterminated attribute")
            val raw = StringBuilder()
            decodeEntities(j + 1, end, raw)
            names.add(attrName)
            values.add(raw.toString())
            j = end + 1
        }
        i = j
        for (k in names.indices) {
            val an = names[k]
            if (an == "xmlns") {
                prefixes.add("")
                uris.add(values[k])
            } else if (an.startsWith("xmlns:")) {
                prefixes.add(an.substring(6))
                uris.add(values[k])
            }
        }
        val colon = qname.indexOf(':')
        val local = if (colon >= 0) qname.substring(colon + 1) else qname
        val ns = lookup(if (colon >= 0) qname.substring(0, colon) else "")
        val keys = ArrayList<String>(names.size * 2)
        for (k in names.indices) {
            val an = names[k]
            if (an == "xmlns" || an.startsWith("xmlns:")) continue
            val c = an.indexOf(':')
            if (c < 0) {
                keys.add(an)
                keys.add(values[k])
            } else {
                val key = an.substring(c + 1)
                val prefix = an.substring(0, c)
                if (lookup(prefix) == Xml.REL_NS) {
                    keys.add("r:$key")
                    keys.add(values[k])
                } else if (prefix != "xml" || key != "space") {
                    // A prefixed attribute is kept under its local name unless a plain one exists.
                    var exists = false
                    var q = 0
                    while (q < keys.size) {
                        if (keys[q] == key) exists = true
                        q += 2
                    }
                    if (!exists) {
                        keys.add(key)
                        keys.add(values[k])
                    }
                }
            }
        }
        val node = XmlNode(local, ns, if (keys.isEmpty()) NO_ATTRIBUTES else keys.toTypedArray())
        if (stack.isNotEmpty()) stack[stack.size - 1].node.addChild(node)
        return XmlFrame(node, marks)
    }
}
