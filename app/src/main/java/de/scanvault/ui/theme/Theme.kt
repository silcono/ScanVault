package de.scanvault.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import de.scanvault.data.settings.ThemeMode

// Eigenständige Palette: ruhiges Grün als Akzent, neutrale, leicht grünstichige Flächen.
private val Green10 = Color(0xFF00210F)
private val Green30 = Color(0xFF0B5133)
private val Green40 = Color(0xFF1F7A4D)
private val Green80 = Color(0xFF8BD8AE)
private val Green90 = Color(0xFFB9F2CF)

private val Light = lightColorScheme(
    primary = Green40, onPrimary = Color.White,
    primaryContainer = Green90, onPrimaryContainer = Green10,
    secondary = Color(0xFF4E6356), onSecondary = Color.White,
    secondaryContainer = Color(0xFFD1E8D7), onSecondaryContainer = Color(0xFF0B1F14),
    tertiary = Color(0xFF3B6470), tertiaryContainer = Color(0xFFBEEAF7),
    background = Color(0xFFF7F9F6), onBackground = Color(0xFF181D1A),
    surface = Color(0xFFF7F9F6), onSurface = Color(0xFF181D1A),
    surfaceVariant = Color(0xFFDCE5DD), onSurfaceVariant = Color(0xFF404943),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF1F4F0),
    surfaceContainer = Color(0xFFEBEFEA),
    surfaceContainerHigh = Color(0xFFE5E9E4),
    surfaceContainerHighest = Color(0xFFE0E3DF),
    outline = Color(0xFF707972), outlineVariant = Color(0xFFC0C9C1),
    error = Color(0xFFBA1A1A), errorContainer = Color(0xFFFFDAD6),
)

private val Dark = darkColorScheme(
    primary = Green80, onPrimary = Color(0xFF003920),
    primaryContainer = Green30, onPrimaryContainer = Green90,
    secondary = Color(0xFFB5CCBB), onSecondary = Color(0xFF213528),
    secondaryContainer = Color(0xFF374B3E), onSecondaryContainer = Color(0xFFD1E8D7),
    tertiary = Color(0xFFA3CDDB), tertiaryContainer = Color(0xFF214C57),
    background = Color(0xFF0F1411), onBackground = Color(0xFFDFE4DF),
    surface = Color(0xFF0F1411), onSurface = Color(0xFFDFE4DF),
    surfaceVariant = Color(0xFF404943), onSurfaceVariant = Color(0xFFC0C9C1),
    surfaceContainerLowest = Color(0xFF0A0F0C),
    surfaceContainerLow = Color(0xFF171D19),
    surfaceContainer = Color(0xFF1B211D),
    surfaceContainerHigh = Color(0xFF252B27),
    surfaceContainerHighest = Color(0xFF303632),
    outline = Color(0xFF8A938C), outlineVariant = Color(0xFF404943),
    error = Color(0xFFFFB4AB), errorContainer = Color(0xFF93000A),
)

/** Statusfarben (unabhängig vom Schema gut unterscheidbar). */
object StatusColors {
    val ok = Color(0xFF2E9D5B)
    val progress = Color(0xFF2F7FC1)
    val waiting = Color(0xFF8A8F3A)
    val warn = Color(0xFFD08A12)
    val error = Color(0xFFD03A2F)
    val neutral = Color(0xFF7A847D)
}

@Composable
fun ScanVaultTheme(mode: ThemeMode, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    MaterialTheme(
        colorScheme = if (dark) Dark else Light,
        shapes = Shapes(
            small = RoundedCornerShape(10.dp),
            medium = RoundedCornerShape(16.dp),
            large = RoundedCornerShape(24.dp),
        ),
        content = content,
    )
}
