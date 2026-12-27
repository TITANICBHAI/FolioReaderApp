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

/** How hard to compress. [settings] is null when the numbers come from the person or from a target size. */
enum class Strength(val label: String, val settings: CompressSettings?, val explanation: String) {
    LIGHT("Light", CompressSettings.LIGHT, "Pictures stay sharp even when zoomed in. Smallest saving."),
    BALANCED("Medium", CompressSettings.BALANCED, "Good for reading on screen and ordinary printing."),
    STRONG("Strong", CompressSettings.STRONG, "Smallest file. Pictures look soft when zoomed in."),
    TARGET("Size", null, "Folio picks the best quality that fits under the size you type."),
    CUSTOM("Custom", null, "Choose the picture quality and resolution yourself."),
}

data class CompressChoice(
    val strength: Strength = Strength.BALANCED,
    val quality: Int = CompressSettings.BALANCED.quality,
    val dpi: Int = CompressSettings.BALANCED.dpi,
    /** The size to get under, as typed. */
    val target: String = "",
    val inMegabytes: Boolean = true,
) {
    val settings: CompressSettings get() = strength.settings ?: CompressSettings(quality, dpi)

    val targetBytes: Long? get() = bytesOf(target, inMegabytes)

    val ready: Boolean get() = strength != Strength.TARGET || targetBytes != null

    companion object {
        val QUALITIES = 10..95
        val RESOLUTIONS = 72..300

        /** What "Size" chooses from, gentlest first. */
        val LADDER = listOf(
            90 to 300, 85 to 220, 80 to 180, 70 to 150, 60 to 125, 50 to 100, 40 to 85, 30 to 72, 20 to 60, 12 to 50,
        ).map { CompressSettings(it.first, it.second) }
    }
}

/** A size typed in kilobytes or megabytes, in bytes; null when it isn't a size above zero. */
internal fun bytesOf(typed: String, inMegabytes: Boolean): Long? {
    val number = typed.replace(',', '.').toDoubleOrNull() ?: return null
    val bytes = (number * if (inMegabytes) 1024.0 * 1024.0 else 1024.0).toLong()
    return bytes.takeIf { it > 0 }
}

class CompressModel(application: Application) : OneFileModel(application) {
    private val choiceState = MutableStateFlow(CompressChoice())
    val choice: StateFlow<CompressChoice> get() = choiceState

    /** The chosen file without its password, kept so that each estimate doesn't make it again. */
    private var plain: File? = null
    private var plainOf: Picked.Ready? = null

    val estimate: StateFlow<Estimate> = estimating(choiceState) { chosen, wanted, check ->
        val copy = unlockedCopy(chosen)
        val cancelled = {
            check()
            false
        }
        fun predict(settings: CompressSettings) = PdfShrink.estimate(copy, settings, cancelled) ?: copy.length()
        when {
            !wanted.ready -> Estimate.None
            wanted.strength == Strength.TARGET -> {
                val target = wanted.targetBytes!!
                val ladder = CompressChoice.LADDER
                val predicted = HashMap<Int, Long>()
                val rung = PictureSizing.gentlestWithin(ladder.size, target) { at ->
                    predicted.getOrPut(at) { predict(ladder[at]) }
                }
                val size = predicted.getOrPut(rung) { predict(ladder[rung]) }
                val notes = if (size > target) {
                    listOf("It may not get under that: ${formatSize(size)} looks like the smallest.")
                } else {
                    emptyList()
                }
                Estimate.Size(size, true, 0, 0, notes)
            }
            else -> Estimate.Size(predict(wanted.settings), true, 0, 0, emptyList())
        }
    }

    private fun unlockedCopy(chosen: Picked.Ready): File {
        val kept = plain
        if (plainOf === chosen && kept != null && kept.exists()) return kept
        val folder = File(context.cacheDir, "estimate").apply { mkdirs() }
        val copy = File(folder, "plain.pdf")
        plainOf = null
        DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { PdfShrink.unlocked(it, copy) }
        plain = copy
        plainOf = chosen
        return copy
    }

    private fun dropCopy() {
        plain?.delete()
        plain = null
        plainOf = null
    }

    override fun forget() {
        dropCopy()
    }

    override fun onCleared() {
        dropCopy()
    }

    fun change(update: (CompressChoice) -> CompressChoice) {
        choiceState.update(update)
    }

    override fun refusal(file: PdfFile): String? =
        if (file.canAssemble) null else "Its owner doesn’t allow this PDF to be changed."

    fun compress(fileName: String) {
        val wanted = choiceState.value
        if (!wanted.ready) return
        start { chosen, progress ->
            val target = if (wanted.strength == Strength.TARGET) wanted.targetBytes else null
            if (target != null && chosen.size in 1..target) {
                return@start Work.Unchanged("This PDF is already under that size, so nothing was saved.")
            }
            withWorkFolder("compress") { folder ->
                val smaller = File(folder, "result.pdf")
                val report = DocumentOpener.openPdf(context, chosen.uri, chosen.name, chosen.password).use { file ->
                    fun shrink(settings: CompressSettings) = PdfShrink.shrink(
                        file, settings, folder, smaller,
                        progress = progress::report,
                        cancelled = { progress.cancelled },
                    )
                    if (target == null) {
                        shrink(wanted.settings)
                    } else {
                        // Start where the estimate says, then go harsher for as long as the real file is too big.
                        val copy = File(folder, "unlocked.pdf")
                        PdfShrink.unlocked(file, copy)
                        val ladder = CompressChoice.LADDER
                        var rung = PictureSizing.gentlestWithin(ladder.size, target) { at ->
                            PdfShrink.estimate(copy, ladder[at]) { progress.cancelled } ?: copy.length()
                        }
                        copy.delete()
                        var made = shrink(ladder[rung])
                        while (made != null && smaller.length() > target && rung < ladder.lastIndex) {
                            made = shrink(ladder[++rung])
                        }
                        made
                    }
                }
                progress.stopIfCancelled()
                val before = chosen.size
                val after = smaller.length()
                if (report == null) {
                    Work.Idle
                } else if (target != null && after > target) {
                    Work.Unchanged(
                        "This PDF can’t be made that small. The smallest it gets is ${formatSize(after)}, " +
                            "so nothing was saved.",
                    )
                } else if (target == null && before > 0 && after >= before * WORTHWHILE) {
                    Work.Unchanged(
                        "This PDF is already compact, so nothing was saved. " +
                            if (report.pictures == 0) "It has no pictures to make smaller."
                            else "A stronger setting may still make it smaller.",
                    )
                } else {
                    Work.Done(publish(smaller, fileName), savingNote(before, after) + if (chosen.encrypted) " The new file has no password." else "")
                }
            }
        }
    }

    private companion object {
        /** Saving less than this is not worth a second copy of the file. */
        const val WORTHWHILE = 0.95
    }
}

/** How much smaller a file got, in words. */
internal fun savingNote(before: Long, after: Long): String = if (before > 0) {
    val percent = ((before - after) * 100 / before).toInt()
    "${formatSize(before)} became ${formatSize(after)}, $percent% smaller."
} else {
    "The new file is ${formatSize(after)}."
}
