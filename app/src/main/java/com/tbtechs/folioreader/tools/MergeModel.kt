package com.tbtechs.folioreader.tools

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** What a tool is doing, shown over the screen. */
sealed interface Work {
    data object Idle : Work

    /** [total] is 0 when the work cannot say how far along it is. */
    class Running(val done: Int, val total: Int) : Work

    class Done(val saved: SavedPdf, val note: String? = null) : Work

    /** Several files at once, all in [folder] inside Downloads. */
    class SavedMany(val count: Int, val folder: String, val note: String? = null) : Work

    class Failed(val message: String) : Work

    /** The work finished and there was nothing worth saving. */
    class Unchanged(val message: String) : Work
}

data class MergeItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    /** -1 while the file is still being checked. */
    val pages: Int = -1,
    val password: String? = null,
    val encrypted: Boolean = false,
    val locked: Boolean = false,
    val wrongPassword: Boolean = false,
    val problem: String? = null,
) {
    val ready get() = pages > 0 && !locked && problem == null
}

class MergeModel(application: Application) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()
    private var nextId = 1L

    private val itemState = MutableStateFlow<List<MergeItem>>(emptyList())
    private val workState = MutableStateFlow<Work>(Work.Idle)

    val items: StateFlow<List<MergeItem>> get() = itemState
    val work: StateFlow<Work> get() = workState

    val budget: Long by lazy { memoryBudget(context) }

    fun add(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            for (uri in uris) {
                val (name, size) = withContext(Dispatchers.IO) { describeFile(context, uri) }
                val item = MergeItem(nextId++, uri, name, size)
                itemState.update { it + item }
                inspect(item.id, null)
            }
        }
    }

    fun unlock(id: Long, password: String) {
        viewModelScope.launch { inspect(id, password) }
    }

    private suspend fun inspect(id: Long, password: String?) {
        val item = itemState.value.firstOrNull { it.id == id } ?: return
        val checked = withContext(Dispatchers.IO) { check(item, password) }
        itemState.update { list -> list.map { if (it.id == id) checked else it } }
    }

    private fun check(item: MergeItem, password: String?): MergeItem = try {
        DocumentOpener.openPdf(context, item.uri, item.name, password).use { file ->
            if (file.canAssemble) {
                item.copy(
                    pages = file.pageCount, password = password, encrypted = file.isEncrypted,
                    locked = false, wrongPassword = false, problem = null,
                )
            } else {
                item.copy(pages = file.pageCount, problem = "Its owner doesn’t allow copying pages out of this PDF.")
            }
        }
    } catch (e: IOException) {
        if (e is PdfException && e.needsPassword) {
            item.copy(locked = true, wrongPassword = password != null, problem = null)
        } else {
            item.copy(problem = DocumentOpener.explain(e))
        }
    } catch (e: RuntimeException) {
        item.copy(problem = DocumentOpener.explain(e))
    } catch (e: OutOfMemoryError) {
        item.copy(problem = DocumentOpener.explain(e))
    }

    fun move(id: Long, by: Int) {
        itemState.update { list ->
            val from = list.indexOfFirst { it.id == id }
            val to = from + by
            if (from < 0 || to !in list.indices) {
                list
            } else {
                list.toMutableList().also { it.add(to, it.removeAt(from)) }
            }
        }
    }

    fun remove(id: Long) {
        itemState.update { list -> list.filterNot { it.id == id } }
    }

    fun merge(fileName: String) {
        val list = itemState.value
        if (workState.value is Work.Running || list.size < 2 || !list.all { it.ready }) return
        workState.value = Work.Running(0, 0)
        viewModelScope.launch {
            workState.value = withContext(Dispatchers.IO) {
                try {
                    Work.Done(runMerge(list, fileName))
                } catch (e: IOException) {
                    Work.Failed(DocumentOpener.explain(e))
                } catch (e: RuntimeException) {
                    Work.Failed(DocumentOpener.explain(e))
                } catch (e: OutOfMemoryError) {
                    Work.Failed(DocumentOpener.explain(e))
                }
            }
        }
    }

    private fun runMerge(list: List<MergeItem>, fileName: String): SavedPdf {
        val files = ArrayList<PdfFile>()
        val output = PendingPdf.create(context, fileName)
        try {
            for (item in list) files += DocumentOpener.openPdf(context, item.uri, item.name, item.password)
            output.openForWriting().use { PdfTools.merge(files, it) }
            return output.commit()
        } catch (e: Throwable) {
            output.abandon()
            throw e
        } finally {
            files.forEach { it.close() }
        }
    }

    /** Closes a result or an error message and keeps the list. */
    fun dismissWork() {
        if (workState.value !is Work.Running) workState.value = Work.Idle
    }

    /** Forgets everything, ready for a new job. */
    fun reset() {
        if (workState.value is Work.Running) return
        itemState.value = emptyList()
        workState.value = Work.Idle
    }
}
