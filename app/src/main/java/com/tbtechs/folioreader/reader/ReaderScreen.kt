package com.tbtechs.folioreader.reader

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.R
import com.tbtechs.folioreader.data.ScreenOrientation
import com.tbtechs.folioreader.data.Settings
import com.tbtechs.folioreader.data.formatSize
import com.tbtechs.folioreader.data.orientationChoiceApplies
import com.tbtechs.folioreader.doc.DocKind
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.doc.PageLink
import com.tbtechs.folioreader.ui.BarAction
import com.tbtechs.folioreader.ui.SurroundDark
import com.tbtechs.folioreader.ui.SurroundLight
import com.tbtechs.folioreader.ui.ToolButton
import com.tbtechs.folioreader.ui.isDark
import com.tbtechs.folioreader.viewer.ReaderListener
import com.tbtechs.folioreader.viewer.ReaderView
import com.tbtechs.folioreader.viewer.SelectionAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

private enum class Panel { CONTENTS, PAGES, VIEW }

private sealed interface Prompt {
    data object GoTo : Prompt
    class Info(val rows: List<Pair<String, String>>) : Prompt
    class Link(val address: String) : Prompt
}

@Composable
fun ReaderScreen(activity: ReaderActivity, model: ReaderViewModel, settings: Settings) {
    val surround = if (isDark(settings.theme)) SurroundDark else SurroundLight
    Box(Modifier.fillMaxSize().background(surround)) {
        when (val state = model.state) {
            ReaderState.Loading -> Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
                Text(
                    model.name, Modifier.padding(top = 16.dp), textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            is ReaderState.NeedsPassword -> PasswordDialog(state.wrong, model::unlock) { activity.finish() }

            is ReaderState.Failed -> Column(
                Modifier.align(Alignment.Center).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(
                    painterResource(R.drawable.ic_warning), contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                )
                Text(state.message, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground)
                TextButton(onClick = { activity.finish() }) { Text("Close") }
                if (model.isListed) {
                    TextButton(onClick = {
                        model.forgetFile()
                        activity.finish()
                    }) { Text("Remove from recent files") }
                }
            }

            is ReaderState.Ready -> DocumentScreen(activity, model, settings, state.document, surround)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun DocumentScreen(
    activity: ReaderActivity,
    model: ReaderViewModel,
    settings: Settings,
    document: Document,
    surround: Color,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var chrome by rememberSaveable { mutableStateOf(true) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var selecting by remember { mutableStateOf(false) }
    var current by remember { mutableIntStateOf(model.position?.page ?: 0) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    var menu by remember { mutableStateOf(false) }
    val entries by model.entries.collectAsStateWithLifecycle()
    val entry = entries.firstOrNull { it.uri == model.key }
    val bookmarks = entry?.bookmarks.orEmpty()
    val chosenOrientation = entry?.orientation
    val orientation = chosenOrientation ?: settings.orientation
    val orientationApplies = orientationChoiceApplies(context)
    val speaker = model.speaker

    fun say(message: String) {
        scope.launch { snackbar.showSnackbar(message) }
    }

    fun closeSearch() {
        searching = false
        model.endSearch()
    }

    val listener = remember(document) {
        object : ReaderListener {
            override fun onTap() {
                if (!searching) chrome = !chrome
            }

            override fun onPageChanged(page: Int) {
                current = page
            }

            override fun onLink(link: PageLink) {
                link.uri?.let { prompt = Prompt.Link(it) }
            }

            override fun onSelection(action: SelectionAction, text: String, truncated: Boolean) {
                if (text.isEmpty()) return
                val message = useSelection(context, speaker, action, text)
                if (truncated) say("Only the first part of the selection was taken.") else message?.let(::say)
            }

            override fun onNoText() {
                say("No text to select here. This page may be a scanned picture.")
            }

            override fun onSelectionChanged(active: Boolean) {
                selecting = active
            }
        }
    }

    // Bar sizes are fixed, hidden or not, so that pages never jump when the bars come and go.
    val density = LocalDensity.current
    val bars = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val barHeight = with(density) { 64.dp.roundToPx() }
    val topInset = bars.getTop(density) + barHeight
    val resting = bars.getBottom(density) + barHeight
    val bottomInset = if (searching) maxOf(resting, WindowInsets.ime.getBottom(density)) else resting
    val accent = MaterialTheme.colorScheme.primary.toArgb()

    AndroidView(
        factory = { viewContext ->
            ReaderView(viewContext, document, listener).also { view ->
                model.position?.let { view.restore(it) }
                activity.reader = view
            }
        },
        modifier = Modifier.fillMaxSize().windowInsetsPadding(bars.only(WindowInsetsSides.Horizontal)),
        onRelease = { view ->
            if (activity.reader === view) activity.reader = null
            view.shutdown {}
        },
        update = { view ->
            view.mode = settings.layout
            view.pageColors = settings.pageColors
            view.surroundColor = surround.toArgb()
            view.accentColor = accent
            view.setInsets(topInset, bottomInset)
        },
    )

    // ------------------------------------------------------------ what the screen does

    val immersive = !chrome && !searching && !speaker.reading
    val host = LocalView.current
    DisposableEffect(immersive) {
        val window = WindowCompat.getInsetsController(activity.window, host)
        window.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        if (immersive) window.hide(WindowInsetsCompat.Type.systemBars())
        onDispose { window.show(WindowInsetsCompat.Type.systemBars()) }
    }
    DisposableEffect(settings.keepScreenOn) {
        if (settings.keepScreenOn) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    LaunchedEffect(orientation) { activity.requestedOrientation = orientation.flag }

    val results = model.search
    LaunchedEffect(results.matches, results.current) {
        activity.reader?.showMatches(results.byPage, results.currentMatch)
    }
    LaunchedEffect(results.currentMatch) {
        results.currentMatch?.let { activity.reader?.reveal(it) }
    }
    LaunchedEffect(results.running, results.sawText) {
        if (!results.running && !results.sawText) say("This file has no text to search. It may be scanned.")
    }
    LaunchedEffect(speaker.page) {
        val spoken = speaker.page
        if (spoken >= 0 && spoken != current) activity.reader?.goToPage(spoken)
    }
    speaker.problem?.let { problem ->
        LaunchedEffect(problem) {
            snackbar.showSnackbar(problem)
            speaker.problem = null
        }
    }
    LaunchedEffect(document) {
        val notice = document.notice
        // Slides are small when held upright, so suggest sideways once ever. It is only a suggestion: nothing is
        // chosen for the file unless the person taps it.
        val offerSideways = !settings.sidewaysHintShown &&
            chosenOrientation == null && settings.orientation == ScreenOrientation.AUTO &&
            document.kind == DocKind.SLIDES && orientationApplies &&
            context.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        if (notice != null) {
            snackbar.showSnackbar(notice, withDismissAction = true, duration = SnackbarDuration.Long)
        } else if (offerSideways) {
            model.settings.update { it.copy(sidewaysHintShown = true) }
            val answer = snackbar.showSnackbar(
                "Slides read best sideways.", actionLabel = "Landscape", duration = SnackbarDuration.Long,
            )
            if (answer == SnackbarResult.ActionPerformed) model.chooseOrientation(ScreenOrientation.LANDSCAPE)
        }
    }

    BackHandler(enabled = searching) { closeSearch() }
    BackHandler(enabled = selecting) { activity.reader?.clearSelection() }

    // ------------------------------------------------------------ bars

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = chrome || searching,
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            val topInsets = bars.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
            val colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer)
            if (searching) {
                SearchBar(
                    results = results,
                    onQuery = { model.search(it, current) },
                    onStep = { by ->
                        model.stepMatch(by)
                        model.search.currentMatch?.let { activity.reader?.reveal(it) }
                    },
                    onClose = { closeSearch() },
                    insets = topInsets,
                )
            } else {
                TopAppBar(
                    title = { Text(model.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = { ToolButton(R.drawable.ic_back, "Back") { activity.finish() } },
                    actions = {
                        ToolButton(R.drawable.ic_search, "Search") {
                            activity.reader?.clearSelection()
                            searching = true
                        }
                        val marked = bookmarks.any { it.page == current }
                        ToolButton(
                            if (marked) R.drawable.ic_bookmark_filled else R.drawable.ic_bookmark,
                            if (marked) "Remove bookmark" else "Bookmark this page",
                        ) { model.toggleBookmark(current) }
                        Box {
                            ToolButton(R.drawable.ic_more, "More") { menu = true }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                MenuRow("Go to page", R.drawable.ic_open) {
                                    menu = false
                                    prompt = Prompt.GoTo
                                }
                                MenuRow("Share", R.drawable.ic_share) {
                                    menu = false
                                    val source = model.source ?: return@MenuRow
                                    val name = model.name
                                    scope.launch {
                                        try {
                                            val copy = withContext(Dispatchers.IO) { shareableCopy(context, source, name) }
                                            sendFile(context, copy, mimeType(context, source, name))
                                        } catch (e: IOException) {
                                            say("This file couldn’t be shared.")
                                        } catch (e: RuntimeException) {
                                            say("This file couldn’t be shared.")
                                        }
                                    }
                                }
                                MenuRow(
                                    if (document.canPrint) "Print" else "Printing not allowed",
                                    R.drawable.ic_print, document.canPrint,
                                ) {
                                    menu = false
                                    val source = model.source ?: return@MenuRow
                                    try {
                                        printDocument(activity, model.name, document, source, model.password)
                                    } catch (e: RuntimeException) {
                                        say("Printing isn’t available on this device.")
                                    }
                                }
                                MenuRow("File info", R.drawable.ic_info) {
                                    menu = false
                                    scope.launch {
                                        val rows = withContext(Dispatchers.IO) {
                                            buildList {
                                                add("Name" to model.name)
                                                add("Type" to document.kind.label)
                                                if (model.size >= 0) add("Size" to formatSize(model.size))
                                                add("Pages" to document.pageCount.toString())
                                                addAll(document.properties())
                                            }
                                        }
                                        prompt = Prompt.Info(rows)
                                    }
                                }
                            }
                        }
                    },
                    windowInsets = topInsets,
                    colors = colors,
                )
            }
        }

        AnimatedVisibility(
            visible = speaker.reading || (chrome && !searching),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(bars.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                        .height(64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (speaker.reading) {
                        Text(
                            if (speaker.page >= 0) "Reading page ${speaker.page + 1}" else "Reading selection",
                            Modifier.weight(1f).padding(start = 24.dp),
                        )
                        ToolButton(R.drawable.ic_stop, "Stop reading", Modifier.padding(end = 12.dp)) {
                            speaker.stop()
                        }
                    } else {
                        val each = Modifier.weight(1f)
                        BarAction(R.drawable.ic_contents, "Contents", each) { panel = Panel.CONTENTS }
                        BarAction(R.drawable.ic_pages, "${current + 1} / ${document.pageCount}", each) {
                            panel = Panel.PAGES
                        }
                        BarAction(R.drawable.ic_view, "View", each) { panel = Panel.VIEW }
                        BarAction(R.drawable.ic_speak, "Listen", each) { speaker.readFrom(document, current) }
                    }
                }
            }
        }

        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).padding(bottom = with(density) { bottomInset.toDp() }),
        )
    }

    when (panel) {
        Panel.CONTENTS -> ContentsSheet(
            document = document,
            bookmarks = bookmarks,
            currentPage = current,
            onOutline = { item ->
                panel = null
                val address = item.uri
                if (address != null) {
                    prompt = Prompt.Link(address)
                } else if (item.page >= 0) {
                    activity.reader?.goToPage(item.page, item.offset.coerceAtLeast(0f))
                }
            },
            onBookmark = {
                panel = null
                activity.reader?.goToPage(it)
            },
            onRemove = { model.removeBookmark(it) },
            onDismiss = { panel = null },
        )

        Panel.PAGES -> PagesSheet(
            document = document,
            currentPage = current,
            onPick = {
                panel = null
                activity.reader?.goToPage(it)
            },
            onDismiss = { panel = null },
        )

        Panel.VIEW -> ViewSheet(
            settings = settings,
            onChange = { change -> model.settings.update(change) },
            orientation = orientation,
            onOrientation = if (orientationApplies) model::chooseOrientation else null,
            onDismiss = { panel = null },
        )

        null -> {}
    }

    when (val open = prompt) {
        Prompt.GoTo -> GoToDialog(
            currentPage = current,
            pageCount = document.pageCount,
            onGo = {
                prompt = null
                activity.reader?.goToPage(it)
            },
            onDismiss = { prompt = null },
        )

        is Prompt.Info -> InfoDialog(open.rows) { prompt = null }

        is Prompt.Link -> LinkDialog(
            address = open.address,
            onOpen = {
                prompt = null
                if (!openLink(context, open.address)) say("This kind of link can’t be opened.")
            },
            onDismiss = { prompt = null },
        )

        null -> {}
    }
}

@Composable
private fun MenuRow(label: String, icon: Int, enabled: Boolean = true, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        enabled = enabled,
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchBar(
    results: SearchResults,
    onQuery: (String) -> Unit,
    onStep: (Int) -> Unit,
    onClose: () -> Unit,
    insets: WindowInsets,
) {
    var typed by rememberSaveable { mutableStateOf(results.query) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        if (typed.isEmpty()) runCatching { focus.requestFocus() }
    }
    TopAppBar(
        title = {
            TextField(
                value = typed,
                onValueChange = {
                    typed = it
                    onQuery(it)
                },
                placeholder = { Text("Search") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().focusRequester(focus),
            )
        },
        navigationIcon = { ToolButton(R.drawable.ic_close, "Close search", onClick = onClose) },
        actions = {
            val count = results.matches.size
            val status = when {
                results.query.isBlank() -> ""
                count == 0 -> if (results.running) "…" else "0"
                else -> "${results.current + 1} / $count" + if (results.running || count >= 5000) "+" else ""
            }
            Text(status, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            ToolButton(R.drawable.ic_up, "Previous match", enabled = count > 0) { onStep(-1) }
            ToolButton(R.drawable.ic_down, "Next match", enabled = count > 0) { onStep(1) }
        },
        windowInsets = insets,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    )
}

/** Does what was asked with selected text; returns a message to show, if any. */
private fun useSelection(context: Context, speaker: Speaker, action: SelectionAction, text: String): String? {
    try {
        when (action) {
            SelectionAction.COPY -> {
                context.getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Text", text))
                // Android 13 and later confirm a copy themselves.
                return if (Build.VERSION.SDK_INT < 33) "Copied" else null
            }

            SelectionAction.SHARE -> {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                context.startActivity(Intent.createChooser(send, null))
            }

            SelectionAction.SEARCH_WEB -> {
                val search = Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, text.take(500))
                context.startActivity(search)
            }

            SelectionAction.SPEAK -> speaker.speak(text)
        }
    } catch (e: ActivityNotFoundException) {
        return "No app on this phone can do that."
    } catch (e: RuntimeException) {
        // Very large selections can be more than the system will pass along.
        return "That selection is too large."
    }
    return null
}
