package com.tbtechs.folioreader.office

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URLDecoder
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

class OpcException(message: String) : IOException(message)

/** One link from a part to another part or to an address outside the file. */
class Relationship(val id: String, val type: String, val target: String, val external: Boolean) {
    /** The last segment of the type address, such as "slide", "image" or "hyperlink". */
    val kind: String get() = type.substringAfterLast('/')
}

class Relationships(val all: List<Relationship>) {
    private val byId = HashMap<String, Relationship>()

    init {
        for (r in all) byId[r.id] = r
    }

    operator fun get(id: String?): Relationship? = if (id == null) null else byId[id]

    fun ofKind(kind: String): List<Relationship> = all.filter { it.kind == kind }

    fun first(kind: String): Relationship? = all.firstOrNull { it.kind == kind }

    companion object {
        val EMPTY = Relationships(emptyList())
    }
}

/**
 * An Office Open XML file (the zip that .pptx and .docx are). Parts are read one at a time with a
 * hard size limit on what is actually inflated, so a damaged or hostile file cannot use up memory.
 */
class OpcPackage private constructor(private val zip: ZipFile, private val index: Map<String, String>) : Closeable, PartSource {
    private val relationshipCache = HashMap<String, Relationships>()

    fun has(part: String): Boolean = find(part) != null

    /** The name the file really uses for [part], or null when it has no such part. */
    private fun find(part: String): String? {
        val key = normalize(part)
        index[key]?.let { return it }
        return try {
            index[URLDecoder.decode(key.replace("+", "%2B"), "UTF-8")]
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** The bytes of [part], or null if it does not exist. Fails when it is bigger than [limit]. */
    fun bytes(part: String, limit: Int = MAX_XML): ByteArray? {
        val name = find(part) ?: return null
        val entry = zip.getEntry(name) ?: return null
        if (entry.size > limit) throw OpcException("This file contains a part that is too large to open.")
        val out = ByteArrayOutputStream(if (entry.size in 1..limit.toLong()) entry.size.toInt() else 8192)
        zip.getInputStream(entry).use { input ->
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                if (total > limit) throw OpcException("This file contains a part that is too large to open.")
                out.write(buffer, 0, count)
            }
        }
        return out.toByteArray()
    }

    /** A fresh stream over [part]; used for pictures so they can be decoded without a full copy. */
    override fun stream(part: String): InputStream? {
        val name = find(part) ?: return null
        val entry = zip.getEntry(name) ?: return null
        return zip.getInputStream(entry)
    }

    /** The uncompressed size of [part] as the file states it, or -1. */
    override fun sizeOf(part: String): Long {
        val name = find(part) ?: return -1
        return zip.getEntry(name)?.size ?: -1
    }

    fun xml(part: String): XmlNode? {
        val data = bytes(part) ?: return null
        return Xml.parse(data)
    }

    /** The relationships declared by [part]; the package itself is the part named "". */
    @Synchronized
    fun relationships(part: String): Relationships {
        relationshipCache[part]?.let { return it }
        val name = normalize(part)
        val slash = name.lastIndexOf('/')
        val relsPart = if (name.isEmpty()) "_rels/.rels" else {
            val folder = if (slash >= 0) name.substring(0, slash + 1) else ""
            folder + "_rels/" + name.substring(slash + 1) + ".rels"
        }
        val result = try {
            val root = xml(relsPart)
            if (root == null) {
                Relationships.EMPTY
            } else {
                val list = ArrayList<Relationship>()
                for (node in root.all("Relationship")) {
                    val id = node.attr("Id") ?: continue
                    val type = node.attr("Type") ?: ""
                    val target = node.attr("Target") ?: continue
                    val external = node.attr("TargetMode").equals("External", ignoreCase = true)
                    list.add(Relationship(id, type, if (external) target else resolve(name, target), external))
                }
                Relationships(list)
            }
        } catch (e: XmlException) {
            Relationships.EMPTY
        }
        relationshipCache[part] = result
        return result
    }

    /** The part the package's own relationships name as its main document. */
    fun mainPart(): String? =
        relationships("").first("officeDocument")?.target?.takeIf { has(it) }
            ?: listOf("ppt/presentation.xml", "word/document.xml", "xl/workbook.xml").firstOrNull { has(it) }

    val entryCount: Int get() = index.size

    /** The names of all parts, in lower case with forward slashes (see [normalize]). */
    fun names(): Set<String> = index.keys

    override fun close() {
        try {
            zip.close()
        } catch (ignored: IOException) {
        }
    }

    companion object {
        const val MAX_XML = 24 * 1024 * 1024
        const val MAX_MEDIA = 64 * 1024 * 1024
        private const val MAX_ENTRIES = 30000

        fun open(file: File): OpcPackage {
            val zip = ZipFile(file)
            try {
                val index = HashMap<String, String>()
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry: ZipEntry = entries.nextElement()
                    if (entry.isDirectory) continue
                    if (index.size >= MAX_ENTRIES) throw OpcException("This file has too many parts.")
                    index[normalize(entry.name)] = entry.name
                }
                if (index.isEmpty()) throw OpcException("This file is empty.")
                return OpcPackage(zip, index)
            } catch (e: IOException) {
                zip.close()
                throw e
            } catch (e: RuntimeException) {
                zip.close()
                throw e
            }
        }

        /** Part names are not case sensitive and some writers use backslashes. */
        fun normalize(name: String): String {
            var n = name.replace('\\', '/')
            while (n.startsWith("/")) n = n.substring(1)
            return n.lowercase()
        }

        /** The part that [target] names when it appears in a relationship of [source]. */
        fun resolve(source: String, target: String): String {
            val t = target.replace('\\', '/')
            val base = if (t.startsWith("/")) "" else source.substringBeforeLast('/', "")
            val parts = ArrayList<String>()
            if (base.isNotEmpty()) parts.addAll(base.split('/'))
            for (segment in t.split('/')) {
                when (segment) {
                    "", "." -> {}
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts.add(segment)
                }
            }
            return parts.joinToString("/")
        }
    }
}
