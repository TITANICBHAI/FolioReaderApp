package com.tbtechs.folioreader.tools

import android.content.ActivityNotFoundException
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.runtime.remember
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.ToolButton
import java.io.File

@Composable
fun PicturesScreen(model: PicturesModel, onBack: () -> Unit, onSwap: (() -> Unit)? = null) {
    val items by model.items.collectAsStateWithLifecycle()
    val options by model.options.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val estimate by model.estimate.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("Pictures") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { model.add(it) }
    val context = LocalContext.current
    var photo by rememberSaveable { mutableStateOf<String?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { taken ->
        photo?.let { path -> if (taken) model.addPhoto(File(path)) else File(path).delete() }
        photo = null
    }
    // The system's camera app takes the picture, so Folio needs no permission of its own.
    val takePhoto: () -> Unit = {
        val file = model.newPhoto()
        photo = file.path
        try {
            camera.launch(FileProvider.getUriForFile(context, "${context.packageName}.files", file))
        } catch (e: ActivityNotFoundException) {
            file.delete()
            Toast.makeText(context, "No camera app was found.", Toast.LENGTH_SHORT).show()
        }
    }
    val leave: () -> Unit = {
        if (work !is Work.Running) {
            model.reset()
            onBack()
        }
    }
    BackHandler(onBack = leave)
    val first = rememberPicture(items.firstOrNull()?.uri)
    val ends = Ends(if (items.size == 1) "Picture" else "Pictures", R.drawable.ic_images, "PDF", R.drawable.ic_pdf)
    val list = rememberLazyListState()
    // Once the two sides have scrolled away, the size is said next to the button instead.
    val headerGone by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }

    ToolScaffold(
        title = "PDF and pictures",
        onBack = leave,
        bottomBar = {
            if (items.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EstimateLine(estimate, items.sumOf { it.size.coerceAtLeast(0) }, withSize = headerGone)
                        Button(onClick = { model.create(name) }, modifier = Modifier.fillMaxWidth()) { Text("Convert") }
                    }
                }
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            ChooseFirst(
                ends.from(), ends.to(), onSwap,
                title = "Make a PDF from pictures",
                body = "Photos, screenshots and scans. Each picture becomes a page, in the order you choose.",
                button = "Choose pictures",
                modifier = Modifier.padding(padding),
                second = "Take a photo" to takePhoto,
            ) { picker.launch(arrayOf("image/*")) }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding), state = list) {
                item(key = "sides") {
                    val bytes = items.sumOf { it.size.coerceAtLeast(0) }
                    val details = listOfNotNull(countOf(items.size, "picture"), formatSize(bytes).ifEmpty { null })
                    FromTo(
                        ends.from(first, items.singleOrNull()?.name, details),
                        ends.to(first, listOf(countOf(items.size, "page")) + sizeLines(estimate)),
                        onSwap,
                        Modifier.padding(16.dp),
                    )
                }
                itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                    ListItem(
                        leadingContent = { Thumbnail(model, item) },
                        headlineContent = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            Text("Page ${index + 1}" + if (item.size >= 0) " · ${formatSize(item.size)}" else "")
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ToolButton(R.drawable.ic_up, "Move up", enabled = index > 0) { model.move(item.id, -1) }
                                ToolButton(R.drawable.ic_down, "Move down", enabled = index < items.lastIndex) {
                                    model.move(item.id, 1)
                                }
                                ToolButton(R.drawable.ic_close, "Remove ${item.name}") { model.remove(item.id) }
                            }
                        },
                    )
                    HorizontalDivider()
                }
                item {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { picker.launch(arrayOf("image/*")) }) { Text("Add pictures") }
                            OutlinedButton(onClick = takePhoto) { Text("Take a photo") }
                        }

                        Text("Page size", style = MaterialTheme.typography.titleSmall)
                        Choices(PageSize.entries.map { it to it.label }, options.page) { size ->
                            model.change { it.copy(page = size) }
                        }
                        if (options.page != PageSize.PICTURE) {
                            Text("Margin", style = MaterialTheme.typography.titleSmall)
                            Choices(Margin.entries.map { it to it.label }, options.margin) { margin ->
                                model.change { it.copy(margin = margin) }
                            }
                        }
                        Text("Picture quality", style = MaterialTheme.typography.titleSmall)
                        Choices(Quality.entries.map { it to it.label }, options.quality) { quality ->
                            model.change { it.copy(quality = quality) }
                        }
                        Text(
                            "Smaller pictures make a smaller file. Photos that are already small are kept exactly as they are.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        NameField(name, { name = it })
                    }
                }
            }
        }
    }

    WorkHost(
        work = work,
        runningText = "Creating the PDF",
        onCancel = model::cancel,
        onDismiss = model::dismissWork,
        onDone = {
            model.reset()
            onBack()
        },
    )
}

@Composable
private fun Thumbnail(model: PicturesModel, picture: Picture) {
    val image by produceState<Bitmap?>(model.cached(picture), picture.id) {
        if (value == null) value = model.thumbnail(picture)
    }
    Box(Modifier.size(56.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        image?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        }
    }
}
