package com.tbtechs.folioreader.reader

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.Bookmark
import com.tbtechs.folioreader.data.Copies
import com.tbtechs.folioreader.data.ScreenOrientation
import com.tbtechs.folioreader.data.Thumbnails
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.doc.PdfDocument
import com.tbtechs.folioreader.doc.renderThumbnail
import com.tbtechs.folioreader.folio
import com.tbtechs.folioreader.viewer.ReadingPosition
import com.tbtechs.folioreader.viewer.SearchableText
import com.tbtechs.folioreader.viewer.TextMatch
import com.tbtechs.folioreader.viewer.cleanText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ReaderState {
    data object Loading : ReaderState
    class NeedsPassword(val wrong: Boolean) : ReaderState
    class Ready(val document: Document) : ReaderState
    class Failed(val message: String) : ReaderState
}

/** What a search has found so far, in document order. */
data class SearchResults(
    val query: String = "",
    val matches: List<TextMatch> = emptyList(),
    val current: Int = -1,
    val running: Boolean = false,
    /** False when none of the pages searched so far had any text. */
    val sawText: Boolean = true,
) {
    val byPage: Map<Int, List<TextMatch>> by lazy { matches.groupBy { it.page } }
    val currentMatch: TextMatch? get() = matches.getOrNull(current)
}

private const val MAX_MATCHES = 5000

