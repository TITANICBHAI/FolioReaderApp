package com.tbtechs.folioreader.tools

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.SwitchRow
import com.tbtechs.folioreader.ui.ToolButton

@Composable
fun ResizeScreen(model: ResizeModel, onBack: () -> Unit) {
    val items by model.items.collectAsStateWithLifecycle()
    val choice by model.choice.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val dimensions by model.dimensions.collectAsStateWithLifecycle()
    val estimate by model.estimate.collectAsStateWithLifecycle()
    val formats by model.formats.collectAsStateWithLifecycle()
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
    val first = rememberPicture(items.firstOrNull()?.uri)
    val scroll = rememberScrollState()
    var headerHeight by remember { mutableIntStateOf(0) }
    val headerGone by remember(scroll) { derivedStateOf { scroll.value > headerHeight } }
    // What the chosen pictures are, by the endings of their names.
    val kinds = items.map { it.name.substringAfterLast('.', "").uppercase() }.distinct()
    val was = kinds.singleOrNull()?.takeIf { it.length in 2..4 } ?: if (items.size == 1) "Picture" else "Pictures"
    val becomes = when (choice.format) {
        NewFormat.SAME -> was
        NewFormat.ICO -> "Icon"
        else -> choice.format.label
    }
    val ends = if (items.isEmpty()) {
        Ends("Picture", R.drawable.ic_image, "New picture", R.drawable.ic_image)
    } else {
        Ends(was, R.drawable.ic_image, becomes, R.drawable.ic_image)
    }

    ToolScaffold(
        title = "Convert and resize pictures",
        onBack = leave,
        bottomBar = {
            if (items.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EstimateLine(estimate, items.sumOf { it.size.coerceAtLeast(0) }, withSize = headerGone)
                        Button(
                            onClick = { model.convert(name) },
                            enabled = choice.problem == null,
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Save " + countOf(items.size, "picture")) }
                    }
                }
            }
        },
    ) { padding ->
        if (items.isEmpty()) {
            ChooseFirst(
                ends.from(), ends.to(), onSwap = null,
                title = "Change pictures",
                body = "Turn pictures into JPG, PNG, WebP, GIF, BMP, TIFF or icons, change their size in pixels, " +
                    "or fit them to a file size.",
                button = "Choose pictures",
                modifier = Modifier.padding(padding),
                onClick = choose,
            )
        } else {
            Column(Modifier.fillMaxSize().padding(padding).verticalScroll(scroll)) {
                val bytes = items.sumOf { it.size.coerceAtLeast(0) }
                val shape = items.singleOrNull()?.let { dimensions[it.id] }
                // Trimming to an exact size changes what is in the picture, so the old one would mislead.
                val trimmed = choice.size == NewSize.PIXELS && !choice.keepShape
                FromTo(
                    ends.from(
                        first,
                        items.singleOrNull()?.name,
                        listOfNotNull(
                            if (items.size > 1) countOf(items.size, "picture") else null,
                            formatSize(bytes).ifEmpty { null },
                            shape?.let { "${it.first} × ${it.second} pixels" },
                        ),
                    ),
                    ends.to(first.takeIf { !trimmed }, sizeLines(estimate)),
                    onSwap = null,
                    Modifier.padding(16.dp).onSizeChanged { headerHeight = it.height },
                )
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
                    Options(choice, formats, dimensions[items.first().id], items.size > 1, model::change)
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Options(
    choice: ResizeChoice,
    formats: List<NewFormat>,
    first: Pair<Int, Int>?,
    several: Boolean,
    change: ((ResizeChoice) -> ResizeChoice) -> Unit,
) {
    Text("Format", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (format in formats) {
            FilterChip(
                selected = choice.format == format,
                onClick = { change { it.copy(format = format) } },
                label = { Text(format.label) },
            )
        }
    }
    if (choice.format.hasQuality) {
        ValueSlider("Quality: ${choice.quality}", "Quality", choice.quality, ResizeChoice.QUALITIES) { value ->
            change { it.copy(quality = value) }
        }
        Hint("Quality does not change PNG pictures, which keep every detail.")
    } else if (choice.format == NewFormat.GIF) {
        Hint("A GIF holds only 256 colours, so photos look grainy.")
    } else if (choice.format == NewFormat.ICO) {
        Hint("An icon can be at most 256 pixels on a side.")
    }

    Text("Size in pixels", style = MaterialTheme.typography.titleSmall)
    Choices(NewSize.entries.map { it to it.label }, choice.size) { size -> change { it.copy(size = size) } }
    when (choice.size) {
        NewSize.SAME -> Unit
        NewSize.PERCENT -> ValueSlider(
            "${choice.percent}% of the original width and height", "Percent", choice.percent, ResizeChoice.PERCENTS,
        ) { value -> change { it.copy(percent = value) } }
        NewSize.PIXELS -> {
            SwitchRow("Keep the shape", choice.keepShape) { keep -> change { it.withShapeKept(keep) } }
            val (width, height) = if (first == null) choice.width to choice.height else choice.boxes(first.first, first.second)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                NumberField("Width", width, Modifier.weight(1f)) { typed -> change { it.withWidth(typed) } }
                NumberField("Height", height, Modifier.weight(1f)) { typed -> change { it.withHeight(typed) } }
            }
            Hint(
                when {
                    !choice.keepShape -> "You get exactly this size. The edges are trimmed so nothing is stretched."
                    several -> "Type one side. Each picture keeps its own shape; the other side shown is the first one’s."
                    else -> "Type one side and the other fills in."
                },
            )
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
