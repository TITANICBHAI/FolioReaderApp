package com.tbtechs.folioreader.tools

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.tbtechs.folioreader.data.formatSize

/**
 * The size the settings would give, so that nothing has to be saved to find out. Without [withSize] only
 * what there is to say besides the size is shown, for screens that already show the size above.
 */
@Composable
internal fun EstimateLine(estimate: Estimate, before: Long, withSize: Boolean = true) {
    val text = when (estimate) {
        Estimate.None -> return
        Estimate.Working -> if (withSize) "Working out the new size…" else return
        is Estimate.Impossible -> estimate.message
        is Estimate.Size -> if (!withSize) {
            estimate.notes.joinToString("\n").ifEmpty { return }
        } else {
            buildString {
                if (estimate.approximate) append("About ")
                append(formatSize(estimate.bytes))
                if (before > 0) append(" (now ${formatSize(before)})")
                if (estimate.width > 0) append(" · ${estimate.width} × ${estimate.height} pixels")
                for (note in estimate.notes) append("\n").append(note)
            }
        }
    }
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (estimate is Estimate.Impossible) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
    )
}
