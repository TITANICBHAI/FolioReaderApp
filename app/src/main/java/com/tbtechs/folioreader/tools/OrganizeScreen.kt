package com.tbtechs.folioreader.tools

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.reader.PasswordDialog
import com.tbtechs.folioreader.ui.BarAction
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.ToolButton
import kotlin.math.roundToInt

@Composable
fun OrganizeScreen(model: OrganizeModel, onBack: () -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    val work by model.work.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.choose(uri)
    }
    var saving by rememberSaveable { mutableStateOf(false) }
    var moving by rememberSaveable { mutableStateOf(false) }
    var discarding by rememberSaveable { mutableStateOf(false) }
    val snackbars = remember { SnackbarHostState() }

    LaunchedEffect(state.message) {
        state.message?.let {
            snackbars.showSnackbar(it)
            model.messageShown()
        }
    }

    val leave: () -> Unit = {
        when {
            work is Work.Running || state.adding -> Unit
            state.stage == Stage.Editing && state.canUndo -> discarding = true
            else -> {
                model.reset()
                onBack()
            }
        }
    }
    BackHandler(onBack = leave)

    when (val stage = state.stage) {
        Stage.Empty -> ToolScaffold("Organize pages", leave) { padding ->
            EmptyPrompt(
                icon = R.drawable.ic_pages,
                title = "Rearrange a PDF",
                body = "Turn pages, delete them, add more or put them in a new order. Your original file is never changed.",
                button = "Choose a PDF",
                modifier = Modifier.padding(padding),
            ) { picker.launch(arrayOf("application/pdf")) }
        }
        Stage.Opening -> ToolScaffold("Organize pages", leave) { padding ->
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        }
        is Stage.Password -> {
            ToolScaffold("Organize pages", leave) { padding ->
                Box(Modifier.fillMaxSize().padding(padding))
            }
            PasswordDialog(wrong = stage.wrong, onSubmit = model::unlock, onCancel = model::reset)
        }
        is Stage.Failed -> ToolScaffold("Organize pages", leave) { padding ->
            EmptyPrompt(
                icon = R.drawable.ic_warning,
                title = "This PDF can’t be used here",
                body = stage.message,
                button = "Choose another PDF",
                modifier = Modifier.padding(padding),
            ) { picker.launch(arrayOf("application/pdf")) }
        }
        Stage.Editing -> Editor(
            model = model,
            state = state,
            snackbars = snackbars,
            onLeave = leave,
            onSave = { saving = true },
            onMove = { moving = true },
        )
    }

    if (saving) {
        SaveDialog(
            state = state,
            onSave = { name, only ->
                saving = false
                model.save(name, only)
            },
            onDismiss = { saving = false },
        )
    }
    if (moving) {
        MoveToDialog(
            count = state.pages.size,
            onMove = {
                moving = false
                model.moveTo(it)
            },
            onDismiss = { moving = false },
        )
    }
    if (discarding) {
        AlertDialog(
            onDismissRequest = { discarding = false },
            title = { Text("Leave without saving?") },
            text = { Text("The changes you made to the pages will be lost.") },
            confirmButton = {
                TextButton(onClick = {
                    discarding = false
                    model.reset()
                    onBack()
                }) { Text("Leave") }
            },
            dismissButton = { TextButton(onClick = { discarding = false }) { Text("Keep editing") } },
        )
    }

    WorkHost(
        work = work,
        runningText = "Saving the new PDF",
        onCancel = null,
        onDismiss = model::dismissWork,
        onDone = model::dismissWork,
    )
}

