package com.tbtechs.folioreader.home

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.tbtechs.folioreader.data.Copies
import com.tbtechs.folioreader.data.ScreenOrientation
import com.tbtechs.folioreader.data.Settings
import com.tbtechs.folioreader.data.ThemeChoice
import com.tbtechs.folioreader.data.Thumbnails
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.data.orientationChoiceApplies
import com.tbtechs.folioreader.folio
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.SwitchRow
import com.tbtechs.folioreader.viewer.LayoutMode
import com.tbtechs.folioreader.viewer.PageColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun versionName(context: Context): String =
    context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(settings: Settings, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val store = context.folio.settings
    var cleared by remember { mutableIntStateOf(0) }
    var licences by remember { mutableStateOf(false) }
    val used by produceState(-1L, cleared) {
        value = withContext(Dispatchers.IO) { Copies(context).totalBytes() + Thumbnails(context).totalBytes() }
    }

    Scaffold(modifier = modifier, topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Heading("Theme")
            Choices(
                listOf(ThemeChoice.SYSTEM to "System", ThemeChoice.LIGHT to "Light", ThemeChoice.DARK to "Dark"),
                settings.theme,
            ) { theme -> store.update { it.copy(theme = theme) } }

            Heading("Scrolling")
            Choices(
                listOf(LayoutMode.CONTINUOUS to "Continuous", LayoutMode.PAGED to "Page by page"),
                settings.layout,
            ) { layout -> store.update { it.copy(layout = layout) } }

            Heading("Page colour")
            Choices(
                listOf(PageColors.NORMAL to "Normal", PageColors.NIGHT to "Night", PageColors.SEPIA to "Sepia"),
                settings.pageColors,
            ) { colors -> store.update { it.copy(pageColors = colors) } }

            if (orientationChoiceApplies(context)) {
                Heading("Screen orientation")
                Choices(ScreenOrientation.entries.map { it to it.label }, settings.orientation) { choice ->
                    store.update { it.copy(orientation = choice) }
                }
                Text(
                    "Used for files you have not chosen an orientation for. Portrait and Landscape stay as they are " +
                        "even when the phone's auto-rotate is off. To change it for one file, use View in the reader.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SwitchRow("Keep screen on while reading", settings.keepScreenOn) { on ->
                store.update { it.copy(keepScreenOn = on) }
            }

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Previews and saved copies")
                    Text(
                        if (used < 0) "…" else formatSize(used),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(
                    onClick = {
                        Copies(context).clear()
                        Thumbnails(context).clear()
                        cleared++
                    },
                    enabled = used > 0,
                ) { Text("Clear") }
            }
            Text(
                "Folio keeps a small copy of a file sent by another app when it could not open it again " +
                    "otherwise. Clearing removes those copies, so such files may need to be sent again.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            HorizontalDivider()
            Text(
                "Open-source licences",
                Modifier.fillMaxWidth().clickable { licences = true }.padding(vertical = 8.dp),
            )
            Text(
                "Folio Reader ${versionName(context)}. It has no ads and no tracking, and it cannot use the internet.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp),
            )
        }
    }

    if (licences) LicencesDialog { licences = false }
}

@Composable
private fun Heading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun LicencesDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    // Shown a paragraph at a time: one very long text is slow to lay out.
    val paragraphs by produceState(emptyList<String>()) {
        value = withContext(Dispatchers.IO) {
            context.assets.open("licenses.txt").bufferedReader().use { it.readText() }.split("\n\n")
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open-source licences") },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp)) {
                items(paragraphs) {
                    Text(
                        it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(bottom = 8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
