package com.tbtechs.folioreader.tools

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.SwitchRow
import kotlinx.coroutines.launch

private val SIGN = OneFileText(
    title = "Sign PDF",
    icon = R.drawable.ic_sign,
    heading = "Put your signature on a PDF",
    body = "Draw it, type it or take it from a photo, then place it where it belongs.",
    action = "Sign",
    running = "Signing",
)

@Composable
fun SignScreen(model: SignModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val signature by model.signature.collectAsStateWithLifecycle()
    OneFileScreen(
        model, SIGN, onBack,
        onRun = model::sign,
        defaultName = { "${it.stem} (signed)" },
        canRun = { signature != null },
    ) { file ->
        var drawing by rememberSaveable { mutableStateOf(false) }
        var typing by rememberSaveable { mutableStateOf(false) }
        var noInk by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        val photo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) scope.launch { noInk = !model.usePhoto(uri) }
        }

        Text("Your signature", style = MaterialTheme.typography.titleSmall)
        Choices(Ink.entries.map { it to it.label }, choice.ink) { ink -> model.change { it.copy(ink = ink) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { drawing = true }) { Text("Draw") }
            OutlinedButton(onClick = { typing = true }) { Text("Type") }
            OutlinedButton(onClick = { photo.launch(arrayOf("image/*")) }) { Text("From a photo") }
        }
        if (noInk) {
            Text(
                "No signature could be found in that picture. Sign on plain light paper and photograph it close up.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        val mine = signature
        if (mine != null) {
            val stamp = remember(mine, choice.dated, choice.ink) { model.stamp(mine, choice) }
            SwitchRow("Write today’s date under it", choice.dated) { on -> model.change { it.copy(dated = on) } }

            val page = choice.pageOf(file.pages)
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { model.change { it.copy(page = page - 1) } }, enabled = page > 0) {
                    Text("Previous")
                }
                Text("Page ${page + 1} of ${file.pages}", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { model.change { it.copy(page = page + 1) } }, enabled = page < file.pages - 1) {
                    Text("Next")
                }
            }
            Placing(model, file, page, stamp, choice)
            Hint("Tap the page or drag the signature to move it.")
            ValueSlider(
                "Size: ${(choice.width * 100).toInt()}% of the page width", "Signature size",
                (choice.width * 100).toInt(), 8..80,
            ) { percent -> model.change { it.copy(width = percent / 100f) } }
            TextButton(onClick = model::forgetSignature) { Text("Forget this signature") }
            Hint("This places a picture of your signature. It is not a certificate-based digital signature.")
        }

        if (drawing) {
            DrawingPad(choice.ink, onCancel = { drawing = false }) { made ->
                model.use(made)
                noInk = false
                drawing = false
            }
        }
        if (typing) {
            TypeDialog(choice.ink, onCancel = { typing = false }) { made ->
                model.use(made)
                noInk = false
                typing = false
            }
        }
    }
}

/** The page with the signature on it, where it can be moved. */
@Composable
private fun Placing(
    model: SignModel,
    file: Picked.Ready,
    page: Int,
    signature: Bitmap,
    choice: SignChoice,
) {
    var picture by remember(file, page) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(file, page) { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth
        val widePixels = constraints.maxWidth
        LaunchedEffect(file, page, widePixels) {
            val drawn = model.preview(file, page, widePixels.coerceIn(1, 1440))
            picture = drawn
            failed = drawn == null
        }
        val shown = picture
        if (shown == null) {
            Text(if (failed) "This page can't be shown." else "Loading the page…")
            return@BoxWithConstraints
        }
        val high = wide * (shown.height.toFloat() / shown.width)
        val density = LocalDensity.current
        val pageSize = with(density) { IntSize(wide.roundToPx(), high.roundToPx()) }
        Box(
            Modifier
                .fillMaxWidth()
                .height(high)
                .border(1.dp, MaterialTheme.colorScheme.outlineVariant)
                .pointerInput(pageSize) {
                    detectTapGestures { at ->
                        model.change {
                            it.copy(
                                x = (at.x / pageSize.width).coerceIn(0f, 1f),
                                y = (at.y / pageSize.height).coerceIn(0f, 1f),
                            )
                        }
                    }
                },
        ) {
            Image(shown.asImageBitmap(), "Page ${page + 1}", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
            val inkWide = wide * choice.width
            val inkHigh = inkWide * (signature.height.toFloat() / signature.width)
            Image(
                signature.asImageBitmap(),
                "Your signature",
                Modifier
                    .offset(x = wide * choice.x - inkWide / 2, y = high * choice.y - inkHigh / 2)
                    .size(inkWide, inkHigh)
                    .border(1.dp, MaterialTheme.colorScheme.primary)
                    .pointerInput(pageSize) {
                        detectDragGestures { change, moved: Offset ->
                            change.consume()
                            model.change {
                                it.copy(
                                    x = (it.x + moved.x / pageSize.width).coerceIn(0f, 1f),
                                    y = (it.y + moved.y / pageSize.height).coerceIn(0f, 1f),
                                )
                            }
                        }
                    },
                contentScale = ContentScale.FillBounds,
            )
        }
    }
}

@Composable
private fun DrawingPad(ink: Ink, onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    val strokes = remember { mutableStateListOf<SnapshotStateList<InkPoint>>() }
    var pad by remember { mutableStateOf(IntSize.Zero) }
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth().padding(12.dp), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sign in the box", style = MaterialTheme.typography.titleMedium)
                Canvas(
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(2f)
                        .background(Color.White)
                        .border(1.dp, MaterialTheme.colorScheme.outline)
                        .onSizeChanged { pad = it }
                        .semantics { contentDescription = "Signature box" }
                        .pointerInput(Unit) {
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                val stroke = mutableStateListOf(InkPoint(down.position.x, down.position.y))
                                strokes.add(stroke)
                                drag(down.id) { change ->
                                    stroke.add(InkPoint(change.position.x, change.position.y))
                                    change.consume()
                                }
                            }
                        },
                ) {
                    val pen = Stroke(width = size.height / 40f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                    for (stroke in strokes) {
                        val path = Path()
                        stroke.forEachIndexed { index, point ->
                            if (index == 0) {
                                path.moveTo(point.x, point.y)
                                path.lineTo(point.x + 0.1f, point.y)
                            } else {
                                path.lineTo(point.x, point.y)
                            }
                        }
                        drawPath(path, Color(0xFF000000.toInt() or ink.rgb), style = pen)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { strokes.clear() }, enabled = strokes.isNotEmpty()) { Text("Clear") }
                    Box(Modifier.weight(1f))
                    TextButton(onClick = onCancel) { Text("Cancel") }
                    Button(
                        onClick = { Signature.drawn(strokes, pad.width, pad.height, ink)?.let(onDone) },
                        enabled = strokes.isNotEmpty(),
                    ) { Text("Use") }
                }
            }
        }
    }
}

@Composable
private fun TypeDialog(ink: Ink, onCancel: () -> Unit, onDone: (Bitmap) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val made = remember(name, ink) { Signature.typed(name, ink) }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text("Type your name") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.replace('\n', ' ').take(60) },
                    singleLine = true,
                    label = { Text("Name") },
                )
                if (made != null) {
                    Image(
                        made.asImageBitmap(), "How it will look",
                        Modifier.fillMaxWidth().height(72.dp).background(Color.White),
                        contentScale = ContentScale.Fit,
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { made?.let(onDone) }, enabled = made != null) { Text("Use") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}
