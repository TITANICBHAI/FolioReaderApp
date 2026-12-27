package com.tbtechs.folioreader.tools

import androidx.annotation.DrawableRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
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
            PairCard(
                R.drawable.ic_text, "PDF ⇄ Word",
                "Turn a PDF into a Word file, or a Word file into a PDF.",
                "PDF to Word", { onOpen(Tool.PDF_TO_WORD) },
                "Word to PDF", { onOpen(Tool.WORD_TO_PDF) },
            )
            PairCard(
                R.drawable.ic_slides, "PDF ⇄ PowerPoint",
                "Turn a PDF into slides, or slides into a PDF.",
                "PDF to PowerPoint", { onOpen(Tool.PDF_TO_SLIDES) },
                "PowerPoint to PDF", { onOpen(Tool.SLIDES_TO_PDF) },
            )
            PairCard(
                R.drawable.ic_images, "PDF ⇄ Pictures",
                "Save pages as pictures, or make a PDF from photos and scans.",
                "PDF to pictures", { onOpen(Tool.PDF_TO_PICTURES) },
                "Pictures to PDF", { onOpen(Tool.PICTURES) },
            )
            PairCard(
                R.drawable.ic_text, "PDF ⇄ Text",
                "Take the words out of a PDF, or make a PDF from a text file or text you paste.",
                "PDF to text", { onOpen(Tool.PDF_TO_TEXT) },
                "Text to PDF", { onOpen(Tool.TEXT_TO_PDF) },
            )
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

/** A conversion and its way back: one card with a button for each direction. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PairCard(
    @DrawableRes icon: Int,
    title: String,
    body: String,
    there: String,
    onThere: () -> Unit,
    back: String,
    onBack: () -> Unit,
) {
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            CardLabel(icon, title, body)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onThere) { Text(there) }
                OutlinedButton(onClick = onBack) { Text(back) }
            }
        }
    }
}

/** The screen of one tool, covering the whole window. */
@Composable
fun ToolHost(
    tool: Tool,
    merge: MergeModel,
    organize: OrganizeModel,
    pictures: PicturesModel,
    models: ViewModelProvider,
    onBack: () -> Unit,
) {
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
        Tool.PICTURES -> PicturesScreen(pictures, onBack)
        Tool.COMPRESS -> CompressScreen(models[CompressModel::class.java], onBack)
        Tool.UNLOCK -> UnlockScreen(models[UnlockModel::class.java], onBack)
        Tool.PDF_TO_PICTURES -> PagePicturesScreen(models[PagePicturesModel::class.java], onBack)
        Tool.PDF_TO_TEXT -> PdfTextScreen(models[PdfTextModel::class.java], onBack)
        Tool.PDF_TO_WORD -> PdfToWordScreen(models[PdfToWordModel::class.java], onBack)
        Tool.PDF_TO_SLIDES -> PdfToSlidesScreen(models[PdfToSlidesModel::class.java], onBack)
        Tool.WORD_TO_PDF -> WordToPdfScreen(models[ToPdfModel::class.java], onBack)
        Tool.SLIDES_TO_PDF -> SlidesToPdfScreen(models[ToPdfModel::class.java], onBack)
        Tool.TEXT_TO_PDF -> TextToPdfScreen(models[ToPdfModel::class.java], onBack)
    }
}