@Composable
private fun Editor(
    model: OrganizeModel,
    state: OrganizeState,
    snackbars: SnackbarHostState,
    onLeave: () -> Unit,
    onSave: () -> Unit,
    onMove: () -> Unit,
) {
    val picked = state.selected.size
    ToolScaffold(
        title = state.name,
        onBack = onLeave,
        snackbars = snackbars,
        actions = {
            ToolButton(R.drawable.ic_undo, "Undo", enabled = state.canUndo && !state.adding) { model.undo() }
            AddPages(model, enabled = !state.adding)
            if (picked == 0) {
                ToolButton(R.drawable.ic_select_all, "Select all pages") { model.selectAll() }
            } else {
                ToolButton(R.drawable.ic_deselect, "Clear selection") { model.selectNone() }
            }
            TextButton(onClick = onSave, enabled = !state.adding) { Text("Save") }
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    Text(
                        if (state.adding) {
                            "Adding pages…"
                        } else if (picked == 0) {
                            "${countOf(state.pages.size, "page")} · tap pages to select them"
                        } else {
                            "${countOf(picked, "page")} selected of ${state.pages.size}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    )
                    Row(Modifier.fillMaxWidth()) {
                        val any = picked > 0
                        BarAction(R.drawable.ic_rotate_left, "Left", Modifier.weight(1f), any, "Rotate left") { model.rotate(-1) }
                        BarAction(R.drawable.ic_rotate_right, "Right", Modifier.weight(1f), any, "Rotate right") { model.rotate(1) }
                        BarAction(R.drawable.ic_move_up, "Earlier", Modifier.weight(1f), any, "Move earlier") { model.move(-1) }
                        BarAction(R.drawable.ic_move_down, "Later", Modifier.weight(1f), any, "Move later") { model.move(1) }
                        BarAction(R.drawable.ic_move_to, "Move to", Modifier.weight(1f), any, "Move to a page number") { onMove() }
                        BarAction(R.drawable.ic_delete, "Delete", Modifier.weight(1f), any, "Delete pages") { model.delete() }
                    }
                }
            }
        },
    ) { padding ->
        LazyVerticalGrid(
            columns = GridCells.Adaptive(104.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            itemsIndexed(state.pages, key = { _, entry -> entry.source }) { index, entry ->
                PageTile(
                    model = model,
                    entry = entry,
                    number = index + 1,
                    selected = entry.source in state.selected,
                    onToggle = { model.toggle(entry.source) },
                )
            }
        }
    }
}

/** The button that adds pages from another PDF, a picture, or an empty one. */
@Composable
private fun AddPages(model: OrganizeModel, enabled: Boolean) {
    var open by remember { mutableStateOf(false) }
    val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.addPdf(uri)
    }
    val picture = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.addPicture(uri)
    }
    Box {
        ToolButton(R.drawable.ic_add, "Add pages", enabled = enabled) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = { Text("Pages from a PDF") },
                onClick = {
                    open = false
                    pdf.launch(arrayOf("application/pdf"))
                },
            )
            DropdownMenuItem(
                text = { Text("A picture") },
                onClick = {
                    open = false
                    picture.launch(arrayOf("image/*"))
                },
            )
            DropdownMenuItem(
                text = { Text("A blank page") },
                onClick = {
                    open = false
                    model.addBlank()
                },
            )
        }
    }
}

@Composable
private fun PageTile(model: OrganizeModel, entry: PageEntry, number: Int, selected: Boolean, onToggle: () -> Unit) {
    val image by produceState<Bitmap?>(model.cached(entry.source), entry.source) {
        if (value == null) value = model.thumbnail(entry.source)
    }
    val turned = entry.turns % 2 != 0
    val aspect = model.aspect(entry.source).let { if (turned) 1f / it else it }.coerceIn(0.4f, 2.5f)
    val primary = MaterialTheme.colorScheme.primary
    Column(
        Modifier
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() })
            .semantics { contentDescription = "Page $number" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(aspect).background(Color.White)
                .border(if (selected) 3.dp else 1.dp, if (selected) primary else MaterialTheme.colorScheme.outlineVariant),
        ) {
            val bitmap = image
            if (bitmap != null) {
                val picture = remember(bitmap) { bitmap.asImageBitmap() }
                Canvas(Modifier.fillMaxSize()) {
                    // The picture is drawn upright in a box with the sides swapped, then the box is turned.
                    val width = if (turned) size.height else size.width
                    val height = if (turned) size.width else size.height
                    rotate(entry.turns * 90f) {
                        drawImage(
                            picture,
                            dstOffset = IntOffset(((size.width - width) / 2).roundToInt(), ((size.height - height) / 2).roundToInt()),
                            dstSize = IntSize(width.roundToInt(), height.roundToInt()),
                            filterQuality = FilterQuality.Medium,
                        )
                    }
                }
            }
            if (selected) {
                Box(Modifier.align(Alignment.TopStart).padding(4.dp).background(Color.White, CircleShape)) {
                    Icon(painterResource(R.drawable.ic_select), null, Modifier.size(24.dp), tint = primary)
                }
            }
        }
        Text("$number", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 4.dp))
    }
}

@Composable
private fun SaveDialog(state: OrganizeState, onSave: (String, Boolean) -> Unit, onDismiss: () -> Unit) {
    var name by rememberSaveable { mutableStateOf(state.name.substringBeforeLast('.') + " (edited)") }
    var only by rememberSaveable { mutableStateOf(false) }
    val picked = state.selected.size
    val partial = picked in 1 until state.pages.size
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Save as a new PDF") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NameField(name, { name = it })
                if (partial) {
                    Choices(
                        listOf(false to "All ${state.pages.size} pages", true to "Only the $picked selected"),
                        only,
                    ) { only = it }
                }
                Text(
                    "Your original file is not changed." +
                        if (state.encrypted) " The new file will not have a password." else "",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, only && partial) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun MoveToDialog(count: Int, onMove: (Int) -> Unit, onDismiss: () -> Unit) {
    var typed by rememberSaveable { mutableStateOf("") }
    val target = typed.toIntOrNull()?.takeIf { it in 1..count }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Move to page") },
        text = {
            OutlinedTextField(
                value = typed,
                onValueChange = { typed = it.filter(Char::isDigit).take(6) },
                singleLine = true,
                label = { Text("Page number, 1 to $count") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { target?.let(onMove) }),
            )
        },
        confirmButton = { TextButton(onClick = { target?.let(onMove) }, enabled = target != null) { Text("Move") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
