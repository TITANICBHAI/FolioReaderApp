package com.tbtechs.folioreader.tools

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
    ends = Ends("PDF", R.drawable.ic_pdf, "Smaller copy", R.drawable.ic_compress),
)

@Composable
fun CompressScreen(model: CompressModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val estimate by model.estimate.collectAsStateWithLifecycle()
    OneFileScreen(
        model, TEXT, onBack, onRun = model::compress, defaultName = { "${it.stem} (smaller)" },
        canRun = { choice.ready }, estimate = estimate, compareSizes = true, looksSame = true,
    ) {
        Text("How much", style = MaterialTheme.typography.titleSmall)
        Choices(Strength.entries.map { it to it.label }, choice.strength) { strength ->
            model.change { it.copy(strength = strength) }
        }
        Hint(choice.strength.explanation)
        if (choice.strength == Strength.TARGET) {
            TargetSize(
                choice.target, choice.inMegabytes,
                onTarget = { typed -> model.change { it.copy(target = typed) } },
                onUnit = { mb -> model.change { it.copy(inMegabytes = mb) } },
            )
        }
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
    ends = Ends("PowerPoint", R.drawable.ic_slides, "Smaller copy", R.drawable.ic_compress),
)

private val WORD = OneFileText(
    title = "Compress Word",
    icon = R.drawable.ic_compress,
    heading = "Make a Word document smaller",
    body = "Pictures are packed again at a lower size. The text and the layout stay as they are.",
    action = "Compress",
    running = "Compressing",
    suffix = "",
    thing = "file",
    types = arrayOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "application/vnd.ms-word.document.macroEnabled.12",
    ),
    ends = Ends("Word", R.drawable.ic_doc, "Smaller copy", R.drawable.ic_compress),
)

@Composable
fun SlidesCompressScreen(model: SlidesCompressModel, onBack: () -> Unit) =
    OfficeCompressScreen(model, SLIDES, { it.explanation }, "Videos and sounds are kept as they are.", onBack)

@Composable
fun WordCompressScreen(model: WordCompressModel, onBack: () -> Unit) =
    OfficeCompressScreen(model, WORD, ::forDocuments, "A file with few or small pictures has little to lose.", onBack)

/** The strengths in the words of a document, which is read and printed rather than projected. */
private fun forDocuments(pictures: SlidePictures) = when (pictures) {
    SlidePictures.LIGHT -> "Pictures stay sharp when zoomed or printed. Smallest saving."
    SlidePictures.BALANCED -> "Good for reading on a screen and for ordinary printing."
    SlidePictures.STRONG -> "Smallest file. Pictures look soft when zoomed or printed."
    SlidePictures.TARGET, SlidePictures.CUSTOM -> pictures.explanation
}

@Composable
private fun OfficeCompressScreen(
    model: OfficeCompressModel,
    text: OneFileText,
    explain: (SlidePictures) -> String,
    footnote: String,
    onBack: () -> Unit,
) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val estimate by model.estimate.collectAsStateWithLifecycle()
    OneFileScreen(
        model, text, onBack, onRun = model::compress, defaultName = { "${it.stem} (smaller)" },
        canRun = { choice.ready }, estimate = estimate, compareSizes = true, looksSame = true,
    ) {
        Text("How much", style = MaterialTheme.typography.titleSmall)
        Choices(SlidePictures.entries.map { it to it.label }, choice.pictures) { pictures ->
            model.change { it.copy(pictures = pictures) }
        }
        Hint(explain(choice.pictures))
        if (choice.pictures == SlidePictures.TARGET) {
            TargetSize(
                choice.target, choice.inMegabytes,
                onTarget = { typed -> model.change { it.copy(target = typed) } },
                onUnit = { mb -> model.change { it.copy(inMegabytes = mb) } },
            )
        }
        if (choice.pictures == SlidePictures.CUSTOM) {
            ValueSlider("Picture quality: ${choice.quality}", "Picture quality", choice.quality, SlidesChoice.QUALITIES) { value ->
                model.change { it.copy(quality = value) }
            }
            ValueSlider("Longest side: ${choice.side} pixels", "Longest side", choice.side, SlidesChoice.SIDES) { value ->
                model.change { it.copy(side = value) }
            }
        }
        Hint(footnote)
    }
}

/** A file size to get under, with its unit. */
@Composable
private fun TargetSize(typed: String, inMegabytes: Boolean, onTarget: (String) -> Unit, onUnit: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = typed,
            onValueChange = { new -> onTarget(new.filter { it.isDigit() || it == '.' || it == ',' }.take(8)) },
            singleLine = true,
            label = { Text("At most") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.weight(1f),
        )
        FilterChip(selected = !inMegabytes, onClick = { onUnit(false) }, label = { Text("KB") })
        FilterChip(selected = inMegabytes, onClick = { onUnit(true) }, label = { Text("MB") })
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
