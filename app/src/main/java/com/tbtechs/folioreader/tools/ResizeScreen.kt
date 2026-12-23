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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.ToolButton

@Composable
fun ResizeScreen(model: ResizeModel, onBack: () -> Unit) {
    val items by model.items.collectAsStateWithLifecycle()
    val choice by model.choice.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    var name by rememberSaveable { mutableStateOf("Pictures") }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { model.add(it) }
    val choose: () -> Unit = { picker.launch(arrayOf("image/*")) }
    val leave: () -> Unit = {
        if (work !is Work.Running) {
            model.reset()
            onBack()
        }
    }
    BackHandler(onBack = leave)

    ToolScaffold(
        title = "Convert and resize pictures",
        onBack = leave,
        bottomBar = {
            if (items.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Button(
                        onClick = { model.convert(name) },
                        enabled = choice.problem == null,
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                    ) { Text("Save " + countOf(items.size, "picture")) }
                }
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            EmptyPrompt(
                icon = R.drawable.ic_image,
                title = "Change pictures",
                body = "Turn pictures into JPG, PNG or WebP, change their size in pixels, or fit them to a file size.",
                button = "Choose pictures",
                modifier = Modifier.padding(padding),
                onClick = choose,
            )
        } else {
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
                for (item in items) {
                    ListItem(
                        headlineContent = { Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { if (item.size >= 0) Text(formatSize(item.size)) },
                        trailingContent = { ToolButton(R.drawable.ic_close, "Remove ${item.name}") { model.remove(item.id) } },
                    )
                    HorizontalDivider()
                }
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    OutlinedButton(onClick = choose) { Text("Add more pictures") }
                    Options(choice, model::change)
                    if (items.size == 1) {
                        NameField(name, { name = it }, suffix = "")
                    } else {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it.take(100) },
                            singleLine = true,
                            label = { Text("Folder name") },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Hint("The new pictures don’t carry the place, date or camera details of the originals.")
                }
            }
        }
    }

    WorkHost(
        work = work,
        runningText = "Saving pictures",
        onCancel = model::cancel,
        onDismiss = model::dismissWork,
        onDone = {
            model.reset()
            onBack()
        },
    )
}

@Composable
private fun Options(choice: ResizeChoice, change: ((ResizeChoice) -> ResizeChoice) -> Unit) {
    Text("Format", style = MaterialTheme.typography.titleSmall)
    Choices(NewFormat.entries.map { it to it.label }, choice.format) { format -> change { it.copy(format = format) } }
    ValueSlider("Quality: ${choice.quality}", "Quality", choice.quality, ResizeChoice.QUALITIES) { value ->
        change { it.copy(quality = value) }
    }
    Hint("Quality counts for JPG and WebP. PNG keeps every detail.")

    Text("Size in pixels", style = MaterialTheme.typography.titleSmall)
    Choices(NewSize.entries.map { it to it.label }, choice.size) { size -> change { it.copy(size = size) } }
    when (choice.size) {
        NewSize.SAME -> Unit
        NewSize.PERCENT -> ValueSlider(
            "${choice.percent}% of the original width and height", "Percent", choice.percent, ResizeChoice.PERCENTS,
        ) { value -> change { it.copy(percent = value) } }
        NewSize.PIXELS -> {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Width", choice.width, Modifier.weight(1f)) { typed -> change { it.copy(width = typed) } }
                NumberField("Height", choice.height, Modifier.weight(1f)) { typed -> change { it.copy(height = typed) } }
            }
            Hint("Leave one empty to keep the shape. With both, the edges are trimmed so nothing is stretched.")
        }
    }

    Text("File size in KB", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        NumberField("At least", choice.atLeast, Modifier.weight(1f)) { typed -> change { it.copy(atLeast = typed) } }
        NumberField("At most", choice.atMost, Modifier.weight(1f)) { typed -> change { it.copy(atMost = typed) } }
    }
    val problem = choice.problem
    if (problem != null) {
        Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    } else {
        Hint("Optional. Useful for forms that ask for a picture between two sizes.")
    }
}

@Composable
private fun NumberField(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { typed -> onChange(typed.filter(Char::isDigit).take(5)) },
        singleLine = true,
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier,
    )
}
