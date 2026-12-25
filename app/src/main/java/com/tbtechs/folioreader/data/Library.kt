package com.tbtechs.folioreader.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

data class Bookmark(val page: Int, val label: String = "")

/** A file the person has opened, with where they were in it. */
data class LibraryEntry(
    val uri: String,
    val name: String,
    val size: Long,
    val kind: String,
    val lastOpened: Long,
    val page: Int = 0,
    val offset: Float = 0f,
    val zoom: Float = 1f,
    val pageCount: Int = 0,
    val starred: Boolean = false,
    /** File name of a private copy, kept when the original cannot be reopened later. */
    val copy: String? = null,
    val bookmarks: List<Bookmark> = emptyList(),
    /** The screen orientation chosen for this file; null until the person chooses, which means the default. */
    val orientation: ScreenOrientation? = null,
) {
    /** Starred and bookmarked files are never pushed out by newer ones. */
    val pinned get() = starred || bookmarks.isNotEmpty()
}

private const val MAX_RECENT = 100
private const val MAX_PINNED = 400

/**
 * Recent files, stars, reading positions and bookmarks, in one small JSON file. The number of
 * entries is capped so that it never grows without bound.
 */
class Library(private val context: Context) {
    private val file = AtomicFile(File(context.filesDir, "library.json"))
    private val writer = Executors.newSingleThreadExecutor()
    private val state = MutableStateFlow(load())

    /** Most recently opened first. */
    val entries: StateFlow<List<LibraryEntry>> get() = state

    @Synchronized
    fun find(uri: String): LibraryEntry? = state.value.firstOrNull { it.uri == uri }

    /**
     * Records that a file was opened. The same file often arrives under a new address (shared
     * again from a chat app, say), so a matching name and size carries the old history over.
     */
    @Synchronized
    fun opened(uri: String, name: String, size: Long, kind: String, pageCount: Int): LibraryEntry {
        val previous = find(uri)
            ?: state.value.firstOrNull { size > 0 && it.size == size && it.name == name && it.kind == kind }
        val entry = (previous ?: LibraryEntry(uri, name, size, kind, 0)).copy(
            uri = uri, name = name, size = size, kind = kind,
            pageCount = pageCount, lastOpened = System.currentTimeMillis(),
        )
        val others = state.value.filter { it.uri != uri && it.uri != previous?.uri }
        if (previous != null && previous.uri != uri) {
            Thumbnails(context).rename(previous.uri, uri)
            release(previous.uri)
        }
        publish(listOf(entry) + others)
        return entry
    }

    @Synchronized
    fun update(uri: String, change: (LibraryEntry) -> LibraryEntry) {
        val current = state.value
        if (current.none { it.uri == uri }) return
        publish(current.map { if (it.uri == uri) change(it) else it })
    }

    @Synchronized
    fun remove(uri: String) {
        val gone = find(uri) ?: return
        publish(state.value.filter { it.uri != uri })
        forget(gone)
    }

    /** Clears the history but keeps starred and bookmarked files. */
    @Synchronized
    fun clearRecent() {
        val (kept, gone) = state.value.partition { it.pinned }
        publish(kept)
        gone.forEach(::forget)
    }

    private fun publish(entries: List<LibraryEntry>) {
        val sorted = entries.sortedByDescending { it.lastOpened }
        var recent = 0
        var pinned = 0
        val kept = ArrayList<LibraryEntry>(sorted.size)
        val dropped = ArrayList<LibraryEntry>()
        for (entry in sorted) {
            val keep = if (entry.pinned) ++pinned <= MAX_PINNED else ++recent <= MAX_RECENT
            if (keep) kept.add(entry) else dropped.add(entry)
        }
        state.value = kept
        dropped.forEach(::forget)
        writer.execute { save(kept) }
    }

    private fun forget(entry: LibraryEntry) {
        release(entry.uri)
        Thumbnails(context).delete(entry.uri)
        entry.copy?.let { Copies(context).delete(it) }
    }

    private fun release(uri: String) {
        try {
            context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (ignored: SecurityException) {
            // There was no lasting permission to give back.
        }
    }

    private fun load(): List<LibraryEntry> {
        val text = try {
            file.readFully().toString(Charsets.UTF_8)
        } catch (e: IOException) {
            return emptyList()
        }
        return try {
            val array = JSONObject(text).getJSONArray("files")
            List(array.length()) { fromJson(array.getJSONObject(it)) }
        } catch (e: JSONException) {
            Log.w("Folio", "The library file was unreadable; starting over", e)
            emptyList()
        }
    }

    private fun save(entries: List<LibraryEntry>) {
        val json = JSONObject().put("version", 1).put("files", JSONArray(entries.map(::toJson)))
        try {
            val stream = file.startWrite()
            try {
                stream.write(json.toString().toByteArray(Charsets.UTF_8))
                file.finishWrite(stream)
            } catch (e: IOException) {
                file.failWrite(stream)
                throw e
            }
        } catch (e: IOException) {
            Log.w("Folio", "Could not save the library", e)
        }
    }

    private fun toJson(entry: LibraryEntry) = JSONObject()
        .put("uri", entry.uri)
        .put("name", entry.name)
        .put("size", entry.size)
        .put("kind", entry.kind)
        .put("opened", entry.lastOpened)
        .put("page", entry.page)
        .put("offset", entry.offset.toDouble())
        .put("zoom", entry.zoom.toDouble())
        .put("pages", entry.pageCount)
        .put("starred", entry.starred)
        .putOpt("copy", entry.copy)
        .putOpt("orientation", entry.orientation?.name)
        .put("bookmarks", JSONArray(entry.bookmarks.map { JSONObject().put("page", it.page).put("label", it.label) }))

    private fun fromJson(json: JSONObject): LibraryEntry {
        val marks = json.optJSONArray("bookmarks")
        return LibraryEntry(
            uri = json.getString("uri"),
            name = json.getString("name"),
            size = json.optLong("size", -1),
            kind = json.optString("kind", "PDF"),
            lastOpened = json.optLong("opened"),
            page = json.optInt("page"),
            offset = json.optDouble("offset", 0.0).toFloat(),
            zoom = json.optDouble("zoom", 1.0).toFloat(),
            pageCount = json.optInt("pages"),
            starred = json.optBoolean("starred"),
            copy = if (json.has("copy")) json.getString("copy") else null,
            orientation = ScreenOrientation.of(json.optString("orientation")),
            bookmarks = if (marks == null) emptyList() else List(marks.length()) {
                val mark = marks.getJSONObject(it)
                Bookmark(mark.getInt("page"), mark.optString("label"))
            },
        )
    }
}
