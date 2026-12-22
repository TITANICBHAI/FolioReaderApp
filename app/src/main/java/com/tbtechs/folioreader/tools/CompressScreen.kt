package com.tbtechs.folioreader.tools

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.reader.PasswordDialog
import com.tbtechs.folioreader.ui.Choices
import kotlin.math.roundToInt

private const val TITLE = "Compress PDF"

@Composable
fun CompressScreen(model: CompressModel, onBack: () -> Unit) {
    val source by model.source.collectAsStateWithLifecycle()
    val choice by model.choice.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.open(uri)
    }
    val choose: () -> Unit = { picker.launch(arrayOf("application/pdf")) }
    val leave: () -> Unit = {
        if (work !is Work.Running) {
            model.reset()
            onBack()
        }
    }
    BackHandler(onBack = leave)

    when (val current = source) {
        CompressSource.None -> ToolScaffold(TITLE, leave) { padding ->
            EmptyPrompt(
                icon = R.drawable.ic_compress,
                title = "Make a PDF smaller",
                body = "Pictures and scans inside it are stored again at a size you choose. " +
                    "Text stays sharp and searchable, and your original file is not touched.",
                button = "Choose a PDF",
                modifier = Modifier.padding(padding),
                onClick = choose,
            )
        }
        CompressSource.Checking -> ToolScaffold(TITLE, leave) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        is CompressSource.Locked -> {
            ToolScaffold(TITLE, leave) { padding -> Box(Modifier.fillMaxSize().padding(padding)) }
            PasswordDialog(wrong = current.wrong, onSubmit = model::unlock, onCancel = model::reset)
        }
        is CompressSource.Refused -> ToolScaffold(TITLE, leave) { padding ->
            EmptyPrompt(
                icon = R.drawable.ic_warning,
                title = "This PDF can’t be used here",
                body = current.message,
                button = "Choose another PDF",
                modifier = Modifier.padding(padding),
                onClick = choose,
            )
        }
        is CompressSource.Ready -> CompressOptions(current, choice, model, leave, choose)
    }

    WorkHost(
        work = work,
        runningText = "Compressing",
        onCancel = model::cancel,
        onDismiss = model::dismissWork,
        onDone = {
            model.reset()
            onBack()
        },
    )
}

@Composable
private fun CompressOptions(
    file: CompressSource.Ready,
    choice: CompressChoice,
    model: CompressModel,
    onLeave: () -> Unit,
    onChoose: () -> Unit,
) {
    val stem = file.name.removeSuffix(".pdf").removeSuffix(".PDF")
    var name by rememberSaveable(file.name) { mutableStateOf("$stem (smaller)") }
    ToolScaffold(
        title = TITLE,
        onBack = onLeave,
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Button(
                    onClick = { model.compress(name) },
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(16.dp),
                ) { Text("Compress") }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column {
                Text(file.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val size = formatSize(file.size)
                Text(
                    countOf(file.pages, "page") + if (size.isEmpty()) "" else " · $size",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            OutlinedButton(onClick = onChoose) { Text("Choose another PDF") }

            Text("How much", style = MaterialTheme.typography.titleSmall)
            Choices(Strength.entries.map { it to it.label }, choice.strength) { strength ->
                model.change { it.copy(strength = strength) }
            }
            Text(
                choice.strength.explanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (choice.strength == Strength.CUSTOM) {
                ValueSlider("Picture quality: ${choice.quality}", "Picture quality", choice.quality, CompressChoice.QUALITIES) { value ->
                    model.change { it.copy(quality = value) }
                }
                ValueSlider("Resolution: ${choice.dpi} dots per inch", "Resolution", choice.dpi, CompressChoice.RESOLUTIONS) { value ->
                    model.change { it.copy(dpi = value) }
                }
            }
            Text(
                "A digital signature in the file will no longer count as valid in the smaller copy.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            NameField(name, { name = it })
        }
    }
}

@Composable
private fun ValueSlider(label: String, description: String, value: Int, range: IntRange, onChange: (Int) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.semantics { contentDescription = description },
        )
    }
}
