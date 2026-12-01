package com.disnana.manechan.nativeapp

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

// apps/mobile/src/lib/theme.ts is the source of truth for this Android palette.
private val LightMane = lightColorScheme(
    primary = Color(0xFF0F766E), onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE6E4), onPrimaryContainer = Color(0xFF16201F),
    background = Color(0xFFF3F7F6), onBackground = Color(0xFF16201F),
    surface = Color.White, onSurface = Color(0xFF16201F),
    surfaceVariant = Color(0xFFE4ECEA), onSurfaceVariant = Color(0xFF5B6B69),
    surfaceContainer = Color.White, surfaceContainerHigh = Color(0xFFE4ECEA),
    outline = Color(0xFF818B89), outlineVariant = Color(0xFFE4ECEA),
    secondary = Color(0xFF0759AF), error = Color(0xFFB3261E),
)
private val DarkMane = darkColorScheme(
    primary = Color(0xFF5EEAD4), onPrimary = Color(0xFF00201C),
    primaryContainer = Color(0xFF303E3B), onPrimaryContainer = Color(0xFFE6EEEC),
    background = Color(0xFF0E1413), onBackground = Color(0xFFE6EEEC),
    surface = Color(0xFF1D2724), onSurface = Color(0xFFE6EEEC),
    surfaceVariant = Color(0xFF2A3733), onSurfaceVariant = Color(0xFF9DB0AD),
    surfaceContainer = Color(0xFF1D2724), surfaceContainerHigh = Color(0xFF2A3733),
    outline = Color(0xFF788A85), outlineVariant = Color(0xFF43534D),
    secondary = Color(0xFF78B9FF), error = Color(0xFFF2B8B5),
)
private val ManeShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
internal fun maneDark(appearance: String): Boolean = when (appearance) {
    "dark" -> true
    "light" -> false
    else -> isSystemInDarkTheme()
}

@Composable
internal fun ManeTheme(dark: Boolean, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = if (dark) DarkMane else LightMane, shapes = ManeShapes, content = content)
}
