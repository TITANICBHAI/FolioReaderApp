package com.tbtechs.folioreader.tools

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.pdfkit.NumberFormat
import com.tbtechs.folioreader.pdfkit.NumberPlace
import com.tbtechs.folioreader.ui.Choices
import com.tbtechs.folioreader.ui.SwitchRow

/** The pages a tool should work on, as typed; blank means all of them. */
@Composable
fun PagesField(typed: String, count: Int, onChange: (String) -> Unit) {
    val readable = PageRanges.parse(typed, count) != null
    OutlinedTextField(
        value = typed,
        onValueChange = { onChange(it.take(200)) },
        singleLine = true,
        label = { Text("Pages") },
        placeholder = { Text("All pages") },
        isError = !readable,
        supportingText = {
            Text(if (readable) "For example 1-3, 8" else "Use numbers from 1 to $count, like 1-3, 8")
        },
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun Label(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall)
}

// ------------------------------------------------------------------ split

private val SPLIT = OneFileText(
    title = "Split PDF",
    icon = R.drawable.ic_split,
    heading = "Cut a PDF into several files",
    body = "Name the pages for each new file, or cut it every few pages. Your original file is not touched.",
    action = "Split",
    running = "Splitting",
    suffix = "",
)

@Composable
fun SplitScreen(model: SplitModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(
        model, SPLIT, onBack,
        onRun = model::split,
        defaultName = { it.stem },
        canRun = { choice.parts(it.pages).isSuccess },
    ) { file ->
        Choices(SplitMode.entries.map { it to it.label }, choice.mode) { mode -> model.change { it.copy(mode = mode) } }
        val parts = choice.parts(file.pages)
        val outcome = parts.fold(
            onSuccess = { countOf(it.size, "new file") + ", saved together in a folder." },
            onFailure = { it.message.orEmpty() },
        )
        if (choice.mode == SplitMode.RANGES) {
            OutlinedTextField(
                value = choice.ranges,
                onValueChange = { typed -> model.change { it.copy(ranges = typed.take(500)) } },
                singleLine = true,
                label = { Text("Pages for each file") },
                placeholder = { Text("1-3, 4-6, 7") },
                supportingText = { Text("Each part between commas becomes one file. $outcome") },
                modifier = Modifier.fillMaxWidth(),
            )
        } else {
            OutlinedTextField(
                value = choice.every,
                onValueChange = { typed -> model.change { it.copy(every = typed.filter(Char::isDigit).take(5)) } },
                singleLine = true,
                label = { Text("Pages in each file") },
                supportingText = { Text(outcome) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// ------------------------------------------------------------------ password

private val PROTECT = OneFileText(
    title = "Add password",
    icon = R.drawable.ic_lock,
    heading = "Lock a PDF with a password",
    body = "Makes a copy that only opens with your password, encrypted with 256-bit AES.",
    action = "Add password",
    running = "Locking the file",
)

@Composable
fun ProtectScreen(model: ProtectModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(
        model, PROTECT, onBack,
        onRun = model::protect,
        defaultName = { "${it.stem} (locked)" },
        canRun = { choice.problem == null },
    ) {
        PasswordField("Password", choice.password, error = null) { typed -> model.change { it.copy(password = typed) } }
        PasswordField(
            "Password again", choice.again,
            error = choice.problem.takeIf { choice.again.isNotEmpty() },
        ) { typed -> model.change { it.copy(again = typed) } }
        Label("With the password, people may")
        SwitchRow("Print", choice.printing) { on -> model.change { it.copy(printing = on) } }
        SwitchRow("Copy text and pictures", choice.copying) { on -> model.change { it.copy(copying = on) } }
        SwitchRow("Change the file", choice.changing) { on -> model.change { it.copy(changing = on) } }
        Hint("The password is what keeps the file private. The three switches are only requests that some programs ignore.")
    }
}

@Composable
private fun PasswordField(label: String, value: String, error: String?, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(127)) },
        singleLine = true,
        label = { Text(label) },
        isError = error != null,
        supportingText = error?.let { { Text(it) } },
        visualTransformation = if (value.isEmpty()) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth(),
    )
}

// ------------------------------------------------------------------ page numbers

private val NUMBERS = OneFileText(
    title = "Page numbers",
    icon = R.drawable.ic_numbers,
    heading = "Number the pages of a PDF",
    body = "Writes a number on every page, or on the pages you name.",
    action = "Add numbers",
    running = "Numbering pages",
)

private val PLACES = listOf(
    NumberPlace.TOP_LEFT to "Left",
    NumberPlace.TOP_CENTRE to "Centre",
    NumberPlace.TOP_RIGHT to "Right",
)

@Composable
fun PageNumbersScreen(model: PageNumbersModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    val style = choice.style
    OneFileScreen(
        model, NUMBERS, onBack,
        onRun = model::add,
        defaultName = { "${it.stem} (numbered)" },
        canRun = { PageRanges.parse(choice.pages, it.pages) != null },
    ) { file ->
        Label("Where")
        Choices(listOf(true to "Top", false to "Bottom"), style.place.top) { top ->
            val place = NumberPlace.entries.first { it.top == top && it.side == style.place.side }
            model.change { it.copy(style = it.style.copy(place = place)) }
        }
        Choices(PLACES.map { (place, label) -> place.side to label }, style.place.side) { side ->
            val place = NumberPlace.entries.first { it.top == style.place.top && it.side == side }
            model.change { it.copy(style = it.style.copy(place = place)) }
        }
        Label("Looks like")
        Choices(
            listOf(NumberFormat.PLAIN, NumberFormat.OF_TOTAL, NumberFormat.PAGE)
                .map { it to it.text(1, file.pages) },
            style.format,
        ) { format -> model.change { it.copy(style = it.style.copy(format = format)) } }
        SwitchRow("With “Page” and the total", style.format == NumberFormat.PAGE_OF_TOTAL) { on ->
            val format = if (on) NumberFormat.PAGE_OF_TOTAL else NumberFormat.PLAIN
            model.change { it.copy(style = it.style.copy(format = format)) }
        }
        ValueSlider("Letter size: ${style.size} points", "Letter size", style.size, 7..28) { size ->
            model.change { it.copy(style = it.style.copy(size = size)) }
        }
        OutlinedTextField(
            value = if (style.start == 0) "" else style.start.toString(),
            onValueChange = { typed ->
                val start = typed.filter(Char::isDigit).take(6).toIntOrNull() ?: 0
                model.change { it.copy(style = it.style.copy(start = start)) }
            },
            singleLine = true,
            label = { Text("First number") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth(),
        )
        PagesField(choice.pages, file.pages) { typed -> model.change { it.copy(pages = typed) } }
        Hint("To leave a cover page without a number, type for example 2-${file.pages}.")
    }
}

// ------------------------------------------------------------------ watermark

private val WATERMARK = OneFileText(
    title = "Watermark",
    icon = R.drawable.ic_watermark,
    heading = "Put words across your pages",
    body = "Such as “Draft”, “Copy” or your name, see-through over each page.",
    action = "Add watermark",
    running = "Adding the watermark",
)

@Composable
fun WatermarkScreen(model: WatermarkModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(
        model, WATERMARK, onBack,
        onRun = model::add,
        defaultName = { "${it.stem} (watermarked)" },
        canRun = { choice.text.isNotBlank() && PageRanges.parse(choice.pages, it.pages) != null },
    ) { file ->
        OutlinedTextField(
            value = choice.text,
            onValueChange = { typed -> model.change { it.copy(text = typed.replace('\n', ' ').take(60)) } },
            singleLine = true,
            label = { Text("Words") },
            modifier = Modifier.fillMaxWidth(),
        )
        Label("Colour")
        Choices(MarkColour.entries.map { it to it.label }, choice.colour) { colour ->
            model.change { it.copy(colour = colour) }
        }
        Label("Direction")
        Choices(listOf(true to "Slanted", false to "Level"), choice.slanted) { slanted ->
            model.change { it.copy(slanted = slanted) }
        }
        ValueSlider("Strength: ${choice.strength}%", "Strength", choice.strength, MarkChoice.STRENGTHS) { value ->
            model.change { it.copy(strength = value) }
        }
        ValueSlider("Size: ${choice.size}%", "Size", choice.size, MarkChoice.SIZES) { value ->
            model.change { it.copy(size = value) }
        }
        PagesField(choice.pages, file.pages) { typed -> model.change { it.copy(pages = typed) } }
    }
}

// ------------------------------------------------------------------ taking additions off

private val REMOVE_STAMPS = OneFileText(
    title = "Take off additions",
    icon = R.drawable.ic_delete,
    heading = "Take off what Folio added",
    body = "Get a copy without the page numbers, watermark or signature that Folio put on a PDF. " +
        "Anything else on the pages stays.",
    action = "Take off",
    running = "Cleaning the pages",
)

@Composable
fun RemoveStampsScreen(model: RemoveStampsModel, onBack: () -> Unit) {
    val choice by model.choice.collectAsStateWithLifecycle()
    OneFileScreen(
        model, REMOVE_STAMPS, onBack,
        onRun = model::remove,
        defaultName = { "${it.stem} (clean)" },
        canRun = { choice.removing.isNotEmpty() },
    ) {
        Label("Found on this PDF")
        for ((kind, pages) in choice.found) {
            SwitchRow("${kind.label} (${countOf(pages, "page")})", kind !in choice.leave) { on ->
                model.change { it.copy(leave = if (on) it.leave - kind else it.leave + kind) }
            }
        }
        Hint("Switch off anything you want to keep.")
    }
}
