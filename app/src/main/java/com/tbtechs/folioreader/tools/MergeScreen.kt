package com.tbtechs.folioreader.tools

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.reader.PasswordDialog
import com.tbtechs.folioreader.ui.ToolButton

@Composable
fun MergeScreen(model: MergeModel, onBack: () -> Unit) {
    val items by model.items.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("Merged") }
    var unlocking by rememberSaveable { mutableStateOf<Long?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { model.add(it) }
    val leave: () -> Unit = {
        if (work !is Work.Running) {
            model.reset()
            onBack()
        }
    }
    BackHandler(onBack = leave)

    val total = items.sumOf { maxOf(it.size, 0L) }
    val tooBig = total > model.budget
    val allReady = items.isNotEmpty() && items.all { it.ready }
    val canMerge = items.size >= 2 && allReady && !tooBig

    ToolScaffold(
        title = "Merge PDFs",
        onBack = leave,
        bottomBar = {
            if (items.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val pages = items.sumOf { maxOf(it.pages, 0) }
                        Text(
                            "${countOf(items.size, "file")} · ${countOf(pages, "page")}" +
                                if (total > 0) " · ${formatSize(total)}" else "",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        val hint = when {
                            items.size < 2 -> "Add at least two PDFs."
                            tooBig -> "These files are too large to join on this phone. Remove some."
                            !allReady -> "Enter the passwords, or remove the files marked in red."
                            items.any { it.encrypted } -> "The new file will not have a password."
                            else -> null
                        }
                        if (hint != null) {
                            Text(
                                hint, style = MaterialTheme.typography.bodySmall,
                                color = if (canMerge) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            )
                        }
                        Button(onClick = { model.merge(name) }, enabled = canMerge, modifier = Modifier.fillMaxWidth()) {
                            Text("Merge")
                        }
                    }
                }
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            EmptyPrompt(
                icon = R.drawable.ic_merge,
                title = "Join PDFs into one",
                body = "Choose two or more PDFs. You can put them in order before they are joined.",
                button = "Choose PDFs",
                modifier = Modifier.padding(padding),
            ) { picker.launch(arrayOf("application/pdf")) }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                itemsIndexed(items, key = { _, item -> item.id }) { index, item ->
                    ListItem(
                        leadingContent = { Text("${index + 1}", style = MaterialTheme.typography.titleMedium) },
                        headlineContent = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = {
                            when {
                                item.problem != null ->
                                    Text(item.problem, color = MaterialTheme.colorScheme.error)
                                item.locked -> TextButton(onClick = { unlocking = item.id }) { Text("Needs a password") }
                                item.pages < 0 -> Text("Checking…")
                                else -> Text(
                                    countOf(item.pages, "page") + if (item.size >= 0) " · ${formatSize(item.size)}" else "",
                                )
                            }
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
                        OutlinedButton(onClick = { picker.launch(arrayOf("application/pdf")) }) { Text("Add more PDFs") }
                        NameField(name, { name = it })
                    }
                }
            }
        }
    }

    unlocking?.let { id ->
        val item = items.firstOrNull { it.id == id }
        if (item == null || !item.locked) {
            unlocking = null
        } else {
            PasswordDialog(
                wrong = item.wrongPassword,
                onSubmit = { model.unlock(id, it) },
                onCancel = { unlocking = null },
            )
        }
    }

    WorkHost(
        work = work,
        runningText = "Joining PDFs",
        onCancel = null,
        onDismiss = model::dismissWork,
        onDone = {
            model.reset()
            onBack()
        },
    )
}
