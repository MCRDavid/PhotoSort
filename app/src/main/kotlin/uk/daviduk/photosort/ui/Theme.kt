package uk.daviduk.photosort.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val light = lightColorScheme(
    primary = Color(0xFF0F5C55), onPrimary = Color.White,
    primaryContainer = Color(0xFFCDEAE5), onPrimaryContainer = Color(0xFF06302C),
    secondary = Color(0xFF4A635F), onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCE8E5), onSecondaryContainer = Color(0xFF1C2F2C),
    tertiary = Color(0xFF7A4B12), tertiaryContainer = Color(0xFFFFE2BF), onTertiaryContainer = Color(0xFF3A2100),
    background = Color(0xFFF7F9F8), onBackground = Color(0xFF17201E),
    surface = Color(0xFFF7F9F8), onSurface = Color(0xFF17201E),
    surfaceVariant = Color(0xFFE3EAE8), onSurfaceVariant = Color(0xFF46524F),
    surfaceContainerLow = Color(0xFFFFFFFF), surfaceContainer = Color(0xFFFFFFFF), surfaceContainerHigh = Color(0xFFEDF2F0),
    surfaceContainerHighest = Color(0xFFE6EDEB), outline = Color(0xFF74817E), outlineVariant = Color(0xFFCBD5D2),
)

private val dark = darkColorScheme(
    primary = Color(0xFF8FD3C9), onPrimary = Color(0xFF00332E),
    primaryContainer = Color(0xFF134A44), onPrimaryContainer = Color(0xFFCDEAE5),
    secondary = Color(0xFFB2CCC7), onSecondary = Color(0xFF1D3531),
    secondaryContainer = Color(0xFF2B3B38), onSecondaryContainer = Color(0xFFDCE8E5),
    tertiary = Color(0xFFF2BD7D), tertiaryContainer = Color(0xFF52330A), onTertiaryContainer = Color(0xFFFFE2BF),
    background = Color(0xFF101413), onBackground = Color(0xFFE2E8E6),
    surface = Color(0xFF101413), onSurface = Color(0xFFE2E8E6),
    surfaceVariant = Color(0xFF2A3331), onSurfaceVariant = Color(0xFFB9C5C2),
    surfaceContainerLow = Color(0xFF181D1C), surfaceContainer = Color(0xFF1B2120), surfaceContainerHigh = Color(0xFF252C2A),
    surfaceContainerHighest = Color(0xFF2F3735), outline = Color(0xFF8A9794), outlineVariant = Color(0xFF3B4643),
)

@Composable
fun PhotoSortTheme(content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = if (isSystemInDarkTheme()) dark else light, content = content)
