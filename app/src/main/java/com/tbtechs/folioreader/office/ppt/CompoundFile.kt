package com.tbtechs.folioreader.office.ppt

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * The container of the old Office formats ("compound file"): a small file system inside a file.
 * Only the streams in its root are reached. Streams are read a piece at a time, so large ones
 * don't have to fit in memory.
 */
class CompoundFile private constructor(private val file: RandomAccessFile) : Closeable {
    private class Entry(val name: String, val type: Int, val left: Int, val right: Int, val child: Int, val start: Int, val size: Long)

    private val length = file.length()
    private var sectorSize = 512
    private var sectors = 0
    private var fat = IntArray(0)
    private var miniFat = IntArray(0)
    private var miniStream = IntArray(0)
    private var cutoff = 4096L
    private val streams = HashMap<String, Entry>()
    private val entries = ArrayList<Entry>()
    private val chains = HashMap<String, IntArray>()

    /** The names of the streams and storages in the folder being read, the root unless [enter] was called. */
    fun names(): Set<String> = streams.keys

    /** Makes the storage [name] the folder that names are looked up in. False when there is no such storage. */
    @Synchronized
    fun enter(name: String): Boolean {
        val storage = streams[name]?.takeIf { it.type == STORAGE } ?: return false
        streams.clear()
        chains.clear()
        collect(storage.child)
        return true
    }

    /** The length of the stream [name], or -1 when there is none. */
    fun size(name: String): Long = streams[name]?.takeIf { it.type == STREAM }?.size ?: -1L

    /** The whole stream [name], or null when there is none or it is longer than [limit]. */
    fun bytes(name: String, limit: Int): ByteArray? {
        val size = size(name)
        if (size < 0 || size > limit) return null
        return read(name, 0, size.toInt())
    }

    /** Up to [count] bytes of the stream [name] from [offset]; fewer at its end. */
    @Synchronized
    fun read(name: String, offset: Long, count: Int): ByteArray {
        val entry = streams[name]?.takeIf { it.type == STREAM } ?: return ByteArray(0)
        if (offset < 0 || offset >= entry.size || count <= 0) return ByteArray(0)
        val wanted = minOf(count.toLong(), entry.size - offset).toInt()
        val result = ByteArray(wanted)
        val small = entry.size < cutoff
        val unit = if (small) MINI_SECTOR else sectorSize
        val chain = chains.getOrPut(name) {
            chainOf(entry.start, if (small) miniFat else fat, ((entry.size + unit - 1) / unit).toInt())
        }
        var done = 0
        while (done < wanted) {
            val at = offset + done
            val index = (at / unit).toInt()
            if (index >= chain.size) throw IOException("The file is cut short")
            val inside = (at % unit).toInt()
            val step = minOf(unit - inside, wanted - done)
            val position = if (small) {
                // Small streams share one stream of their own, cut into smaller pieces.
                val mini = chain[index].toLong() * MINI_SECTOR
                val sector = (mini / sectorSize).toInt()
                if (sector >= miniStream.size) throw IOException("The file is cut short")
                offsetOf(miniStream[sector]) + mini % sectorSize
            } else {
                offsetOf(chain[index])
            }
            readAt(position + inside, result, done, step)
            done += step
        }
        return result
    }

    override fun close() = file.close()

    private fun offsetOf(sector: Int): Long = (sector + 1L) * sectorSize

    private fun readAt(position: Long, into: ByteArray, from: Int, count: Int) {
        if (position < 0 || position >= length) throw IOException("The file is cut short")
        file.seek(position)
        // The last sector of a file is sometimes not written out in full.
        val there = minOf(count.toLong(), length - position).toInt()
        file.readFully(into, from, there)
    }

    private fun sector(number: Int): ByteArray {
        if (number < 0 || number >= sectors) throw IOException("The file points outside itself")
        return ByteArray(sectorSize).also { readAt(offsetOf(number), it, 0, sectorSize) }
    }

    private fun chainOf(start: Int, table: IntArray, most: Int): IntArray {
        var next = start
        var result = IntArray(16)
        var count = 0
        while (next >= 0 && next < table.size && count < most) {
            if (count == result.size) result = result.copyOf(count * 2)
            result[count++] = next
            next = table[next]
        }
        return result.copyOf(count)
    }

