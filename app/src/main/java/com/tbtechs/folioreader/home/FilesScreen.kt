package com.tbtechs.folioreader.home

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.text.format.DateUtils
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.LibraryEntry
import com.tbtechs.folioreader.data.Thumbnails
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.folio
import com.tbtechs.folioreader.reader.ReaderActivity
import com.tbtechs.folioreader.ui.ToolButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The kinds of file the system picker offers. */
private val OPENABLE = arrayOf(
    "application/pdf",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
    "application/vnd.openxmlformats-officedocument.presentationml.template",
    "application/vnd.ms-powerpoint",
    "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
    "application/vnd.ms-word.document.macroEnabled.12",
    "text/plain",
    "image/*",
    // Some file managers only know a file as plain bytes; the reader checks what it really is.
    "application/octet-stream",
)

private enum class Filter(val label: String) { ALL("All"), STARRED("Starred"), PDF("PDF"), WORD("Word"), SLIDES("Slides"), OTHER("Other") }

/** Opens a file chosen in the system picker, keeping the permission to read it again. */
fun openPicked(context: Context, uri: Uri) {
    try {
        context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (ignored: SecurityException) {
        // The reader keeps a small copy when the permission cannot be kept.
    }
    context.startActivity(ReaderActivity.intent(context, uri))
}

private fun kindOf(entry: LibraryEntry) = DocKind.entries.firstOrNull { it.name == entry.kind } ?: DocKind.PDF

private fun iconFor(kind: DocKind) = when (kind) {
    DocKind.PDF -> R.drawable.ic_pdf
    DocKind.SLIDES -> R.drawable.ic_slides
    DocKind.WORD -> R.drawable.ic_doc
    DocKind.TEXT -> R.drawable.ic_text
    DocKind.IMAGE -> R.drawable.ic_image
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilesScreen(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val library = context.folio.library
    val entries by library.entries.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }
    var clearing by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openPicked(context, uri)
    }

    val shown = entries.filter { entry ->
        val kind = kindOf(entry)
        val matches = when (filter) {
            Filter.ALL -> true
            Filter.STARRED -> entry.starred
            Filter.PDF -> kind == DocKind.PDF
            Filter.WORD -> kind == DocKind.WORD
            Filter.SLIDES -> kind == DocKind.SLIDES
            Filter.OTHER -> kind == DocKind.TEXT || kind == DocKind.IMAGE
        }
        matches && (!searching || entry.name.contains(query.trim(), ignoreCase = true))
    }

    BackHandler(enabled = searching) {
        searching = false
        query = ""
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        TextField(
                            value = query,
                            onValueChange = { query = it },
                            placeholder = { Text("Search by name") },
                            singleLine = true,
                            colors = TextFieldDefaults.colors(
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text("Folio Reader")
                    }
                },
                actions = {
                    ToolButton(
                        if (searching) R.drawable.ic_close else R.drawable.ic_search,
                        if (searching) "Close search" else "Search files",
                    ) {
                        searching = !searching
                        query = ""
                    }
                    Box {
                        ToolButton(R.drawable.ic_more, "More") { menu = true }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text("Clear recent files") },
                                enabled = entries.any { !it.pinned },
                                onClick = {
                                    menu = false
                                    clearing = true
                                },
                            )
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { picker.launch(OPENABLE) }) {
                Icon(painterResource(R.drawable.ic_open), contentDescription = null)
                Text("Open file", Modifier.padding(start = 8.dp))
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (choice in Filter.entries) {
                    FilterChip(selected = filter == choice, onClick = { filter = choice }, label = { Text(choice.label) })
                }
            }
            if (shown.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                    Text(
                        if (entries.isEmpty()) {
                            "Files you open appear here.\nTap Open file to start reading."
                        } else {
                            "No matching files."
                        },
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                // Room at the bottom so the button never hides the last file.
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
                    items(shown, key = { it.uri }) { entry ->
                        FileRow(
                            entry = entry,
                            onOpen = {
                                context.startActivity(ReaderActivity.intent(context, Uri.parse(entry.uri), entry.name))
                            },
                            onStar = { library.update(entry.uri) { it.copy(starred = !it.starred) } },
                            onRemove = { library.remove(entry.uri) },
                        )
                    }
                }
            }
        }
    }

    if (clearing) {
        AlertDialog(
            onDismissRequest = { clearing = false },
            title = { Text("Clear recent files?") },
            text = { Text("Your files are not deleted. Starred and bookmarked files stay in the list.") },
            confirmButton = {
                TextButton(onClick = {
                    library.clearRecent()
                    clearing = false
                }) { Text("Clear") }
            },
            dismissButton = { TextButton(onClick = { clearing = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun FileRow(entry: LibraryEntry, onOpen: () -> Unit, onStar: () -> Unit, onRemove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val kind = kindOf(entry)
    val details = listOfNotNull(
        kind.label,
        formatSize(entry.size).takeIf { it.isNotEmpty() },
        if (entry.page > 0 && entry.pageCount > 0) "page ${entry.page + 1} of ${entry.pageCount}" else null,
        DateUtils.getRelativeTimeSpanString(
            entry.lastOpened, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
        ).toString(),
    ).joinToString(" · ")
    ListItem(
        headlineContent = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(details, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Preview(entry, kind) },
        trailingContent = {
            Row {
                ToolButton(
                    if (entry.starred) R.drawable.ic_star_filled else R.drawable.ic_star,
                    if (entry.starred) "Remove star" else "Star",
                    onClick = onStar,
                )
                Box {
                    ToolButton(R.drawable.ic_more, "More for ${entry.name}") { menu = true }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(
                            text = { Text("Remove from list") },
                            onClick = {
                                menu = false
                                onRemove()
                            },
                        )
                    }
                }
            }
        },
        modifier = Modifier.clickable(onClick = onOpen),
    )
}

@Composable
private fun Preview(entry: LibraryEntry, kind: DocKind) {
    val context = LocalContext.current
    val image by produceState<Bitmap?>(null, entry.uri, entry.lastOpened) {
        value = withContext(Dispatchers.IO) { Thumbnails(context).load(entry.uri) }
    }
    Box(
        Modifier.width(44.dp).height(56.dp).clip(RoundedCornerShape(4.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        val picture = image
        if (picture != null) {
            Image(picture.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(
                painterResource(iconFor(kind)), contentDescription = null, modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
