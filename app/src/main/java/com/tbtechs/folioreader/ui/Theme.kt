package com.tbtechs.folioreader.ui

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.tbtechs.folioreader.data.ThemeChoice

private val Light = lightColorScheme(
    primary = Color(0xFF2F4BD8),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDEE1FF),
    onPrimaryContainer = Color(0xFF00105C),
    secondaryContainer = Color(0xFFDEE1FF),
    onSecondaryContainer = Color(0xFF00105C),
    background = Color(0xFFF7F7F9),
    surface = Color(0xFFF7F7F9),
    surfaceContainer = Color(0xFFEDEEF2),
    surfaceContainerLow = Color(0xFFF1F2F6),
    surfaceContainerHigh = Color(0xFFE7E8EC),
)

private val Dark = darkColorScheme(
    primary = Color(0xFFB9C3FF),
    onPrimary = Color(0xFF001E8D),
    primaryContainer = Color(0xFF1530BD),
    onPrimaryContainer = Color(0xFFDEE1FF),
    secondaryContainer = Color(0xFF333B6B),
    onSecondaryContainer = Color(0xFFDEE1FF),
    background = Color(0xFF111317),
    surface = Color(0xFF111317),
    surfaceContainer = Color(0xFF1D2025),
    surfaceContainerLow = Color(0xFF191C20),
    surfaceContainerHigh = Color(0xFF282A2F),
)

/** The colour behind the pages in the reader. */
val SurroundLight = Color(0xFFE3E4E8)
val SurroundDark = Color(0xFF17181C)

@Composable
fun isDark(choice: ThemeChoice): Boolean = when (choice) {
    ThemeChoice.SYSTEM -> isSystemInDarkTheme()
    ThemeChoice.LIGHT -> false
    ThemeChoice.DARK -> true
}

@Composable
fun FolioTheme(choice: ThemeChoice, content: @Composable () -> Unit) {
    val dark = isDark(choice)
    val activity = LocalContext.current as? ComponentActivity
    if (activity != null) {
        // Keep the status and navigation bar icons readable when the app's theme differs.
        DisposableEffect(dark) {
            val clear = android.graphics.Color.TRANSPARENT
            activity.enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.auto(clear, clear) { dark },
                navigationBarStyle = SystemBarStyle.auto(clear, clear) { dark },
            )
            onDispose {}
        }
    }
    MaterialTheme(colorScheme = if (dark) Dark else Light, content = content)
}
