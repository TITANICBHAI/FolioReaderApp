package com.tbtechs.folioreader.tools

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.ui.Choices

private val UNLOCK = OneFileText(
    title = "Remove password",
    icon = R.drawable.ic_lock_open,
    heading = "Take the password off a PDF",
    body = "You type the password once, and get a copy that opens without it. Your original file is not touched.",
    action = "Remove password",
    running = "Removing the password",
)

@Composable
fun UnlockScreen(model: UnlockModel, onBack: () -> Unit) {
    OneFileScreen(model, UNLOCK, onBack, onRun = model::unlockFile, defaultName = { "${it.stem} (unlocked)" }) {
        Hint("The copy also has no limits on printing or copying. Keep it somewhere safe.")
    }
}

private val PICTURES = OneFileText(
    title = "PDF to pictures",
    icon = R.drawable.ic_image,
    heading = "Save pages as pictures",
    body = "Turn every page, or the pages you name, into JPG or PNG pictures.",
    action = "Save pictures",
    running = "Saving pictures",
    suffix = "",
)

@Composable
fun PagePicturesScreen(model: PagePicturesModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(
        model, PICTURES, onBack,
        onRun = model::save,
        defaultName = { it.stem },
        canRun = { PageRanges.parse(choice.pages, it.pages) != null },
    ) { file ->
        Text("Format", style = MaterialTheme.typography.titleSmall)
        Choices(PictureFormat.entries.map { it to it.label }, choice.format) { format ->
            model.change { it.copy(format = format) }
        }
        Text("Dots per inch", style = MaterialTheme.typography.titleSmall)
        Choices(PictureChoice.RESOLUTIONS.map { it to it.toString() }, choice.dpi) { dpi ->
            model.change { it.copy(dpi = dpi) }
        }
        Hint("72 is enough for a screen, 150 for reading comfortably, 300 for printing.")
        if (choice.format == PictureFormat.JPG) {
            ValueSlider("Picture quality: ${choice.quality}", "Picture quality", choice.quality, PictureChoice.QUALITIES) { value ->
                model.change { it.copy(quality = value) }
            }
        }
        val readable = PageRanges.parse(choice.pages, file.pages) != null
        OutlinedTextField(
            value = choice.pages,
            onValueChange = { typed -> model.change { it.copy(pages = typed.take(200)) } },
            singleLine = true,
            label = { Text("Pages") },
            placeholder = { Text("All pages") },
            isError = !readable,
            supportingText = {
                Text(if (readable) "For example 1-3, 8" else "Use numbers from 1 to ${file.pages}, like 1-3, 8")
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

private val PDF_TEXT = OneFileText(
    title = "PDF to text",
    icon = R.drawable.ic_text,
    heading = "Take the text out of a PDF",
    body = "Saves the words as a plain text file. Scanned pages are pictures, so they have no words to save.",
    action = "Save text",
    running = "Reading the text",
    suffix = ".txt",
)

@Composable
fun PdfTextScreen(model: PdfTextModel, onBack: () -> Unit) {
    OneFileScreen(model, PDF_TEXT, onBack, onRun = model::extract, defaultName = { it.stem })
}

private val TO_PDF = OneFileText(
    title = "Slides or text to PDF",
    icon = R.drawable.ic_slides,
    heading = "Make a PDF from slides or text",
    body = "Works with PowerPoint files ending in .pptx and with plain text files. The text in the PDF can be searched.",
    action = "Make PDF",
    running = "Making the PDF",
    thing = "file",
    types = arrayOf(
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
        "text/*",
    ),
)

@Composable
fun ToPdfScreen(model: ToPdfModel, onBack: () -> Unit) {
    OneFileScreen(model, TO_PDF, onBack, onRun = model::convert, defaultName = { it.stem }) {
        Hint("Animations and transitions can't be part of a PDF: each slide becomes one page.")
    }
}
