package com.tbtechs.folioreader.tools

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.reader.PasswordDialog

/** What the screen of a tool that works on one file says. */
class OneFileText(
    val title: String,
    @param:DrawableRes val icon: Int,
    val heading: String,
    val body: String,
    /** The button that runs the tool. */
    val action: String,
    val running: String,
    /** How the new file's name ends. */
    val suffix: String = ".pdf",
    /** What the person picks, in the words of the buttons. */
    val thing: String = "PDF",
    val types: Array<String> = arrayOf(PDF_TYPE),
    /** For tools that make one kind of file from another: the two are shown side by side at the top. */
    val ends: Ends? = null,
)

/** Choose a file, set what the tool needs, run it. */
@Composable
fun OneFileScreen(
    model: OneFileModel,
    text: OneFileText,
    onBack: () -> Unit,
    onRun: (name: String) -> Unit,
    defaultName: (Picked.Ready) -> String,
    canRun: (Picked.Ready) -> Boolean = { true },
    estimate: Estimate = Estimate.None,
    /** Whether to show the chosen file's size beside the estimate, as for a smaller copy of it. */
    compareSizes: Boolean = false,
    /** Turns the conversion round; the arrow between the two sides does it. */
    onSwap: (() -> Unit)? = null,
    /** Whether the first page is also what the new file will look like. */
    looksSame: Boolean = false,
    options: @Composable ColumnScope.(Picked.Ready) -> Unit = {},
) {
    val source by model.source.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.open(uri)
    }
    val choose: () -> Unit = { picker.launch(text.types) }
    val leave: () -> Unit = {
        if (work !is Work.Running) {
            model.reset()
            onBack()
        }
    }
    BackHandler(onBack = leave)
    val preview by model.preview.collectAsStateWithLifecycle()
    val ends = text.ends

    when (val current = source) {
        Picked.None -> ToolScaffold(text.title, leave) { padding ->
            if (ends != null) {
                ChooseFirst(
                    ends.from(), ends.to(), onSwap, text.heading, text.body,
                    "Choose a ${text.thing}", Modifier.padding(padding), onClick = choose,
                )
            } else {
                EmptyPrompt(
                    icon = text.icon,
                    title = text.heading,
                    body = text.body,
                    button = "Choose a ${text.thing}",
                    modifier = Modifier.padding(padding),
                    onClick = choose,
                )
            }
        }
        Picked.Checking -> ToolScaffold(text.title, leave) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        is Picked.Locked -> {
            ToolScaffold(text.title, leave) { padding -> Box(Modifier.fillMaxSize().padding(padding)) }
            PasswordDialog(wrong = current.wrong, onSubmit = model::unlock, onCancel = model::reset)
        }
        is Picked.Refused -> ToolScaffold(text.title, leave) { padding ->
            if (ends != null) {
                ChooseFirst(
                    ends.from(), ends.to(), onSwap, "This ${text.thing} can’t be used here", current.message,
                    "Choose another ${text.thing}", Modifier.padding(padding), onClick = choose,
                )
            } else {
                EmptyPrompt(
                    icon = R.drawable.ic_warning,
                    title = "This ${text.thing} can’t be used here",
                    body = current.message,
                    button = "Choose another ${text.thing}",
                    modifier = Modifier.padding(padding),
                    onClick = choose,
                )
            }
        }
        is Picked.Ready -> {
            var name by rememberSaveable(current.name) { mutableStateOf(defaultName(current)) }
            val scroll = rememberScrollState()
            var headerHeight by remember { mutableIntStateOf(0) }
            // Once the two sides have scrolled away, the size is said next to the button instead.
            val headerGone by remember(scroll) { derivedStateOf { scroll.value > headerHeight } }
            val before = if (compareSizes) current.size else 0
            ToolScaffold(
                title = text.title,
                onBack = leave,
                bottomBar = {
                    Surface(tonalElevation = 3.dp) {
                        Column(Modifier.navigationBarsPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            EstimateLine(estimate, before, withSize = ends == null || headerGone)
                            Button(
                                onClick = { onRun(name) },
                                enabled = canRun(current),
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text(text.action) }
                        }
                    }
                },
            ) { padding ->
                Column(
                    Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    val size = formatSize(current.size)
                    if (ends != null) {
                        FromTo(
                            ends.from(preview, current.name, listOfNotNull(countOf(current.pages, "page"), size.ifEmpty { null })),
                            ends.to(preview.takeIf { looksSame }, sizeLines(estimate)),
                            onSwap,
                            Modifier.onSizeChanged { headerHeight = it.height },
                            onPick = choose,
                        )
                    } else {
                        Column {
                            Text(current.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(
                                countOf(current.pages, "page") + if (size.isEmpty()) "" else " · $size",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    OutlinedButton(onClick = choose) { Text("Choose another ${text.thing}") }
                    options(current)
                    NameField(name, { name = it }, suffix = text.suffix)
                }
            }
        }
    }

    WorkHost(
        work = work,
        runningText = text.running,
        onCancel = model::cancel,
        onDismiss = model::dismissWork,
        onDone = {
            model.reset()
            onBack()
        },
    )
}
