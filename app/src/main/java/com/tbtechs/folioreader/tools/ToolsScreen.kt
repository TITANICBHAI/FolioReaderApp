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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.tbtechs.folioreader.R

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolsHome(onOpen: (Tool) -> Unit, modifier: Modifier = Modifier) {
    Scaffold(modifier = modifier, topBar = { TopAppBar(title = { Text("Tools") }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ToolCard(
                R.drawable.ic_merge, "Merge PDFs",
                "Join several PDFs into one, in the order you choose.",
            ) { onOpen(Tool.MERGE) }
            ToolCard(
                R.drawable.ic_pages, "Organize pages",
                "Turn, delete and reorder pages, or keep only some of them.",
            ) { onOpen(Tool.ORGANIZE) }
            ToolCard(
                R.drawable.ic_images, "Pictures to PDF",
                "Make a PDF from photos, screenshots or scans.",
            ) { onOpen(Tool.PICTURES) }
            ToolCard(
                R.drawable.ic_compress, "Compress PDF",
                "Make a PDF with pictures or scans much smaller.",
            ) { onOpen(Tool.COMPRESS) }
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
private fun ToolCard(@DrawableRes icon: Int, title: String, body: String, onClick: () -> Unit) {
    Card(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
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
}

/** The screen of one tool, covering the whole window. */
@Composable
fun ToolHost(
    tool: Tool,
    merge: MergeModel,
    organize: OrganizeModel,
    pictures: PicturesModel,
    compress: CompressModel,
    onBack: () -> Unit,
) {
    when (tool) {
        Tool.MERGE -> MergeScreen(merge, onBack)
        Tool.ORGANIZE -> OrganizeScreen(organize, onBack)
        Tool.PICTURES -> PicturesScreen(pictures, onBack)
        Tool.COMPRESS -> CompressScreen(compress, onBack)
    }
}
