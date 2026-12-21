package com.tbtechs.folioreader.reader

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.core.content.IntentCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tbtechs.folioreader.ui.FolioTheme
import com.tbtechs.folioreader.viewer.ReaderView

class ReaderActivity : ComponentActivity() {
    private val model: ReaderViewModel by viewModels()

    /** The page view while it is on screen. */
    internal var reader: ReaderView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val uri = incoming(intent)
        if (uri == null) {
            finish()
            return
        }
        model.open(uri, intent.getStringExtra(EXTRA_NAME))
        // Before anything is drawn, so that a file kept sideways does not open upright first.
        requestedOrientation = model.orientation.flag
        setContent {
            val settings by model.settings.settings.collectAsStateWithLifecycle()
            FolioTheme(settings.theme) { ReaderScreen(this@ReaderActivity, model, settings) }
        }
    }

    override fun onStop() {
        super.onStop()
        reader?.let { model.savePosition(it.position()) }
        // Turning the screen off should not stop reading aloud; leaving for another app should.
        if (!isChangingConfigurations && getSystemService(PowerManager::class.java).isInteractive) {
            model.speaker.stop()
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) reader?.trimMemory()
    }

    private fun incoming(intent: Intent): Uri? = if (intent.action == Intent.ACTION_SEND) {
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    } else {
        intent.data
    }

    companion object {
        private const val EXTRA_NAME = "com.tbtechs.folioreader.NAME"

        fun intent(context: Context, uri: Uri, name: String? = null): Intent =
            Intent(context, ReaderActivity::class.java).setData(uri).putExtra(EXTRA_NAME, name)
    }
}
