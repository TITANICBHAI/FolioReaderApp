package com.tbtechs.folioreader

import android.app.UiAutomation
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tbtechs.folioreader.data.ScreenOrientation
import com.tbtechs.folioreader.reader.ReaderActivity
import com.tbtechs.folioreader.reader.ReaderViewModel
import com.tbtechs.folioreader.reader.shareableCopy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Shows that the orientation a person picks holds whatever the phone's own auto-rotate setting says:
 * every test here runs with auto-rotate switched off, with the phone sitting upright or on its side.
 */
@RunWith(AndroidJUnit4::class)
class OrientationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val library get() = context.folio.library

    private var autoRotateBefore = "0"
    private var rotationBefore = "0"

    private fun shell(command: String): String {
        val output = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun setting(name: String) = shell("settings get system $name").trim()

    @Before
    fun switchAutoRotateOff() {
        autoRotateBefore = setting("accelerometer_rotation")
        rotationBefore = setting("user_rotation")
        shell("settings put system accelerometer_rotation 0")
        assertEquals("0", setting("accelerometer_rotation"))
        holdPhone(upright = true)
    }

    @After
    fun putSettingsBack() {
        shell("settings put system user_rotation ${rotationBefore.takeIf { it.isNotEmpty() && it != "null" } ?: "0"}")
        shell("settings put system accelerometer_rotation ${autoRotateBefore.takeIf { it.isNotEmpty() && it != "null" } ?: "0"}")
    }

    /**
     * With auto-rotate off, the phone stays the way it is set here: upright, or turned onto its side. This is what
     * the phone's own rotation switch does. On the Android 16 emulator, starting a screen has been seen to put the
     * phone back upright, so tests turn it after the file is open.
     */
    private fun holdPhone(upright: Boolean) {
        val rotation = if (upright) UiAutomation.ROTATION_FREEZE_0 else UiAutomation.ROTATION_FREEZE_90
        val wanted = if (upright) "0" else "1"
        var stored = ""
        for (attempt in 1..5) {
            assertTrue("the emulator could not be turned", instrumentation.uiAutomation.setRotation(rotation))
            instrumentation.waitForIdleSync()
            Thread.sleep(700)
            stored = setting("user_rotation")
            if (stored == wanted) {
                assertEquals("0", setting("accelerometer_rotation"))
                return
            }
            Log.i("FolioRender", "turn $attempt did not stay: wanted $wanted, the phone says $stored")
        }
        fail("the phone would not stay turned: wanted rotation $wanted, it says $stored")
    }

    private class Opened(val scenario: ActivityScenario<ReaderActivity>, val key: String)

    /** A copy of the test file [asset] called [name], at an address the reader can open. */
    private fun copyOf(asset: String, name: String): Uri {
        val file = File(context.cacheDir, "orientation-$name")
        instrumentation.context.assets.open(asset).use { input -> file.outputStream().use { input.copyTo(it) } }
        return shareableCopy(context, Uri.fromFile(file), name)
    }

    private fun launch(uri: Uri, name: String) =
        Opened(ActivityScenario.launch(ReaderActivity.intent(context, uri, name)), uri.toString())

    /** Opens a file in the reader, with the orientation already chosen for that file when [chosen] is given. */
    private fun open(name: String, chosen: ScreenOrientation?, asset: String = "basic.pdf"): Opened {
        val uri = copyOf(asset, name)
        val key = uri.toString()
        library.remove(key)
        if (chosen != null) {
            library.opened(key, name, File(context.cacheDir, "orientation-$name").length(), "PDF", 3)
            library.update(key) { it.copy(orientation = chosen) }
        }
        return launch(uri, name)
    }

    private fun orientationOf(opened: Opened): Int {
        var current = Configuration.ORIENTATION_UNDEFINED
        opened.scenario.onActivity { current = it.resources.configuration.orientation }
        return current
    }

    /** Rotation takes a moment, so wait for it rather than look once. */
    private fun waitFor(opened: Opened, wanted: Int): Int {
        val deadline = System.currentTimeMillis() + 15_000
        var current = orientationOf(opened)
        while (current != wanted && System.currentTimeMillis() < deadline) {
            Thread.sleep(200)
            current = orientationOf(opened)
        }
        return current
    }

    /** The reader records a file once it has opened it, which happens on another thread. */
    private fun waitForEntry(key: String) {
        val deadline = System.currentTimeMillis() + 15_000
        while (library.find(key) == null && System.currentTimeMillis() < deadline) Thread.sleep(100)
        assertNotNull("the file was not recorded in the library", library.find(key))
    }

    private fun name(orientation: Int) = when (orientation) {
        Configuration.ORIENTATION_PORTRAIT -> "portrait"
        Configuration.ORIENTATION_LANDSCAPE -> "landscape"
        else -> "undefined ($orientation)"
    }

    private fun assertShown(opened: Opened, wanted: Int) {
        val got = waitFor(opened, wanted)
        if (got == wanted) return
        var asked = 0
        opened.scenario.onActivity { asked = it.requestedOrientation }
        val system = shell("dumpsys window displays").lineSequence().map { it.trim() }
            .filter { "otation" in it }.take(14).joinToString(" | ")
        fail("shown ${name(got)}, wanted ${name(wanted)}; the reader asked for $asked; the system says: $system")
    }

    @Test
    fun landscapeStaysLandscapeEvenThoughThePhoneIsUprightAndAutoRotateIsOff() {
        val opened = open("landscape.pdf", ScreenOrientation.LANDSCAPE)
        opened.scenario.use { assertShown(opened, Configuration.ORIENTATION_LANDSCAPE) }
    }

    @Test
    fun portraitStaysPortraitEvenThoughThePhoneIsOnItsSideAndAutoRotateIsOff() {
        holdPhone(upright = false)
        val opened = open("portrait.pdf", ScreenOrientation.PORTRAIT)
        opened.scenario.use {
            assertShown(opened, Configuration.ORIENTATION_PORTRAIT)
            holdPhone(upright = false)
            assertShown(opened, Configuration.ORIENTATION_PORTRAIT)
            assertEquals("the phone was not on its side", "1", setting("user_rotation"))
        }
    }

    @Test
    fun autoFollowsHowThePhoneIsHeld() {
        val opened = open("auto.pdf", ScreenOrientation.AUTO)
        opened.scenario.use {
            assertShown(opened, Configuration.ORIENTATION_PORTRAIT)
            holdPhone(upright = false)
            assertShown(opened, Configuration.ORIENTATION_LANDSCAPE)
            holdPhone(upright = true)
            assertShown(opened, Configuration.ORIENTATION_PORTRAIT)
        }
        // A file with no choice of its own asks the system for nothing, so it follows the phone too.
        holdPhone(upright = false)
        val unchosen = open("auto-unchosen.pdf", null)
        unchosen.scenario.use {
            Log.i("FolioRender", "after opening sideways the phone says rotation ${setting("user_rotation")}")
            unchosen.scenario.onActivity {
                assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, it.requestedOrientation)
            }
            holdPhone(upright = false)
            assertShown(unchosen, Configuration.ORIENTATION_LANDSCAPE)
        }
    }

    @Test
    fun theChoiceMadeInTheReaderIsKeptForThatFile() {
        val first = open("kept.pdf", null)
        first.scenario.use { scenario ->
            assertShown(first, Configuration.ORIENTATION_PORTRAIT)
            waitForEntry(first.key)
            scenario.onActivity {
                assertEquals(ScreenOrientation.AUTO, ViewModelProvider(it)[ReaderViewModel::class.java].orientation)
                ViewModelProvider(it)[ReaderViewModel::class.java].chooseOrientation(ScreenOrientation.LANDSCAPE)
            }
            assertEquals(ScreenOrientation.LANDSCAPE, library.find(first.key)?.orientation)
        }
        // Opened again with nothing set up in between: the choice must come from what the reader kept.
        val again = launch(Uri.parse(first.key), "kept.pdf")
        again.scenario.use { assertShown(again, Configuration.ORIENTATION_LANDSCAPE) }
    }

    @Test
    fun theSidewaysSuggestionChoosesNothingForTheFile() {
        val store = context.folio.settings
        val before = store.settings.value
        try {
            store.update { it.copy(orientation = ScreenOrientation.AUTO, sidewaysHintShown = false) }
            val opened = open("hint.pptx", null, "basic.pptx")
            opened.scenario.use {
                val deadline = System.currentTimeMillis() + 15_000
                while (!store.settings.value.sidewaysHintShown && System.currentTimeMillis() < deadline) Thread.sleep(100)
                assertTrue("sideways was never suggested", store.settings.value.sidewaysHintShown)
                waitForEntry(opened.key)
                assertNull(library.find(opened.key)?.orientation)
            }
        } finally {
            store.update { it.copy(orientation = before.orientation, sidewaysHintShown = before.sidewaysHintShown) }
        }
    }

    @Test
    fun aFileWithNoChoiceUsesTheDefaultFromSettings() {
        val store = context.folio.settings
        val before = store.settings.value.orientation
        try {
            store.update { it.copy(orientation = ScreenOrientation.LANDSCAPE) }
            val opened = open("default.pdf", null)
            opened.scenario.use { assertShown(opened, Configuration.ORIENTATION_LANDSCAPE) }
            assertNull(library.find(opened.key)?.orientation)
        } finally {
            store.update { it.copy(orientation = before) }
        }
    }
}
