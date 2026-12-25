package com.tbtechs.folioreader.reader

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.Bookmark
import com.tbtechs.folioreader.data.ScreenOrientation
import com.tbtechs.folioreader.data.Settings
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.OutlineItem
import com.tbtechs.folioreader.doc.renderThumbnail
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.SwitchRow
import com.tbtechs.folioreader.ui.ToolButton
import com.tbtechs.folioreader.viewer.LayoutMode
import com.tbtechs.folioreader.viewer.PageColors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
private fun SheetMessage(text: String) {
    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The file's table of contents and the person's bookmarks. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentsSheet(
    document: Document,
    bookmarks: List<Bookmark>,
    currentPage: Int,
    onOutline: (OutlineItem) -> Unit,
    onBookmark: (Int) -> Unit,
    onRemove: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val outline by produceState<List<OutlineItem>?>(null, document) {
        value = withContext(Dispatchers.IO) { document.outline() }
    }
    var chosen by rememberSaveable { mutableStateOf<Int?>(null) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        val chapters = outline
        if (chapters == null) {
            Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val tab = chosen ?: if (chapters.isEmpty() && bookmarks.isNotEmpty()) 1 else 0
            TabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                Tab(selected = tab == 0, onClick = { chosen = 0 }, text = { Text("Contents") })
                Tab(selected = tab == 1, onClick = { chosen = 1 }, text = { Text("Bookmarks") })
            }
            if (tab == 0 && chapters.isEmpty()) {
                SheetMessage("This file has no table of contents.")
            } else if (tab == 0) {
                // Start at the chapter being read.
                val here = chapters.indexOfLast { it.page in 0..currentPage }.coerceAtLeast(0)
                LazyColumn(state = rememberLazyListState(initialFirstVisibleItemIndex = here)) {
                    items(chapters) { item ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onOutline(item) }.padding(
                                start = (24 + 16 * item.level.coerceIn(0, 6)).dp, end = 24.dp,
                                top = 12.dp, bottom = 12.dp,
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                item.title.ifBlank { "Untitled" }, Modifier.weight(1f).padding(end = 12.dp),
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                            )
                            if (item.page >= 0) {
                                Text(
                                    "${item.page + 1}", style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            } else if (bookmarks.isEmpty()) {
                SheetMessage("No bookmarks yet. Use the bookmark button at the top to add one.")
            } else {
                LazyColumn {
                    items(bookmarks, key = { it.page }) { mark ->
                        val detail: (@Composable () -> Unit)? =
                            if (mark.label.isBlank()) null else ({ Text("Page ${mark.page + 1}") })
                        ListItem(
                            headlineContent = {
                                Text(
                                    mark.label.ifBlank { "Page ${mark.page + 1}" },
                                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = detail,
                            trailingContent = {
                                ToolButton(R.drawable.ic_delete, "Remove bookmark") { onRemove(mark.page) }
                            },
                            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                            modifier = Modifier.clickable { onBookmark(mark.page) },
                        )
                    }
                }
            }
        }
    }
}

private fun thumbnailCache() = object : LruCache<Int, Bitmap>(24 * 1024 * 1024) {
    override fun sizeOf(key: Int, value: Bitmap) = value.allocationByteCount
}

/** Every page as a small picture; tapping one goes there. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PagesSheet(document: Document, currentPage: Int, onPick: (Int) -> Unit, onDismiss: () -> Unit) {
    val cache = remember(document) { thumbnailCache() }
    // One at a time, so that a fast scroll does not pile up work behind the document's lock.
    val renderer = remember { Dispatchers.Default.limitedParallelism(1) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            state = rememberLazyGridState(initialFirstVisibleItemIndex = currentPage),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize(),
        ) {
            items(document.pageCount) { index ->
                PageCell(document, index, index == currentPage, cache, renderer) { onPick(index) }
            }
        }
    }
}

@Composable
private fun PageCell(
    document: Document,
    index: Int,
    current: Boolean,
    cache: LruCache<Int, Bitmap>,
    renderer: CoroutineDispatcher,
    onClick: () -> Unit,
) {
    val image by produceState<Bitmap?>(cache.get(index), document, index) {
        if (value == null) {
            value = withContext(renderer) {
                renderThumbnail(document, index, 240)?.also { cache.put(index, it) }
            }
        }
    }
    val shape = (document.pageWidth(index) / document.pageHeight(index)).let {
        if (it.isFinite() && it > 0f) it.coerceIn(0.4f, 2.5f) else 0.75f
    }
    Column(Modifier.clickable(onClick = onClick), horizontalAlignment = Alignment.CenterHorizontally) {
        val outline = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        Box(
            Modifier.fillMaxWidth().aspectRatio(shape).background(Color.White)
                .border(if (current) 3.dp else 1.dp, outline),
        ) {
            image?.let {
                Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            }
        }
        Text("${index + 1}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
    }
}

/** How the pages are shown. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ViewSheet(
    settings: Settings,
    onChange: ((Settings) -> Settings) -> Unit,
    orientation: ScreenOrientation,
    onOrientation: ((ScreenOrientation) -> Unit)?,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Scrolling", style = MaterialTheme.typography.titleSmall)
            Choices(
                listOf(LayoutMode.CONTINUOUS to "Continuous", LayoutMode.PAGED to "Page by page"),
                settings.layout,
            ) { layout -> onChange { it.copy(layout = layout) } }
            Text("Page colour", style = MaterialTheme.typography.titleSmall)
            Choices(
                listOf(PageColors.NORMAL to "Normal", PageColors.NIGHT to "Night", PageColors.SEPIA to "Sepia"),
                settings.pageColors,
            ) { colors -> onChange { it.copy(pageColors = colors) } }
            SwitchRow("Keep screen on", settings.keepScreenOn) { on -> onChange { it.copy(keepScreenOn = on) } }
            if (onOrientation != null) {
                Text("Screen orientation", style = MaterialTheme.typography.titleSmall)
                Choices(ScreenOrientation.entries.map { it to it.label }, orientation, onOrientation)
                Text(
                    "Portrait and Landscape stay as they are even when the phone's auto-rotate is off. " +
                        "Remembered for this file.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun PasswordDialog(wrong: Boolean, onSubmit: (String) -> Unit, onCancel: () -> Unit) {
    var password by remember { mutableStateOf("") }
    var visible by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    val complaint: (@Composable () -> Unit)? =
        if (wrong) ({ Text("That password didn’t work.") }) else null
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Password needed") },
        text = {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                singleLine = true,
                label = { Text("Password") },
                isError = wrong,
                supportingText = complaint,
                visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { if (password.isNotEmpty()) onSubmit(password) }),
                trailingIcon = { TextButton(onClick = { visible = !visible }) { Text(if (visible) "Hide" else "Show") } },
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        },
        confirmButton = {
            TextButton(onClick = { onSubmit(password) }, enabled = password.isNotEmpty()) { Text("Open") }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
fun GoToDialog(currentPage: Int, pageCount: Int, onGo: (Int) -> Unit, onDismiss: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    val target = typed.toIntOrNull()?.takeIf { it in 1..pageCount }
    val focus = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Go to page") },
        text = {
            OutlinedTextField(
                value = typed,
                onValueChange = { text -> typed = text.filter { it.isDigit() }.take(7) },
                singleLine = true,
                label = { Text("1 – $pageCount") },
                placeholder = { Text("${currentPage + 1}") },
                isError = typed.isNotEmpty() && target == null,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { target?.let { onGo(it - 1) } }),
                modifier = Modifier.focusRequester(focus),
            )
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
        },
        confirmButton = {
            TextButton(onClick = { target?.let { onGo(it - 1) } }, enabled = target != null) { Text("Go") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun InfoDialog(rows: List<Pair<String, String>>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("File info") },
        text = {
            Column(
                Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                for ((label, value) in rows) {
                    Column {
                        Text(
                            label, style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(value)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
fun LinkDialog(address: String, onOpen: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Open this link?") },
        // The whole address is shown, so that a link cannot pass for something else.
        text = {
            Text(
                address.take(2000),
                Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = { TextButton(onClick = onOpen) { Text("Open") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
