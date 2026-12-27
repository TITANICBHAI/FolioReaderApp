package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.PdfDocument
import com.tbtechs.folioreader.doc.renderThumbnail
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt

/** One page of the file being edited: which page of the original it is, and how far it is turned. */
data class PageEntry(val source: Int, val turns: Int = 0)

sealed interface Stage {
    data object Empty : Stage
    data object Opening : Stage
    class Password(val wrong: Boolean) : Stage
    data object Editing : Stage
    class Failed(val message: String) : Stage
}

data class OrganizeState(
    val stage: Stage = Stage.Empty,
    val name: String = "",
    val pages: List<PageEntry> = emptyList(),
    val selected: Set<Int> = emptySet(),
    val canUndo: Boolean = false,
    val encrypted: Boolean = false,
    val message: String? = null,
    /** Pages are being added from somewhere else. */
    val adding: Boolean = false,
)

/**
 * Edits the page list of one PDF in memory. Nothing is written until the person saves, and then
 * only to a new file; the original is never touched.
 */
class OrganizeModel(application: Application) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()

    private var uri: Uri? = null
    private var password: String? = null
    private var document: PdfDocument? = null
    private val undoStack = ArrayDeque<List<PageEntry>>()

    /** How many pages the chosen file has; higher page numbers were added from elsewhere. */
    private var originalCount = 0

    /** A working copy that holds the chosen file's pages followed by the added ones. */
    private var combined: File? = null
    private var copies = 0
    private val folder get() = File(context.cacheDir, "organize")

    private val stateFlow = MutableStateFlow(OrganizeState())
    private val workState = MutableStateFlow<Work>(Work.Idle)

    val state: StateFlow<OrganizeState> get() = stateFlow
    val work: StateFlow<Work> get() = workState

    private val thumbnails = object : LruCache<Int, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
    }
    private val renderer: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1)

    fun choose(picked: Uri) {
        open(picked, null)
    }

    fun unlock(typed: String) {
        uri?.let { open(it, typed) }
    }

    private fun open(picked: Uri, typed: String?) {
        uri = picked
        stateFlow.update { it.copy(stage = Stage.Opening) }
        viewModelScope.launch {
            val (name, _) = withContext(Dispatchers.IO) { describeFile(context, picked) }
            val outcome: Any = withContext(Dispatchers.IO) {
                try {
                    DocumentOpener.openPdf(context, picked, name, typed)
                } catch (e: IOException) {
                    e
                } catch (e: RuntimeException) {
                    e
                } catch (e: OutOfMemoryError) {
                    e
                }
            }
            when {
                outcome is PdfFile && !outcome.canAssemble -> {
                    outcome.close()
                    fail("Its owner doesn’t allow rearranging the pages of this PDF.")
                }
                outcome is PdfFile -> begin(outcome, name, typed)
                outcome is PdfException && outcome.needsPassword ->
                    stateFlow.update { it.copy(stage = Stage.Password(wrong = typed != null)) }
                outcome is Throwable -> fail(DocumentOpener.explain(outcome))
            }
        }
    }

    private fun fail(message: String) {
        stateFlow.update { it.copy(stage = Stage.Failed(message)) }
    }

    private fun begin(file: PdfFile, name: String, typed: String?) {
        document?.close()
        document = PdfDocument(file)
        thumbnails.evictAll()
        undoStack.clear()
        password = typed
        originalCount = file.pageCount
        dropCopies()
        stateFlow.value = OrganizeState(
            stage = Stage.Editing,
            name = name,
            pages = List(file.pageCount) { PageEntry(it) },
            encrypted = file.isEncrypted,
        )
    }

    /** Width over height of an original page, for laying out the grid. */
    fun aspect(source: Int): Float {
        val doc = document ?: return 0.75f
        if (source !in 0 until doc.pageCount) return 0.75f
        val ratio = doc.pageWidth(source) / doc.pageHeight(source)
        return if (ratio.isFinite() && ratio > 0f) ratio else 0.75f
    }

    fun cached(source: Int): Bitmap? = thumbnails.get(source)

    suspend fun thumbnail(source: Int): Bitmap? {
        thumbnails.get(source)?.let { return it }
        return withContext(renderer) {
            val doc = document ?: return@withContext null
            if (source !in 0 until doc.pageCount) return@withContext null
            renderThumbnail(doc, source, 240)?.also { thumbnails.put(source, it) }
        }
    }

    // ---- selection ----

    fun toggle(source: Int) {
        stateFlow.update { it.copy(selected = if (source in it.selected) it.selected - source else it.selected + source) }
    }

    fun selectAll() {
        stateFlow.update { s -> s.copy(selected = s.pages.mapTo(HashSet()) { it.source }) }
    }

    fun selectNone() {
        stateFlow.update { it.copy(selected = emptySet()) }
    }

    // ---- changes ----

    private fun edit(change: (List<PageEntry>) -> List<PageEntry>) {
        val s = stateFlow.value
        val next = change(s.pages)
        if (next == s.pages) return
        undoStack.addLast(s.pages)
        if (undoStack.size > MAX_UNDO) undoStack.removeFirst()
        stateFlow.value = s.copy(pages = next, canUndo = true)
    }

    fun rotate(quarterTurns: Int) {
        val chosen = stateFlow.value.selected
        if (chosen.isEmpty()) return
        edit { pages -> pages.map { if (it.source in chosen) it.copy(turns = (it.turns + quarterTurns + 4) and 3) else it } }
    }

    fun delete() {
        val s = stateFlow.value
        if (s.selected.isEmpty()) return
        if (s.selected.size >= s.pages.size) {
            stateFlow.update { it.copy(message = "A PDF needs at least one page.") }
            return
        }
        edit { pages -> pages.filter { it.source !in s.selected } }
        stateFlow.update { it.copy(selected = emptySet()) }
    }

    /** Moves the selected pages one place earlier or later, as a group. */
    fun move(by: Int) {
        val chosen = stateFlow.value.selected
        if (chosen.isEmpty()) return
        edit { pages ->
            val list = pages.toMutableList()
            if (by < 0) {
                for (i in 1 until list.size) {
                    if (list[i].source in chosen && list[i - 1].source !in chosen) {
                        val other = list[i - 1]
                        list[i - 1] = list[i]
                        list[i] = other
                    }
                }
            } else {
                for (i in list.size - 2 downTo 0) {
                    if (list[i].source in chosen && list[i + 1].source !in chosen) {
                        val other = list[i + 1]
                        list[i + 1] = list[i]
                        list[i] = other
                    }
                }
            }
            list
        }
    }

    /** Puts the selected pages together so that the first of them becomes page [position]. */
    fun moveTo(position: Int) {
        val chosen = stateFlow.value.selected
        if (chosen.isEmpty()) return
        edit { pages ->
            val moving = pages.filter { it.source in chosen }
            val rest = pages.filter { it.source !in chosen }
            val at = (position - 1).coerceIn(0, rest.size)
            rest.subList(0, at) + moving + rest.subList(at, rest.size)
        }
    }

    fun undo() {
        val last = undoStack.removeLastOrNull() ?: return
        stateFlow.update { s ->
            s.copy(
                pages = last, canUndo = undoStack.isNotEmpty(),
                selected = s.selected.filterTo(HashSet()) { chosen -> last.any { it.source == chosen } },
            )
        }
    }

    fun messageShown() {
        stateFlow.update { it.copy(message = null) }
    }

    // ---- adding pages ----

    /** Adds every page of another PDF. */
    fun addPdf(other: Uri) = addPages {
        val (name, _) = describeFile(context, other)
        val more = try {
            DocumentOpener.openPdf(context, other, name, null)
        } catch (e: PdfException) {
            if (!e.needsPassword) throw e
            throw CannotAdd("That PDF has a password. Take it off first with Remove password.")
        }
        if (!more.canAssemble) {
            more.close()
            throw CannotAdd("Its owner doesn’t allow taking pages from that PDF.")
        }
        more
    }

    /** Adds a picture as a page of its own shape. */
    fun addPicture(picture: Uri) = addPages { scratch ->
        val (name, size) = describeFile(context, picture)
        PicturePdf.convert(
            context, listOf(Picture(0, picture, name, size)),
            ImageOptions(PageSize.PICTURE, Margin.NONE, Quality.HIGH),
            { writable(scratch) }, memoryBudget(context), shouldStop = { false }, onProgress = {},
        )
        openFile(scratch)
    }

    /** Adds an empty page as large as the one it follows. */
    fun addBlank() {
        val s = stateFlow.value
        val beside = s.pages.getOrNull(insertionPoint(s) - 1) ?: return
        val doc = document ?: return
        var width = doc.pageWidth(beside.source)
        var height = doc.pageHeight(beside.source)
        if (beside.turns % 2 != 0) width = height.also { height = width }
        addPages { scratch ->
            val blank = android.graphics.pdf.PdfDocument()
            try {
                val info = android.graphics.pdf.PdfDocument.PageInfo.Builder(
                    width.roundToInt().coerceAtLeast(1), height.roundToInt().coerceAtLeast(1), 1,
                ).create()
                blank.finishPage(blank.startPage(info))
                scratch.outputStream().use { blank.writeTo(it) }
            } finally {
                blank.close()
            }
            openFile(scratch)
        }
    }

    private class CannotAdd(message: String) : IOException(message)

    private class Joined(val file: File, val document: PdfFile, val added: Int)

    private fun writable(file: File) = ParcelFileDescriptor.open(
        file,
        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE,
    )

    private fun openFile(file: File): PdfFile = DocumentOpener.openPdf(context, Uri.fromFile(file), file.name, null)

    /** New pages go after the last selected one, or at the end when none is selected. */
    private fun insertionPoint(s: OrganizeState): Int {
        val last = s.pages.indexOfLast { it.source in s.selected }
        return if (last < 0) s.pages.size else last + 1
    }

    /** Joins the PDF that [addition] opens onto the working copy, then puts its pages into the list. */
    private fun addPages(addition: (scratch: File) -> PdfFile) {
        val picked = uri ?: return
        val s = stateFlow.value
        if (s.stage != Stage.Editing || s.adding || workState.value is Work.Running) return
        val before = combined
        val typed = password
        stateFlow.update { it.copy(adding = true) }
        viewModelScope.launch {
            val outcome: Any = withContext(Dispatchers.IO) {
                val scratch = File(folder.apply { mkdirs() }, "addition.pdf")
                val next = File(folder, "copy-${++copies}.pdf")
                try {
                    val added = addition(scratch).use { more ->
                        // A fresh handle: joining changes the document it works on.
                        val base = if (before == null) {
                            DocumentOpener.openPdf(context, picked, s.name, typed)
                        } else {
                            openFile(before)
                        }
                        base.use { writable(next).use { out -> PdfTools.append(base, more, out) } }
                        more.pageCount
                    }
                    Joined(next, openFile(next), added)
                } catch (e: CannotAdd) {
                    next.delete()
                    e.message.orEmpty()
                } catch (e: IOException) {
                    next.delete()
                    DocumentOpener.explain(e)
                } catch (e: RuntimeException) {
                    next.delete()
                    DocumentOpener.explain(e)
                } catch (e: OutOfMemoryError) {
                    next.delete()
                    DocumentOpener.explain(e)
                } finally {
                    scratch.delete()
                }
            }
            if (outcome is Joined) {
                // On the thread that draws thumbnails, so that none is being drawn from the document that closes.
                withContext(renderer) {
                    document?.close()
                    document = PdfDocument(outcome.document)
                }
                val old = outcome.document.pageCount - outcome.added
                before?.delete()
                combined = outcome.file
                val entries = List(outcome.added) { PageEntry(old + it) }
                val at = insertionPoint(stateFlow.value)
                edit { pages -> pages.subList(0, at) + entries + pages.subList(at, pages.size) }
                stateFlow.update {
                    it.copy(
                        adding = false, selected = entries.mapTo(HashSet()) { entry -> entry.source },
                        message = "Added ${countOf(outcome.added, "page")} at page ${at + 1}.",
                    )
                }
            } else {
                stateFlow.update { it.copy(adding = false, message = outcome as String) }
            }
        }
    }

    private fun dropCopies() {
        combined = null
        folder.deleteRecursively()
    }

    // ---- saving ----

    fun save(fileName: String, onlySelected: Boolean) {
        val s = stateFlow.value
        val picked = uri ?: return
        val chosen = if (onlySelected) s.pages.filter { it.source in s.selected } else s.pages
        if (chosen.isEmpty() || s.adding || workState.value is Work.Running) return
        val typed = password
        // The working copy is only needed when pages from elsewhere are among those being saved.
        val joined = combined?.takeIf { chosen.any { it.source >= originalCount } }
        workState.value = Work.Running(0, 0)
        viewModelScope.launch {
            workState.value = withContext(Dispatchers.IO) {
                var file: PdfFile? = null
                val output = try {
                    PendingPdf.create(context, fileName)
                } catch (e: IOException) {
                    return@withContext Work.Failed(DocumentOpener.explain(e))
                }
                try {
                    // A fresh handle: writing changes the document it works on.
                    val source = if (joined == null) DocumentOpener.openPdf(context, picked, s.name, typed) else openFile(joined)
                    file = source
                    val order = IntArray(chosen.size) { chosen[it].source }
                    val turns = IntArray(chosen.size) { chosen[it].turns }
                    // The working copy has no password even when the chosen file has one.
                    output.openForWriting().use { PdfTools.organize(source, order, turns, it, forceNew = source.isEncrypted) }
                    Work.Done(output.commit())
                } catch (e: IOException) {
                    output.abandon()
                    Work.Failed(DocumentOpener.explain(e))
                } catch (e: RuntimeException) {
                    output.abandon()
                    Work.Failed(DocumentOpener.explain(e))
                } catch (e: OutOfMemoryError) {
                    output.abandon()
                    Work.Failed(DocumentOpener.explain(e))
                } finally {
                    file?.close()
                }
            }
        }
    }

    fun dismissWork() {
        if (workState.value !is Work.Running) workState.value = Work.Idle
    }

    fun reset() {
        if (workState.value is Work.Running) return
        document?.close()
        document = null
        uri = null
        password = null
        undoStack.clear()
        thumbnails.evictAll()
        dropCopies()
        stateFlow.value = OrganizeState()
        workState.value = Work.Idle
    }

    override fun onCleared() {
        document?.close()
        document = null
        dropCopies()
    }

    private companion object {
        const val MAX_UNDO = 30
    }
}
