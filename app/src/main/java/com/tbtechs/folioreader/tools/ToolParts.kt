package com.tbtechs.folioreader.tools

import android.content.Context
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.reader.ReaderActivity
import com.tbtechs.folioreader.reader.mimeType
import com.tbtechs.folioreader.reader.sendFile
import com.tbtechs.folioreader.reader.shareableCopy
import com.tbtechs.folioreader.ui.ToolButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

enum class Tool {
    MERGE, ORGANIZE, SPLIT, PICTURES, RESIZE, COMPRESS, COMPRESS_SLIDES, COMPRESS_WORD, PROTECT, UNLOCK, SIGN, NUMBERS, WATERMARK, REMOVE_STAMPS,
    PDF_TO_PICTURES, PDF_TO_TEXT, PDF_TO_WORD, PDF_TO_SLIDES, WORD_TO_PDF, SLIDES_TO_PDF, TEXT_TO_PDF,
}

fun countOf(count: Int, one: String, many: String = one + "s") = if (count == 1) "1 $one" else "$count $many"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ToolScaffold(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    snackbars: SnackbarHostState? = null,
    actions: @Composable RowScope.() -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    content: @Composable (PaddingValues) -> Unit,
) {
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1) },
                navigationIcon = { ToolButton(R.drawable.ic_back, "Back", onClick = onBack) },
                actions = actions,
            )
        },
        bottomBar = bottomBar,
        snackbarHost = { if (snackbars != null) SnackbarHost(snackbars) },
        content = content,
    )
}

@Composable
fun EmptyPrompt(
    @DrawableRes icon: Int,
    title: String,
    body: String,
    button: String,
    modifier: Modifier = Modifier,
    /** Another way to start: its label and what it does. */
    second: Pair<String, () -> Unit>? = null,
    onClick: () -> Unit,
) {
    Column(
        modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(painterResource(icon), null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp))
        Text(
            body, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp),
        )
        Button(onClick = onClick) { Text(button) }
        if (second != null) {
            OutlinedButton(onClick = second.second, modifier = Modifier.padding(top = 8.dp)) { Text(second.first) }
        }
    }
}

@Composable
fun NameField(value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, suffix: String = ".pdf") {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(100)) },
        singleLine = true,
        label = { Text("File name") },
        suffix = { Text(suffix) },
        modifier = modifier.fillMaxWidth(),
    )
}

/** Shows what the work is doing: progress, the saved file, or what went wrong. */
@Composable
fun WorkHost(
    work: Work,
    runningText: String,
    onCancel: (() -> Unit)?,
    onDismiss: () -> Unit,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    when (work) {
        Work.Idle -> Unit
        is Work.Running -> AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text(runningText) },
            text = {
                if (work.total > 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        LinearProgressIndicator(progress = { work.done.toFloat() / work.total }, modifier = Modifier.fillMaxWidth())
                        Text("${work.done} of ${work.total}", style = MaterialTheme.typography.bodyMedium)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator(Modifier.size(32.dp))
                        Text("This can take a moment for big files.", style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = {},
            dismissButton = { if (onCancel != null) TextButton(onClick = onCancel) { Text("Cancel") } },
        )
        is Work.Done -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Saved") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(work.saved.name, style = MaterialTheme.typography.titleSmall)
                    val size = formatSize(work.saved.size)
                    Text(
                        "In your Downloads folder, inside “${PendingPdf.FOLDER}”" + if (size.isEmpty()) "." else " · $size.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    work.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    context.startActivity(ReaderActivity.intent(context, work.saved.uri, work.saved.name))
                }) { Text("Open") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { scope.launch { share(context, work.saved) } }) { Text("Share") }
                    TextButton(onClick = onDone) { Text("Done") }
                }
            },
        )
        is Work.SavedMany -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Saved") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "${work.count} files are in your Downloads folder, inside “${work.folder}”.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    work.note?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            },
            confirmButton = { TextButton(onClick = onDone) { Text("Done") } },
        )
        is Work.Unchanged -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Nothing to save") },
            text = { Text(work.message) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
        is Work.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("That didn’t work") },
            text = { Text(work.message) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
    }
}

private suspend fun share(context: Context, saved: SavedPdf) {
    val copy = try {
        withContext(Dispatchers.IO) { shareableCopy(context, saved.uri, saved.name) }
    } catch (e: IOException) {
        return
    } catch (e: RuntimeException) {
        return
    }
    sendFile(context, copy, mimeType(context, copy, saved.name))
}
