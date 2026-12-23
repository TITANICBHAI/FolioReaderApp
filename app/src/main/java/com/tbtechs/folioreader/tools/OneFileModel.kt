package com.tbtechs.folioreader.tools

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** The file chosen for a tool that works on one file. */
sealed interface Picked {
    data object None : Picked

    data object Checking : Picked

    class Locked(val uri: Uri, val wrong: Boolean) : Picked

    class Ready(
        val uri: Uri,
        val name: String,
        val size: Long,
        val pages: Int,
        val password: String?,
        val encrypted: Boolean,
    ) : Picked {
        /** The name without its ending, to build the names of new files from. */
        val stem: String get() = name.substringBeforeLast('.').ifBlank { name }
    }

    class Refused(val message: String) : Picked
}

/** Lets running work say how far it is and find out whether it has been cancelled. */
class Progress(private val scope: CoroutineScope, private val state: MutableStateFlow<Work>) {
    val cancelled: Boolean get() = !scope.isActive

    fun stopIfCancelled() = scope.ensureActive()

    fun report(done: Int, total: Int) {
        if (scope.isActive) state.value = Work.Running(done, total)
    }
}

/** What the tools that work on one file share: choosing it, asking for its password, running and reporting. */
abstract class OneFileModel(application: Application) : AndroidViewModel(application) {
    protected val context: Application get() = getApplication()
    private var job: Job? = null
    private var opening: Job? = null

    private val sourceState = MutableStateFlow<Picked>(Picked.None)
    private val workState = MutableStateFlow<Work>(Work.Idle)

    val source: StateFlow<Picked> get() = sourceState
    val work: StateFlow<Work> get() = workState

    fun open(uri: Uri) {
        check(uri, null)
    }

    fun unlock(password: String) {
        val locked = sourceState.value as? Picked.Locked ?: return
        check(locked.uri, password)
    }

    /** Why this tool must leave [file] alone, or null if it may use it. */
    protected open fun refusal(file: PdfFile): String? = null

    /** Looks at the chosen file, on a background thread; a PDF unless a tool says otherwise. */
    protected open fun inspect(uri: Uri, password: String?): Picked {
        val (name, size) = describeFile(context, uri)
        return DocumentOpener.openPdf(context, uri, name, password).use { file ->
            val refused = refusal(file)
            if (refused != null) {
                Picked.Refused(refused)
            } else {
                Picked.Ready(uri, name, size, file.pageCount, password, file.isEncrypted)
            }
        }
    }

    private fun check(uri: Uri, password: String?) {
        opening?.cancel()
        sourceState.value = Picked.Checking
        opening = viewModelScope.launch {
            sourceState.value = withContext(Dispatchers.IO) {
                try {
                    inspect(uri, password)
                } catch (e: IOException) {
                    if (e is PdfException && e.needsPassword) {
                        Picked.Locked(uri, wrong = password != null)
                    } else {
                        Picked.Refused(DocumentOpener.explain(e))
                    }
                } catch (e: RuntimeException) {
                    Picked.Refused(DocumentOpener.explain(e))
                } catch (e: OutOfMemoryError) {
                    Picked.Refused(DocumentOpener.explain(e))
                }
            }
        }
    }

    /** Runs [task] on the chosen file in the background; what it returns, or how it failed, is shown. */
    protected fun start(task: (Picked.Ready, Progress) -> Work) {
        val chosen = sourceState.value as? Picked.Ready ?: return
        if (workState.value is Work.Running) return
        workState.value = Work.Running(0, 0)
        job = viewModelScope.launch {
            try {
                workState.value = withContext(Dispatchers.IO) {
                    val progress = Progress(this, workState)
                    try {
                        val result = task(chosen, progress)
                        progress.stopIfCancelled()
                        result
                    } catch (e: IOException) {
                        Work.Failed(DocumentOpener.explain(e))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RuntimeException) {
                        Work.Failed(DocumentOpener.explain(e))
                    } catch (e: OutOfMemoryError) {
                        Work.Failed(DocumentOpener.explain(e))
                    }
                }
            } catch (e: CancellationException) {
                workState.value = Work.Idle
                throw e
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    fun dismissWork() {
        if (workState.value !is Work.Running) workState.value = Work.Idle
    }

    fun reset() {
        if (workState.value is Work.Running) return
        opening?.cancel()
        sourceState.value = Picked.None
        workState.value = Work.Idle
        forget()
    }

    /** Drops settings that belong to the file that was chosen, such as a password. */
    protected open fun forget() {}

    /** Runs [work] with an empty folder for temporary files, which is cleared afterwards. */
    protected fun <T> withWorkFolder(name: String, work: (File) -> T): T {
        val folder = File(context.cacheDir, name).apply {
            deleteRecursively()
            mkdirs()
        }
        try {
            return work(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    /** Copies the finished [file] into Downloads/Folio. */
    protected fun publish(file: File, fileName: String, type: String = PDF_TYPE): SavedPdf =
        write(fileName, type) { out -> file.inputStream().use { it.copyTo(out) } }

    /** Makes a new file in Downloads/Folio from whatever [fill] writes; nothing stays behind if it fails. */
    protected fun write(
        fileName: String,
        type: String,
        folder: String? = null,
        fill: (java.io.OutputStream) -> Unit,
    ): SavedPdf {
        val output = PendingPdf.create(context, fileName, type, folder)
        try {
            output.openForWriting().use { descriptor ->
                ParcelFileDescriptor.AutoCloseOutputStream(descriptor.dup()).use(fill)
            }
            return output.commit()
        } catch (e: Throwable) {
            output.abandon()
            throw e
        }
    }
}
