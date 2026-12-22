package com.tbtechs.folioreader.tools

import android.app.Application
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tbtechs.folioreader.data.describeFile
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfException
import com.tbtechs.folioreader.engine.PdfShrink
import com.tbtechs.folioreader.pdfkit.CompressSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException

/** How hard to compress. [settings] is null for the person's own choice of quality and resolution. */
enum class Strength(val label: String, val settings: CompressSettings?, val explanation: String) {
    LIGHT("Light", CompressSettings.LIGHT, "Pictures stay sharp even when zoomed in. Smallest saving."),
    BALANCED("Medium", CompressSettings.BALANCED, "Good for reading on screen and ordinary printing."),
    STRONG("Strong", CompressSettings.STRONG, "Smallest file. Pictures look soft when zoomed in."),
    CUSTOM("Custom", null, "Choose the picture quality and resolution yourself."),
}

data class CompressChoice(
    val strength: Strength = Strength.BALANCED,
    val quality: Int = CompressSettings.BALANCED.quality,
    val dpi: Int = CompressSettings.BALANCED.dpi,
) {
    val settings: CompressSettings get() = strength.settings ?: CompressSettings(quality, dpi)

    companion object {
        val QUALITIES = 10..95
        val RESOLUTIONS = 72..300
    }
}

/** The PDF chosen for compressing. */
sealed interface CompressSource {
    data object None : CompressSource

    data object Checking : CompressSource

    class Locked(val uri: Uri, val wrong: Boolean) : CompressSource

    class Ready(
        val uri: Uri,
        val name: String,
        val size: Long,
        val pages: Int,
        val password: String?,
        val encrypted: Boolean,
    ) : CompressSource

    class Refused(val message: String) : CompressSource
}

class CompressModel(application: Application) : AndroidViewModel(application) {
    private val context get() = getApplication<Application>()
    private var job: Job? = null
    private var opening: Job? = null

    private val sourceState = MutableStateFlow<CompressSource>(CompressSource.None)
    private val choiceState = MutableStateFlow(CompressChoice())
    private val workState = MutableStateFlow<Work>(Work.Idle)

    val source: StateFlow<CompressSource> get() = sourceState
    val choice: StateFlow<CompressChoice> get() = choiceState
    val work: StateFlow<Work> get() = workState

    fun change(update: (CompressChoice) -> CompressChoice) {
        choiceState.update(update)
    }

    fun open(uri: Uri) {
        check(uri, null)
    }

    fun unlock(password: String) {
        val locked = sourceState.value as? CompressSource.Locked ?: return
        check(locked.uri, password)
    }

    private fun check(uri: Uri, password: String?) {
        opening?.cancel()
        sourceState.value = CompressSource.Checking
        opening = viewModelScope.launch {
            sourceState.value = withContext(Dispatchers.IO) {
                try {
                    val (name, size) = describeFile(context, uri)
                    DocumentOpener.openPdf(context, uri, name, password).use { file ->
                        if (file.canAssemble) {
                            CompressSource.Ready(uri, name, size, file.pageCount, password, file.isEncrypted)
                        } else {
                            CompressSource.Refused("Its owner doesn’t allow this PDF to be changed.")
                        }
                    }
                } catch (e: IOException) {
                    if (e is PdfException && e.needsPassword) {
                        CompressSource.Locked(uri, wrong = password != null)
                    } else {
                        CompressSource.Refused(DocumentOpener.explain(e))
                    }
                } catch (e: RuntimeException) {
                    CompressSource.Refused(DocumentOpener.explain(e))
                } catch (e: OutOfMemoryError) {
                    CompressSource.Refused(DocumentOpener.explain(e))
                }
            }
        }
    }

    fun compress(fileName: String) {
        val chosen = sourceState.value as? CompressSource.Ready ?: return
        if (workState.value is Work.Running) return
        val settings = choiceState.value.settings
        workState.value = Work.Running(0, 0)
        job = viewModelScope.launch {
            try {
                workState.value = withContext(Dispatchers.IO) {
                    val folder = File(context.cacheDir, "compress").apply { mkdirs() }
                    val smaller = File(folder, "result.pdf")
                    try {
                        val report = DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                            PdfShrink.shrink(
                                file, settings, folder, smaller,
                                progress = { done, total -> if (isActive) workState.value = Work.Running(done, total) },
                                cancelled = { !isActive },
                            )
                        }
                        ensureActive()
                        val before = chosen.size
                        val after = smaller.length()
                        if (report == null) {
                            Work.Idle
                        } else if (before > 0 && after >= before * WORTHWHILE) {
                            Work.Unchanged(
                                "This PDF is already compact, so nothing was saved. " +
                                    if (report.pictures == 0) "It has no pictures to make smaller."
                                    else "A stronger setting may still make it smaller.",
                            )
                        } else {
                            val saved = publish(smaller, fileName)
                            Work.Done(saved, note(before, after, chosen.encrypted))
                        }
                    } catch (e: IOException) {
                        Work.Failed(DocumentOpener.explain(e))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: RuntimeException) {
                        Work.Failed(DocumentOpener.explain(e))
                    } catch (e: OutOfMemoryError) {
                        Work.Failed(DocumentOpener.explain(e))
                    } finally {
                        smaller.delete()
                    }
                }
            } catch (e: CancellationException) {
                workState.value = Work.Idle
                throw e
            }
        }
    }

    private fun publish(file: File, fileName: String): SavedPdf {
        val output = PendingPdf.create(context, fileName)
        try {
            output.openForWriting().use { descriptor ->
                ParcelFileDescriptor.AutoCloseOutputStream(descriptor.dup()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                }
            }
            return output.commit()
        } catch (e: Throwable) {
            output.abandon()
            throw e
        }
    }

    private fun note(before: Long, after: Long, encrypted: Boolean): String {
        val saving = if (before > 0) {
            val percent = ((before - after) * 100 / before).toInt()
            "${formatSize(before)} became ${formatSize(after)}, $percent% smaller."
        } else {
            "The new file is ${formatSize(after)}."
        }
        return if (encrypted) "$saving The new file has no password." else saving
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
        sourceState.value = CompressSource.None
        workState.value = Work.Idle
    }

    private companion object {
        /** Saving less than this is not worth a second copy of the file. */
        const val WORTHWHILE = 0.95
    }
}
