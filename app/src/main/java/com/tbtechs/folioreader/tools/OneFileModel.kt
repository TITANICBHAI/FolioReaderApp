package com.tbtechs.folioreader.tools

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.doc.OpenResult
import com.tbtechs.folioreader.doc.renderThumbnail
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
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

private const val PREVIEW_WIDTH = 360

/** What the tools that work on one file share: choosing it, asking for its password, running and reporting. */
abstract class OneFileModel(application: Application) : AndroidViewModel(application) {
    protected val context: Application get() = getApplication()
    private var job: Job? = null
    private var opening: Job? = null

    private val sourceState = MutableStateFlow<Picked>(Picked.None)
    private val workState = MutableStateFlow<Work>(Work.Idle)

    val source: StateFlow<Picked> get() = sourceState
    val work: StateFlow<Work> get() = workState

    private val previewState = MutableStateFlow<Bitmap?>(null)

    /** The first page of the chosen file, drawn small; null while there is no picture of it. */
    val preview: StateFlow<Bitmap?> get() = previewState

    init {
        viewModelScope.launch {
            sourceState.collectLatest { source ->
                previewState.value = null
                if (source is Picked.Ready) previewState.value = withContext(Dispatchers.IO) { firstPage(source) }
            }
        }
    }

    private fun firstPage(source: Picked.Ready): Bitmap? {
        val opened = DocumentOpener.open(context, source.uri, source.name, source.password)
        if (opened !is OpenResult.Success) return null
        return opened.document.use { if (it.pageCount > 0) renderThumbnail(it, 0, PREVIEW_WIDTH) else null }
    }

    /**
     * What running the tool would give, kept up to date as the file and [choices] change. [tryOut] works it
     * out on a background thread and calls [check] often, which stops it when it is no longer wanted.
     */
    protected fun <C> estimating(choices: Flow<C>, tryOut: (Picked.Ready, C, check: () -> Unit) -> Estimate): StateFlow<Estimate> {
        val state = MutableStateFlow<Estimate>(Estimate.None)
        val worker = Dispatchers.IO.limitedParallelism(1)
        viewModelScope.launch {
            val idle = workState.map { it !is Work.Running }.distinctUntilChanged()
            combine(sourceState, choices, idle) { source, choice, free -> Triple(source, choice, free) }
                .collectLatest { (source, choice, free) ->
                    if (source !is Picked.Ready || !free) {
                        state.value = Estimate.None
                        return@collectLatest
                    }
                    state.value = Estimate.Working
                    delay(400)
                    state.value = withContext(worker) {
                        try {
                            tryOut(source, choice) { ensureActive() }
                        } catch (e: IOException) {
                            Estimate.None
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: RuntimeException) {
                            Estimate.None
                        } catch (e: OutOfMemoryError) {
                            Estimate.None
                        }
                    }
                }
        }
        return state
    }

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
        startWork { progress -> task(chosen, progress) }
    }

    /** Like [start], for work that needs no chosen file. */
    protected fun startWork(task: (Progress) -> Work) {
        if (workState.value is Work.Running) return
        workState.value = Work.Running(0, 0)
        job = viewModelScope.launch {
            try {
                workState.value = withContext(Dispatchers.IO) {
                    val progress = Progress(this, workState)
                    try {
                        val result = task(progress)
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
