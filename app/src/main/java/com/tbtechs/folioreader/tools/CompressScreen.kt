package com.tbtechs.folioreader.tools

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.ui.Choices
import kotlin.math.roundToInt

private val TEXT = OneFileText(
    title = "Compress PDF",
    icon = R.drawable.ic_compress,
    heading = "Make a PDF smaller",
    body = "Pictures and scans inside it are stored again at a size you choose. " +
        "Text stays sharp and searchable, and your original file is not touched.",
    action = "Compress",
    running = "Compressing",
)

@Composable
fun CompressScreen(model: CompressModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(model, TEXT, onBack, onRun = model::compress, defaultName = { "${it.stem} (smaller)" }) {
        Text("How much", style = MaterialTheme.typography.titleSmall)
        Choices(Strength.entries.map { it to it.label }, choice.strength) { strength ->
            model.change { it.copy(strength = strength) }
        }
        Hint(choice.strength.explanation)
        if (choice.strength == Strength.CUSTOM) {
            ValueSlider("Picture quality: ${choice.quality}", "Picture quality", choice.quality, CompressChoice.QUALITIES) { value ->
                model.change { it.copy(quality = value) }
            }
            ValueSlider("Resolution: ${choice.dpi} dots per inch", "Resolution", choice.dpi, CompressChoice.RESOLUTIONS) { value ->
                model.change { it.copy(dpi = value) }
            }
        }
        Hint("A digital signature in the file will no longer count as valid in the smaller copy.")
    }
}

private val SLIDES = OneFileText(
    title = "Compress PowerPoint",
    icon = R.drawable.ic_compress,
    heading = "Make a presentation smaller",
    body = "Pictures are packed again at a lower size. Slides, text and animations stay as they are.",
    action = "Compress",
    running = "Compressing",
    suffix = "",
    thing = "file",
    types = arrayOf(
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "application/vnd.openxmlformats-officedocument.presentationml.template",
        "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
    ),
)

@Composable
fun SlidesCompressScreen(model: SlidesCompressModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(model, SLIDES, onBack, onRun = model::compress, defaultName = { "${it.stem} (smaller)" }) {
        Text("How much", style = MaterialTheme.typography.titleSmall)
        Choices(SlidePictures.entries.map { it to it.label }, choice.pictures) { pictures ->
            model.change { it.copy(pictures = pictures) }
        }
        Hint(choice.pictures.explanation)
        if (choice.pictures == SlidePictures.CUSTOM) {
            ValueSlider("Picture quality: ${choice.quality}", "Picture quality", choice.quality, SlidesChoice.QUALITIES) { value ->
                model.change { it.copy(quality = value) }
            }
            ValueSlider("Longest side: ${choice.side} pixels", "Longest side", choice.side, SlidesChoice.SIDES) { value ->
                model.change { it.copy(side = value) }
            }
        }
        Hint("Videos and sounds are kept as they are.")
    }
}

/** A short line of explanation under a setting. */
@Composable
fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun ValueSlider(label: String, description: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.semantics { contentDescription = description },
        )
    }
}
