package com.tbtechs.folioreader.reader

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.tbtechs.folioreader.doc.Document
import com.tbtechs.folioreader.viewer.cleanText
import java.util.Locale
import java.util.concurrent.Executors

private const val CHUNK = 3500

/** Read aloud with the phone's text-to-speech engine, one page after another. */
class Speaker(private val context: Context) {
    var reading by mutableStateOf(false)
        private set

    /** The page being read, or -1 when reading a selection. */
    var page by mutableIntStateOf(-1)
        private set

    /** A message for the person, such as why nothing can be read. */
    var problem by mutableStateOf<String?>(null)

    private val main = Handler(Looper.getMainLooper())
    private val background = Executors.newSingleThreadExecutor()
    private var engine: TextToSpeech? = null
    private var ready = false
    private var waiting: (() -> Unit)? = null
    private var session = 0

    fun readFrom(document: Document, start: Int) {
        stop()
        reading = true
        val current = session
        withEngine { readPage(document, start, current, 0) }
    }

    fun speak(text: String) {
        stop()
        if (text.isBlank()) return
        reading = true
        val current = session
        withEngine { say(text, current, -1) }
    }

    fun stop() {
        session++
        waiting = null
        engine?.stop()
        reading = false
        page = -1
    }

    fun shutdown() {
        stop()
        engine?.shutdown()
        engine = null
        ready = false
        background.shutdown()
    }

    private fun withEngine(action: () -> Unit) {
        if (ready) {
            action()
            return
        }
        waiting = action
        if (engine != null) return
        engine = TextToSpeech(context.applicationContext) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    ready = true
                    engine?.setOnUtteranceProgressListener(progress)
                    waiting?.invoke()
                } else {
                    engine?.shutdown()
                    engine = null
                    reading = false
                    problem = "No text-to-speech engine is available on this phone."
                }
                waiting = null
            }
        }
    }

    private var source: Document? = null

    private fun readPage(document: Document, index: Int, current: Int, blankBefore: Int) {
        if (current != session) return
        if (index >= document.pageCount) {
            stop()
            return
        }
        source = document
        page = index
        background.execute {
            val text = cleanText(document.textPage(index)?.text.orEmpty()).replace('\n', ' ')
            main.post {
                if (current != session) return@post
                when {
                    text.isNotBlank() -> say(text, current, index)
                    // Several empty pages in a row usually means a scanned document.
                    blankBefore >= 4 -> {
                        stop()
                        problem = "These pages have no text to read. They may be scanned pictures."
                    }
                    else -> readPage(document, index + 1, current, blankBefore + 1)
                }
            }
        }
    }

    private fun say(text: String, current: Int, index: Int) {
        val speech = engine ?: return
        chooseLanguage(speech, text)
        val chunks = split(text)
        chunks.forEachIndexed { i, chunk ->
            val id = "$current/$index/${if (i == chunks.lastIndex) 1 else 0}"
            speech.speak(chunk, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, id)
        }
    }

    /** Hindi text needs a Hindi voice; everything else uses the phone's own language. */
    private fun chooseLanguage(speech: TextToSpeech, text: String) {
        val sample = text.take(2000).filter { it.isLetter() }
        val devanagari = sample.count { it in 'ऀ'..'ॿ' }
        val wanted = if (sample.isNotEmpty() && devanagari * 3 > sample.length) Locale("hi", "IN") else Locale.getDefault()
        if (speech.isLanguageAvailable(wanted) >= TextToSpeech.LANG_AVAILABLE) speech.language = wanted
    }

    /** Cuts long text at sentence ends so each piece is short enough for the engine. */
    private fun split(text: String): List<String> {
        val pieces = ArrayList<String>()
        var from = 0
        while (from < text.length) {
            var until = minOf(text.length, from + CHUNK)
            if (until < text.length) {
                val stop = text.lastIndexOfAny(charArrayOf('.', '!', '?', '।'), until - 1)
                val space = text.lastIndexOf(' ', until - 1)
                until = when {
                    stop > from + CHUNK / 2 -> stop + 1
                    space > from -> space + 1
                    else -> until
                }
            }
            pieces.add(text.substring(from, until))
            from = until
        }
        return pieces
    }

    private val progress = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {}

        override fun onDone(utteranceId: String?) {
            val parts = utteranceId?.split('/') ?: return
            if (parts.size != 3 || parts[2] != "1") return
            main.post {
                if (parts[0].toIntOrNull() != session) return@post
                val index = parts[1].toIntOrNull() ?: return@post
                val document = source
                if (index < 0 || document == null) stop() else readPage(document, index + 1, session, 0)
            }
        }

        @Deprecated("Deprecated in the platform class")
        override fun onError(utteranceId: String?) {
            main.post {
                if (utteranceId?.substringBefore('/')?.toIntOrNull() == session) stop()
            }
        }
    }
}