    private fun load() {
        if (length < 512) throw IOException("Not a compound file")
        val header = ByteArray(512).also { readAt(0, it, 0, 512) }
        for ((i, byte) in SIGNATURE.withIndex()) if (header[i] != byte.toByte()) throw IOException("Not a compound file")
        val shift = u16(header, 0x1E)
        if (shift != 9 && shift != 12) throw IOException("Unknown sector size")
        sectorSize = 1 shl shift
        sectors = ((length - 1) / sectorSize).toInt()
        cutoff = u32(header, 0x38).toLong() and 0xFFFFFFFFL

        // Where the sectors of the allocation table are: 109 in the header, the rest in a chain of sectors.
        val fatCount = u32(header, 0x2C)
        if (fatCount < 0 || fatCount > sectors) throw IOException("Damaged allocation table")
        val where = IntArray(fatCount)
        var filled = 0
        while (filled < minOf(fatCount, HEADER_SLOTS)) {
            where[filled] = u32(header, 0x4C + filled * 4)
            filled++
        }
        var more = u32(header, 0x44)
        var steps = 0
        while (filled < fatCount && more >= 0 && steps++ <= sectors) {
            val block = sector(more)
            var i = 0
            while (i < sectorSize / 4 - 1 && filled < fatCount) where[filled++] = u32(block, i++ * 4)
            more = u32(block, sectorSize - 4)
        }
        val perSector = sectorSize / 4
        if (filled.toLong() * perSector > MAX_TABLE) throw IOException("The file is too large")
        fat = IntArray(filled * perSector)
        for (n in 0 until filled) {
            val block = sector(where[n])
            for (i in 0 until perSector) fat[n * perSector + i] = u32(block, i * 4)
        }

        val directory = chainOf(u32(header, 0x30), fat, sectors)
        entries.clear()
        for (number in directory) {
            val block = sector(number)
            var at = 0
            while (at + ENTRY <= sectorSize && entries.size < MAX_ENTRIES) {
                val chars = (u16(block, at + 64) / 2 - 1).coerceIn(0, 31)
                val name = String(block, at, chars * 2, Charsets.UTF_16LE)
                val low = u32(block, at + 120).toLong() and 0xFFFFFFFFL
                val high = if (shift == 12) u32(block, at + 124).toLong() and 0x7FFFFFFFL else 0L
                entries.add(
                    Entry(
                        name, block[at + 66].toInt(), u32(block, at + 68), u32(block, at + 72), u32(block, at + 76),
                        u32(block, at + 116), (high shl 32) or low,
                    ),
                )
                at += ENTRY
            }
        }
        val root = entries.firstOrNull() ?: throw IOException("The file has no directory")

        miniFat = chainOf(u32(header, 0x3C), fat, sectors).let { chain ->
            val table = IntArray(chain.size * perSector)
            for ((n, number) in chain.withIndex()) {
                val block = sector(number)
                for (i in 0 until perSector) table[n * perSector + i] = u32(block, i * 4)
            }
            table
        }
        miniStream = chainOf(root.start, fat, sectors)

        collect(root.child)
    }

    /** The children of a storage form a tree; walk it without recursion, and never twice over an entry. */
    private fun collect(first: Int) {
        val seen = HashSet<Int>()
        val waiting = ArrayList<Int>()
        waiting.add(first)
        while (waiting.isNotEmpty()) {
            val index = waiting.removeAt(waiting.size - 1)
            if (index < 0 || index >= entries.size || !seen.add(index)) continue
            val entry = entries[index]
            // A stream can't be longer than the file that holds it.
            if (entry.size in 0..length) streams[entry.name] = entry
            waiting.add(entry.left)
            waiting.add(entry.right)
        }
    }

    companion object {
        private val SIGNATURE = intArrayOf(0xD0, 0xCF, 0x11, 0xE0, 0xA1, 0xB1, 0x1A, 0xE1)
        private const val STORAGE = 1
        private const val STREAM = 2
        private const val MINI_SECTOR = 64
        private const val ENTRY = 128
        private const val HEADER_SLOTS = 109
        private const val MAX_ENTRIES = 100_000
        private const val MAX_TABLE = 4_000_000L

        fun open(file: File): CompoundFile {
            val access = RandomAccessFile(file, "r")
            try {
                return CompoundFile(access).also { it.load() }
            } catch (e: IOException) {
                access.close()
                throw e
            } catch (e: RuntimeException) {
                access.close()
                throw IOException("Damaged file", e)
            }
        }

        private fun u16(data: ByteArray, at: Int) = (data[at].toInt() and 0xFF) or (data[at + 1].toInt() and 0xFF shl 8)

        private fun u32(data: ByteArray, at: Int) = u16(data, at) or (u16(data, at + 2) shl 16)
    }
}
