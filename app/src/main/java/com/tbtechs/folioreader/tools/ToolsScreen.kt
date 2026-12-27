package com.tbtechs.folioreader.tools

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import com.tbtechs.folioreader.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsHome(onOpen: (Tool) -> Unit, modifier: Modifier = Modifier) {
    Scaffold(modifier = modifier, topBar = { TopAppBar(title = { Text("Tools") }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Heading("Change a PDF")
            ToolCard(
                R.drawable.ic_merge, "Merge PDFs",
                "Join several PDFs into one, in the order you choose.",
            ) { onOpen(Tool.MERGE) }
            ToolCard(
                R.drawable.ic_pages, "Organize pages",
                "Add, turn, delete and reorder pages, or keep only some of them.",
            ) { onOpen(Tool.ORGANIZE) }
            ToolCard(
                R.drawable.ic_split, "Split PDF",
                "Cut a PDF into several smaller files.",
            ) { onOpen(Tool.SPLIT) }
            ToolCard(
                R.drawable.ic_compress, "Compress PDF",
                "Make a PDF with pictures or scans much smaller.",
            ) { onOpen(Tool.COMPRESS) }
            ToolCard(
                R.drawable.ic_compress, "Compress PowerPoint",
                "Make a presentation smaller to send or upload.",
            ) { onOpen(Tool.COMPRESS_SLIDES) }
            ToolCard(
                R.drawable.ic_compress, "Compress Word",
                "Make a document with pictures smaller to send or upload.",
            ) { onOpen(Tool.COMPRESS_WORD) }
            ToolCard(
                R.drawable.ic_numbers, "Page numbers",
                "Write a number on every page.",
            ) { onOpen(Tool.NUMBERS) }
            ToolCard(
                R.drawable.ic_watermark, "Watermark",
                "Put see-through words across your pages.",
            ) { onOpen(Tool.WATERMARK) }
            ToolCard(
                R.drawable.ic_delete, "Take off additions",
                "Remove page numbers, watermarks or signatures that Folio added.",
            ) { onOpen(Tool.REMOVE_STAMPS) }
            Heading("Sign and protect")
            ToolCard(
                R.drawable.ic_sign, "Sign PDF",
                "Draw or type your signature and place it on a page.",
            ) { onOpen(Tool.SIGN) }
            ToolCard(
                R.drawable.ic_lock, "Add password",
                "Get a copy that only opens with your password.",
            ) { onOpen(Tool.PROTECT) }
            ToolCard(
                R.drawable.ic_lock_open, "Remove password",
                "Get a copy of your PDF that opens without one.",
            ) { onOpen(Tool.UNLOCK) }
            Heading("Convert")
            ToolCard(
                R.drawable.ic_doc, "PDF ⇄ Word",
                "Turn a PDF into a Word file, or a Word file into a PDF.",
            ) { onOpen(Tool.PDF_TO_WORD) }
            ToolCard(
                R.drawable.ic_slides, "PDF ⇄ PowerPoint",
                "Turn a PDF into slides, or a presentation into a PDF.",
            ) { onOpen(Tool.PDF_TO_SLIDES) }
            ToolCard(
                R.drawable.ic_images, "PDF ⇄ Pictures",
                "Save pages as pictures, or make a PDF from photos and scans.",
            ) { onOpen(Tool.PDF_TO_PICTURES) }
            ToolCard(
                R.drawable.ic_text, "PDF ⇄ Text",
                "Take the words out of a PDF, or make a PDF from text.",
            ) { onOpen(Tool.PDF_TO_TEXT) }
            ToolCard(
                R.drawable.ic_image, "Convert and resize pictures",
                "Any common format, smaller or larger, to the size a form asks for.",
            ) { onOpen(Tool.RESIZE) }
            Text(
                "Your files stay on this phone. Results are saved in your Downloads folder, inside “${PendingPdf.FOLDER}”.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
    )
}

@Composable
private fun ToolCard(@DrawableRes icon: Int, title: String, body: String, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        CardLabel(icon, title, body, Modifier.padding(16.dp))
    }
}

@Composable
private fun CardLabel(@DrawableRes icon: Int, title: String, body: String, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(
            Modifier.size(48.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The same conversion the other way round, for the tools that work both ways. */
private val Tool.other: Tool?
    get() = when (this) {
        Tool.PDF_TO_WORD -> Tool.WORD_TO_PDF
        Tool.WORD_TO_PDF -> Tool.PDF_TO_WORD
        Tool.PDF_TO_SLIDES -> Tool.SLIDES_TO_PDF
        Tool.SLIDES_TO_PDF -> Tool.PDF_TO_SLIDES
        Tool.PDF_TO_PICTURES -> Tool.PICTURES
        Tool.PICTURES -> Tool.PDF_TO_PICTURES
        Tool.PDF_TO_TEXT -> Tool.TEXT_TO_PDF
        Tool.TEXT_TO_PDF -> Tool.PDF_TO_TEXT
        else -> null
    }

/** The screen of one tool, covering the whole window. */
@Composable
fun ToolHost(
    tool: Tool,
    merge: MergeModel,
    organize: OrganizeModel,
    pictures: PicturesModel,
    models: ViewModelProvider,
    onSwap: (Tool) -> Unit,
    onBack: () -> Unit,
) {
    // Each direction of a conversion keeps its own file and settings while the other one is showing.
    fun toPdf(kind: String) = models["to-pdf-$kind", ToPdfModel::class.java]
    fun forget(side: Tool) {
        when (side) {
            Tool.PDF_TO_WORD -> models[PdfToWordModel::class.java].reset()
            Tool.PDF_TO_SLIDES -> models[PdfToSlidesModel::class.java].reset()
            Tool.PDF_TO_PICTURES -> models[PagePicturesModel::class.java].reset()
            Tool.PDF_TO_TEXT -> models[PdfTextModel::class.java].reset()
            Tool.WORD_TO_PDF -> toPdf("word").reset()
            Tool.SLIDES_TO_PDF -> toPdf("slides").reset()
            Tool.TEXT_TO_PDF -> toPdf("text").reset()
            Tool.PICTURES -> pictures.reset()
            else -> Unit
        }
    }
    val swap: () -> Unit = { tool.other?.let(onSwap) }
    // Going back to the list forgets both directions, not only the one that is showing.
    val leave: () -> Unit = {
        tool.other?.let(::forget)
        onBack()
    }
    val kept = rememberSaveableStateHolder()
    kept.SaveableStateProvider(tool.name) {
        when (tool) {
            Tool.MERGE -> MergeScreen(merge, onBack)
            Tool.ORGANIZE -> OrganizeScreen(organize, onBack)
            Tool.SPLIT -> SplitScreen(models[SplitModel::class.java], onBack)
            Tool.PROTECT -> ProtectScreen(models[ProtectModel::class.java], onBack)
            Tool.NUMBERS -> PageNumbersScreen(models[PageNumbersModel::class.java], onBack)
            Tool.WATERMARK -> WatermarkScreen(models[WatermarkModel::class.java], onBack)
            Tool.REMOVE_STAMPS -> RemoveStampsScreen(models[RemoveStampsModel::class.java], onBack)
            Tool.RESIZE -> ResizeScreen(models[ResizeModel::class.java], onBack)
            Tool.SIGN -> SignScreen(models[SignModel::class.java], onBack)
            Tool.COMPRESS_SLIDES -> SlidesCompressScreen(models[SlidesCompressModel::class.java], onBack)
            Tool.COMPRESS_WORD -> WordCompressScreen(models[WordCompressModel::class.java], onBack)
            Tool.COMPRESS -> CompressScreen(models[CompressModel::class.java], onBack)
            Tool.UNLOCK -> UnlockScreen(models[UnlockModel::class.java], onBack)
            Tool.PICTURES -> PicturesScreen(pictures, leave, swap)
            Tool.PDF_TO_PICTURES -> PagePicturesScreen(models[PagePicturesModel::class.java], leave, swap)
            Tool.PDF_TO_TEXT -> PdfTextScreen(models[PdfTextModel::class.java], leave, swap)
            Tool.PDF_TO_WORD -> PdfToWordScreen(models[PdfToWordModel::class.java], leave, swap)
            Tool.PDF_TO_SLIDES -> PdfToSlidesScreen(models[PdfToSlidesModel::class.java], leave, swap)
            Tool.WORD_TO_PDF -> WordToPdfScreen(toPdf("word"), leave, swap)
            Tool.SLIDES_TO_PDF -> SlidesToPdfScreen(toPdf("slides"), leave, swap)
            Tool.TEXT_TO_PDF -> TextToPdfScreen(toPdf("text"), leave, swap)
        }
    }
}
