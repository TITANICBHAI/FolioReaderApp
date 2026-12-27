package com.tbtechs.folioreader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.core.content.IntentCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.home.FilesScreen
import com.tbtechs.folioreader.home.SettingsScreen
import com.tbtechs.folioreader.tools.MergeModel
import com.tbtechs.folioreader.tools.OrganizeModel
import com.tbtechs.folioreader.tools.PicturesModel
import com.tbtechs.folioreader.tools.Tool
import com.tbtechs.folioreader.tools.ToolHost
import com.tbtechs.folioreader.tools.ToolsHome
import com.tbtechs.folioreader.ui.FolioTheme
import kotlinx.coroutines.flow.MutableStateFlow

enum class Tab(val label: String, @DrawableRes val icon: Int) {
    FILES("Files", R.drawable.ic_files),
    TOOLS("Tools", R.drawable.ic_tools),
    SETTINGS("Settings", R.drawable.ic_settings),
}

/** Which tab and which tool are showing; kept across turning the phone. */
class MainModel : ViewModel() {
    val tab = MutableStateFlow(Tab.FILES)
    val tool = MutableStateFlow<Tool?>(null)
}

class MainActivity : ComponentActivity() {
    private val main: MainModel by viewModels()
    private val merge: MergeModel by viewModels()
    private val organize: OrganizeModel by viewModels()
    private val pictures: PicturesModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        // A turned phone gets the same intent again; its files were taken the first time.
        if (savedInstanceState == null) receive(intent)
        setContent {
            val settings by folio.settings.settings.collectAsStateWithLifecycle()
            FolioTheme(settings.theme) {
                val tab by main.tab.collectAsStateWithLifecycle()
                val tool by main.tool.collectAsStateWithLifecycle()
                val open = tool
                if (open != null) {
                    val models = ViewModelProvider(this)
                    ToolHost(open, merge, organize, pictures, models, onSwap = { main.tool.value = it }) {
                        main.tool.value = null
                    }
                } else {
                    BackHandler(enabled = tab != Tab.FILES) { main.tab.value = Tab.FILES }
                    Scaffold(
                        bottomBar = {
                            NavigationBar {
                                Tab.entries.forEach { entry ->
                                    NavigationBarItem(
                                        selected = entry == tab,
                                        onClick = { main.tab.value = entry },
                                        icon = { Icon(painterResource(entry.icon), contentDescription = null) },
                                        label = { Text(entry.label) },
                                    )
                                }
                            }
                        },
                    ) { padding ->
                        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                            when (tab) {
                                Tab.FILES -> FilesScreen(Modifier.fillMaxSize())
                                Tab.TOOLS -> ToolsHome(onOpen = { main.tool.value = it }, modifier = Modifier.fillMaxSize())
                                Tab.SETTINGS -> SettingsScreen(settings, Modifier.fillMaxSize())
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receive(intent)
    }

    /** Files sent from another app go straight into the tool that fits them. */
    private fun receive(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND_MULTIPLE) return
        val sent = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
        if (sent.isEmpty()) return
        main.tab.value = Tab.TOOLS
        val pdfs = sent.filter { isPdf(it) }
        if (pdfs.isNotEmpty()) {
            merge.reset()
            merge.add(pdfs)
            main.tool.value = Tool.MERGE
        } else {
            pictures.reset()
            pictures.add(sent)
            main.tool.value = Tool.PICTURES
        }
    }

    private fun isPdf(uri: Uri): Boolean =
        contentResolver.getType(uri) == "application/pdf" ||
            uri.lastPathSegment?.endsWith(".pdf", ignoreCase = true) == true
}