/** Holds the open document and what is being done with it, across screen changes. */
class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val library = application.folio.library
    val settings = application.folio.settings
    val entries get() = library.entries

    var state by mutableStateOf<ReaderState>(ReaderState.Loading)
        private set
    var name by mutableStateOf("")
        private set
    var search by mutableStateOf(SearchResults())
        private set

    val speaker = Speaker(application)

    /** The address we were given; the library is keyed on it. */
    private var requested: Uri? = null
    val key: String get() = requested?.toString().orEmpty()
    val isListed: Boolean get() = library.find(key) != null

    /** What was actually opened: the same address, or our private copy. */
    var source: Uri? = null
        private set
    var password: String? = null
        private set
    var size = -1L
        private set

    /** Where the person is, kept here so it survives the screen being rebuilt. */
    var position: ReadingPosition? = null

    private val main = Handler(Looper.getMainLooper())
    private var cleared = false
    private var searching: Job? = null

    private val document: Document? get() = (state as? ReaderState.Ready)?.document

    fun open(uri: Uri, givenName: String?) {
        if (requested != null) return
        requested = uri
        name = givenName.orEmpty()
        load(null)
    }

    fun unlock(attempt: String) {
        state = ReaderState.Loading
        load(attempt)
    }

    private class Outcome(
        val result: OpenResult, val source: Uri, val name: String, val size: Long, val position: ReadingPosition?,
    )

    private fun load(attempt: String?) {
        val uri = requested ?: return
        val given = name
        // A plain thread, not a coroutine: the document must reach us to be closed even if the
        // screen is left while it is still opening.
        Thread {
            val outcome = openNow(uri, given, attempt)
            main.post {
                val result = outcome.result
                if (cleared) {
                    if (result is OpenResult.Success) Thread { result.document.close() }.start()
                    return@post
                }
                name = outcome.name
                size = outcome.size
                source = outcome.source
                state = when (result) {
                    is OpenResult.Success -> {
                        password = attempt
                        position = position ?: outcome.position
                        ReaderState.Ready(result.document)
                    }
                    is OpenResult.PasswordRequired -> ReaderState.NeedsPassword(result.wrongPassword)
                    is OpenResult.Failure -> ReaderState.Failed(result.message)
                }
            }
        }.start()
    }

    private fun openNow(uri: Uri, given: String, attempt: String?): Outcome {
        val app = getApplication<Application>()
        val known = library.find(uri.toString())
        val (reported, reportedSize) = describeFile(app, uri)
        val shown = known?.name ?: given.ifBlank { reported }
        val bytes = if (reportedSize >= 0) reportedSize else known?.size ?: -1L

        var source = uri
        var result = DocumentOpener.open(app, uri, shown, attempt)
        if (result is OpenResult.Failure) {
            // The original may be gone or no longer ours to read; we may still have a copy.
            val copy = known?.copy?.let { Copies(app).file(it) }
            if (copy != null && copy.isFile) {
                source = Uri.fromFile(copy)
                result = DocumentOpener.open(app, source, shown, attempt)
            }
        }

        var start: ReadingPosition? = null
        if (result is OpenResult.Success) {
            val document = result.document
            try {
                val entry = library.opened(uri.toString(), shown, bytes, document.kind.name, document.pageCount)
                start = ReadingPosition(entry.page, entry.offset, entry.zoom)
                if (source == uri) keepAccess(uri, shown, bytes)
                savePreview(uri.toString(), document)
            } catch (e: RuntimeException) {
                // Keeping history is a convenience; never let it stop the file from opening.
                Log.w("Folio", "Could not record the file", e)
            }
        }
        return Outcome(result, source, shown, bytes, start)
    }

    /** Makes sure the file can be opened again from the list, later. */
    private fun keepAccess(uri: Uri, name: String, size: Long) {
        if (uri.scheme != "content") return
        val app = getApplication<Application>()
        val resolver = app.contentResolver
        if (resolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }) return
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            return
        } catch (e: SecurityException) {
            // Only addresses from the file picker can be kept; keep a small copy of others.
        }
        val copies = Copies(app)
        if (library.find(uri.toString())?.copy?.let { copies.file(it).isFile } == true) return
        val copy = copies.save(uri, name, size) ?: return
        library.update(uri.toString()) { it.copy(copy = copy) }
    }

    private fun savePreview(uri: String, document: Document) {
        // A preview of a locked document would give its first page away.
        if (document is PdfDocument && document.file.isEncrypted) return
        val previews = Thumbnails(getApplication<Application>())
        if (document.pageCount == 0 || previews.file(uri).isFile) return
        renderThumbnail(document, 0, 240)?.let { previews.save(uri, it) }
    }

    /** The orientation chosen for this file, or else the default from Settings. */
    val orientation: ScreenOrientation
        get() = library.find(key)?.orientation ?: settings.settings.value.orientation

    fun chooseOrientation(choice: ScreenOrientation) {
        library.update(key) { it.copy(orientation = choice) }
    }

    fun savePosition(now: ReadingPosition) {
        position = now
        if (document == null) return
        library.update(key) { it.copy(page = now.page, offset = now.offset, zoom = now.zoom) }
    }

    fun toggleBookmark(page: Int) {
        val open = document ?: return
        val address = key
        if (library.find(address)?.bookmarks?.any { it.page == page } == true) {
            removeBookmark(page)
            return
        }
        Thread {
            // Name the bookmark after the first line on the page.
            val label = cleanText(open.textPage(page)?.text.orEmpty())
                .lineSequence().map { it.trim() }.firstOrNull { it.length > 1 }?.take(60).orEmpty()
            library.update(address) { entry ->
                val marks = (entry.bookmarks + Bookmark(page, label)).distinctBy { it.page }.sortedBy { it.page }
                entry.copy(bookmarks = marks)
            }
        }.start()
    }

    fun removeBookmark(page: Int) {
        library.update(key) { entry -> entry.copy(bookmarks = entry.bookmarks.filter { it.page != page }) }
    }

    fun forgetFile() {
        library.remove(key)
    }

    /** Searches from [fromPage] to the end and then from the start, reporting as it goes. */
    fun search(typed: String, fromPage: Int) {
        searching?.cancel()
        val open = document ?: return
        val query = SearchableText.query(typed)
        if (query.isEmpty()) {
            search = SearchResults(typed)
            return
        }
        search = SearchResults(typed, running = true)
        searching = viewModelScope.launch(Dispatchers.Default) {
            delay(250) // Wait for a pause in typing.
            val found = ArrayList<TextMatch>()
            var first: TextMatch? = null
            var sawText = false
            var reported = SystemClock.uptimeMillis()
            val count = open.pageCount
            val start = fromPage.coerceIn(0, (count - 1).coerceAtLeast(0))
            for (step in 0 until count) {
                ensureActive()
                val page = (start + step) % count
                val text = open.textPage(page)?.text.orEmpty()
                if (text.isNotBlank()) sawText = true
                for (range in SearchableText.of(text).find(query, MAX_MATCHES - found.size)) {
                    val match = TextMatch(page, range.first, range.last + 1)
                    found.add(match)
                    if (first == null) first = match
                }
                val done = step == count - 1 || found.size >= MAX_MATCHES
                val now = SystemClock.uptimeMillis()
                if (done || now - reported > 300 || (first != null && found.size < 20)) {
                    reported = now
                    withContext(Dispatchers.Main.immediate) {
                        val sorted = found.sortedWith(compareBy<TextMatch> { it.page }.thenBy { it.start })
                        val keep = search.currentMatch ?: first
                        val index = if (keep == null) -1 else sorted.indexOf(keep)
                        search = SearchResults(typed, sorted, index, !done, sawText)
                    }
                }
                if (done) break
            }
        }
    }

    /** Moves to the next or previous match, wrapping around. */
    fun stepMatch(by: Int) {
        val count = search.matches.size
        if (count == 0) return
        search = search.copy(current = ((search.current + by) % count + count) % count)
    }

    fun endSearch() {
        searching?.cancel()
        search = SearchResults()
    }

    override fun onCleared() {
        cleared = true
        speaker.shutdown()
        val open = document ?: return
        // Closing waits for any page still being drawn, so do it away from the screen's thread.
        Thread { open.close() }.start()
    }
}
