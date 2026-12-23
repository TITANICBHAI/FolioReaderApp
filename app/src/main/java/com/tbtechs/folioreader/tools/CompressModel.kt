package com.tbtechs.folioreader.tools

import android.app.Application
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.doc.DocumentOpener
import com.tbtechs.folioreader.engine.PdfFile
import com.tbtechs.folioreader.engine.PdfShrink
import com.tbtechs.folioreader.pdfkit.CompressSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File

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

class CompressModel(application: Application) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(CompressChoice())
    val choice: StateFlow<CompressChoice> get() = choiceState

    fun change(update: (CompressChoice) -> CompressChoice) {
        choiceState.update(update)
    }

    override fun refusal(file: PdfFile): String? =
        if (file.canAssemble) null else "Its owner doesn’t allow this PDF to be changed."

    fun compress(fileName: String) {
        val settings = choiceState.value.settings
        start { chosen, progress ->
            withWorkFolder("compress") { folder ->
                val smaller = File(folder, "result.pdf")
                val report = DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    PdfShrink.shrink(
                        file, settings, folder, smaller,
                        progress = progress::report,
                        cancelled = { progress.cancelled },
                    )
                }
                progress.stopIfCancelled()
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
                    Work.Done(publish(smaller, fileName), note(before, after, chosen.encrypted))
                }
            }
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

    private companion object {
        /** Saving less than this is not worth a second copy of the file. */
        const val WORTHWHILE = 0.95
    }
}
