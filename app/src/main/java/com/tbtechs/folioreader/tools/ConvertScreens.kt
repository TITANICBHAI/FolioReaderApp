package com.tbtechs.folioreader.tools

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.unit.dp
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
    title = "PDF and pictures",
    icon = R.drawable.ic_image,
    heading = "Save pages as pictures",
    body = "Turn every page, or the pages you name, into JPG or PNG pictures, or take out the pictures placed " +
        "inside them.",
    action = "Convert",
    running = "Saving pictures",
    suffix = "",
    ends = Ends("PDF", R.drawable.ic_pdf, "Pictures", R.drawable.ic_images),
)

@Composable
fun PagePicturesScreen(model: PagePicturesModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val estimate by model.estimate.collectAsStateWithLifecycle()
    OneFileScreen(
        model, PICTURES, onBack,
        onRun = model::save,
        defaultName = { it.stem },
        canRun = { PageRanges.parse(choice.pages, it.pages) != null },
        estimate = estimate,
        onSwap = onSwap,
        looksSame = !choice.inside,
    ) { file ->
        Choices(listOf(false to "Whole pages", true to "Pictures inside them"), choice.inside) { inside ->
            model.change { it.copy(inside = inside) }
        }
        if (choice.inside) {
            Hint("Each picture comes out as the PDF stores it: photos as JPG, the rest as PNG.")
            PagesField(choice.pages, file.pages) { typed -> model.change { it.copy(pages = typed) } }
            return@OneFileScreen
        }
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
        PagesField(choice.pages, file.pages) { typed -> model.change { it.copy(pages = typed) } }
    }
}

private val PDF_TEXT = OneFileText(
    title = "PDF and text",
    icon = R.drawable.ic_text,
    heading = "Take the text out of a PDF",
    body = "Saves the words as a plain text file. Scanned pages are pictures, so they have no words to save.",
    action = "Convert",
    running = "Reading the text",
    suffix = ".txt",
    ends = Ends("PDF", R.drawable.ic_pdf, "Text", R.drawable.ic_text),
)

@Composable
fun PdfTextScreen(model: PdfTextModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) {
    val estimate by model.estimate.collectAsStateWithLifecycle()
    OneFileScreen(
        model, PDF_TEXT, onBack, onRun = model::extract, defaultName = { it.stem }, estimate = estimate, onSwap = onSwap,
    )
}

private fun toPdfText(title: String, from: String, @DrawableRes icon: Int, heading: String, body: String, thing: String, types: Array<String>) =
    OneFileText(
        title = title,
        icon = icon,
        heading = heading,
        body = body,
        action = "Convert",
        running = "Making the PDF",
        thing = thing,
        types = types,
        ends = Ends(from, icon, "PDF", R.drawable.ic_pdf),
    )

private val WORD_TO_PDF = toPdfText(
    "PDF and Word", "Word", R.drawable.ic_doc, "Make a PDF from a Word file",
    "Works with .docx files. The text in the PDF can be searched.", "Word file", arrayOf(DOCX_TYPE),
)

private val SLIDES_TO_PDF = toPdfText(
    "PDF and PowerPoint", "PowerPoint", R.drawable.ic_slides, "Make a PDF from a presentation",
    "Works with .pptx, .ppsx and .ppt files. The text in the PDF can be searched.", "presentation",
    arrayOf(
        PPTX_TYPE,
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
        "application/vnd.ms-powerpoint",
    ),
)

private val TEXT_TO_PDF = toPdfText(
    "PDF and text", "Text", R.drawable.ic_text, "Make a PDF from a text file",
    "The text in the PDF can be searched.", "text file", arrayOf("text/*"),
)

@Composable
private fun ToPdfScreen(model: ToPdfModel, text: OneFileText, note: String?, onBack: () -> Unit, onSwap: (() -> Unit)?) {
    val estimate by model.estimate.collectAsStateWithLifecycle()
    OneFileScreen(
        model, text, onBack, onRun = model::convert, defaultName = { it.stem }, estimate = estimate,
        onSwap = onSwap, looksSame = true,
    ) {
        if (note != null) Hint(note)
    }
}

@Composable
fun WordToPdfScreen(model: ToPdfModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) {
    ToPdfScreen(model, WORD_TO_PDF, "Pages may break in slightly different places than in Word.", onBack, onSwap)
}

