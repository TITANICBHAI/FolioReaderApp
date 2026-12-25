package com.tbtechs.folioreader.data

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import com.tbtechs.folioreader.viewer.LayoutMode
import com.tbtechs.folioreader.viewer.PageColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ThemeChoice(val label: String) { SYSTEM("System default"), LIGHT("Light"), DARK("Dark") }

/**
 * How the screen is held while reading. [AUTO] does what the phone's own auto-rotate setting says. The other two
 * hold the screen that way even when auto-rotate is off, and still turn over to the opposite side when the
 * phone is turned upside down (the "sensor" kinds of lock, which ignore the phone's rotation lock).
 */
enum class ScreenOrientation(val label: String, val flag: Int) {
    AUTO("Auto", ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED),
    PORTRAIT("Portrait", ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT),
    LANDSCAPE("Landscape", ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);

    companion object {
        fun of(name: String?): ScreenOrientation? = entries.firstOrNull { it.name == name }
    }
}

/** Android 16 ignores orientation locks on large screens (600 dp and wider), so the choice would do nothing there. */
fun orientationChoiceApplies(context: Context): Boolean =
    Build.VERSION.SDK_INT < 36 || context.resources.configuration.smallestScreenWidthDp < 600

data class Settings(
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val layout: LayoutMode = LayoutMode.CONTINUOUS,
    val pageColors: PageColors = PageColors.NORMAL,
    val keepScreenOn: Boolean = false,
    /** For files that have no choice of their own. */
    val orientation: ScreenOrientation = ScreenOrientation.AUTO,
    /** Set once the reader has suggested turning a slide show sideways, so that it never asks again. */
    val sidewaysHintShown: Boolean = false,
)

class SettingsStore(context: Context) {
    private val preferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(load())

    val settings: StateFlow<Settings> get() = state

    fun update(change: (Settings) -> Settings) {
        val next = change(state.value)
        state.value = next
        preferences.edit()
            .putString("theme", next.theme.name)
            .putString("layout", next.layout.name)
            .putString("colors", next.pageColors.name)
            .putBoolean("keepScreenOn", next.keepScreenOn)
            .putString("orientation", next.orientation.name)
            .putBoolean("sidewaysHintShown", next.sidewaysHintShown)
            .apply()
    }

    private fun load() = Settings(
        theme = enumOf(preferences.getString("theme", null), ThemeChoice.SYSTEM),
        layout = enumOf(preferences.getString("layout", null), LayoutMode.CONTINUOUS),
        pageColors = enumOf(preferences.getString("colors", null), PageColors.NORMAL),
        keepScreenOn = preferences.getBoolean("keepScreenOn", false),
        orientation = enumOf(preferences.getString("orientation", null), ScreenOrientation.AUTO),
        sidewaysHintShown = preferences.getBoolean("sidewaysHintShown", false),
    )

    private inline fun <reified T : Enum<T>> enumOf(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback
}
