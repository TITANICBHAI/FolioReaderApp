package com.tbtechs.folioreader.data

import android.content.Context
import com.tbtechs.folioreader.viewer.LayoutMode
import com.tbtechs.folioreader.viewer.PageColors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ThemeChoice(val label: String) { SYSTEM("System default"), LIGHT("Light"), DARK("Dark") }

data class Settings(
    val theme: ThemeChoice = ThemeChoice.SYSTEM,
    val layout: LayoutMode = LayoutMode.CONTINUOUS,
    val pageColors: PageColors = PageColors.NORMAL,
    val keepScreenOn: Boolean = false,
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
            .apply()
    }

    private fun load() = Settings(
        theme = enumOf(preferences.getString("theme", null), ThemeChoice.SYSTEM),
        layout = enumOf(preferences.getString("layout", null), LayoutMode.CONTINUOUS),
        pageColors = enumOf(preferences.getString("colors", null), PageColors.NORMAL),
        keepScreenOn = preferences.getBoolean("keepScreenOn", false),
    )

    private inline fun <reified T : Enum<T>> enumOf(name: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == name } ?: fallback
}
