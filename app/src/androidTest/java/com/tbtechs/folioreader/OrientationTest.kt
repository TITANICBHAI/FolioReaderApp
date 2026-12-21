package com.tbtechs.folioreader

import android.content.res.Configuration
import android.net.Uri
import android.os.ParcelFileDescriptor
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

    /** With auto-rotate off, the phone stays the way it is set here: upright, or turned onto its side. */
    private fun holdPhone(upright: Boolean) {
        shell("settings put system user_rotation ${if (upright) 0 else 1}")
        assertEquals(if (upright) "0" else "1", setting("user_rotation"))
    }

    private class Opened(val scenario: ActivityScenario<ReaderActivity>, val key: String)

    /** Opens a PDF in the reader, with the orientation already chosen for that file when [chosen] is given. */
    private fun open(name: String, chosen: ScreenOrientation?): Opened {
        val file = File(context.cacheDir, "orientation-$name")
        instrumentation.context.assets.open("basic.pdf").use { input -> file.outputStream().use { input.copyTo(it) } }
        val uri = shareableCopy(context, Uri.fromFile(file), name)
        val key = uri.toString()
        library.remove(key)
        if (chosen != null) {
            library.opened(key, name, file.length(), "PDF", 3)
            library.update(key) { it.copy(orientation = chosen) }
        }
        return Opened(ActivityScenario.launch(ReaderActivity.intent(context, uri, name)), key)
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
        assertEquals("shown ${name(got)}", name(wanted), name(got))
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
        opened.scenario.use { assertShown(opened, Configuration.ORIENTATION_PORTRAIT) }
    }

    @Test
    fun autoFollowsHowThePhoneIsHeld() {
        val upright = open("auto-upright.pdf", ScreenOrientation.AUTO)
        upright.scenario.use { assertShown(upright, Configuration.ORIENTATION_PORTRAIT) }
        holdPhone(upright = false)
        val sideways = open("auto-sideways.pdf", null)
        sideways.scenario.use { assertShown(sideways, Configuration.ORIENTATION_LANDSCAPE) }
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
        val again = open("kept.pdf", ScreenOrientation.LANDSCAPE)
        again.scenario.use { assertShown(again, Configuration.ORIENTATION_LANDSCAPE) }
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