@Composable
fun SlidesToPdfScreen(model: ToPdfModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) {
    ToPdfScreen(
        model, SLIDES_TO_PDF, "Animations and transitions can't be part of a PDF: each slide becomes one page.",
        onBack, onSwap,
    )
}

/** Text typed or pasted here, or a text file, as a PDF. */
@Composable
fun TextToPdfScreen(model: ToPdfModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) {
    val source by model.source.collectAsStateWithLifecycle()
    if (source != Picked.None) {
        ToPdfScreen(model, TEXT_TO_PDF, null, onBack, onSwap)
        return
    }
    val typed by model.typed.collectAsStateWithLifecycle()
    val estimate by model.typedEstimate.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("Text") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.open(uri)
    }
    val leave: () -> Unit = {
        if (work !is Work.Running) {
            model.reset()
            onBack()
        }
    }
    BackHandler(onBack = leave)
    val ends = TEXT_TO_PDF.ends!!
    val scroll = rememberScrollState()
    var headerHeight by remember { mutableIntStateOf(0) }
    val headerGone by remember(scroll) { derivedStateOf { scroll.value > headerHeight } }
    ToolScaffold(
        title = TEXT_TO_PDF.title,
        onBack = leave,
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    EstimateLine(estimate, 0, withSize = headerGone)
                    Button(
                        onClick = { model.convertTyped(name) },
                        enabled = typed.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(TEXT_TO_PDF.action) }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            FromTo(
                ends.from(details = if (typed.isBlank()) emptyList() else listOf(countOf(typed.length, "character"))),
                ends.to(details = sizeLines(estimate)),
                onSwap,
                Modifier.onSizeChanged { headerHeight = it.height },
            )
            OutlinedTextField(
                value = typed,
                onValueChange = model::type,
                label = { Text("Type or paste your text") },
                minLines = 8,
                maxLines = 14,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(onClick = { picker.launch(TEXT_TO_PDF.types) }) { Text("Choose a text file instead") }
            NameField(name, { name = it })
        }
    }
    WorkHost(
        work = work,
        runningText = TEXT_TO_PDF.running,
        onCancel = model::cancel,
        onDismiss = model::dismissWork,
        onDone = {
            model.reset()
            onBack()
        },
    )
}

private fun toOfficeText(to: String, @DrawableRes icon: Int, what: String, suffix: String) = OneFileText(
    title = "PDF and $to",
    icon = icon,
    heading = "Turn a PDF into $what",
    body = "You choose between pages that look the same and text you can edit.",
    action = "Convert",
    running = "Making the file",
    suffix = suffix,
    ends = Ends("PDF", R.drawable.ic_pdf, to, icon),
)

private val PDF_TO_WORD = toOfficeText("Word", R.drawable.ic_doc, "a Word file", ".docx")

private val PDF_TO_SLIDES = toOfficeText("PowerPoint", R.drawable.ic_slides, "a presentation", ".pptx")

@Composable
fun PdfToWordScreen(model: PdfToWordModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) =
    PdfToOfficeScreen(model, PDF_TO_WORD, onBack, onSwap)

@Composable
fun PdfToSlidesScreen(model: PdfToSlidesModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) =
    PdfToOfficeScreen(model, PDF_TO_SLIDES, onBack, onSwap)

@Composable
private fun PdfToOfficeScreen(model: PdfToOfficeModel, text: OneFileText, onBack: () -> Unit, onSwap: (() -> Unit)?) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val estimate by model.estimate.collectAsStateWithLifecycle()
    OneFileScreen(
        model, text, onBack, onRun = model::convert, defaultName = { it.stem }, estimate = estimate,
        onSwap = onSwap, looksSame = !choice.editable,
    ) {
        Text("Style", style = MaterialTheme.typography.titleSmall)
        Choices(listOf(false to "Looks the same", true to "Editable"), choice.editable) { editable ->
            model.change { it.copy(editable = editable) }
        }
        if (choice.editable) {
            Hint(
                "Takes the text only, so you can change it. Pictures, drawings, colours and fonts are not kept, " +
                    "and the layout will shift. A page with no text, such as a scan, goes in as a picture.",
            )
        } else {
            Hint("Each page is a picture, exactly as in the PDF. The text in it can't be edited.")
            Text("Detail", style = MaterialTheme.typography.titleSmall)
            Choices(OfficeChoice.DETAILS, choice.dpi) { dpi -> model.change { it.copy(dpi = dpi) } }
        }
    }
}
