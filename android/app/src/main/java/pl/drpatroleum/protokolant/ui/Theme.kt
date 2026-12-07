package pl.drpatroleum.protokolant.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Navy = Color(0xFF1F3A5F)
val Accent = Color(0xFFE0703A)
val Paper = Color(0xFFF7F4EE)
val PaperDark = Color(0xFFEDE7DC)
val Ink = Color(0xFF1B1B1B)
val Muted = Color(0xFF6B6B6B)
val Danger = Color(0xFFB3261E)
val Ok = Color(0xFF2E7D32)

private val colors = lightColorScheme(
    primary = Navy,
    onPrimary = Color.White,
    secondary = Accent,
    onSecondary = Color.White,
    tertiary = Accent,
    background = Paper,
    onBackground = Ink,
    surface = Paper,
    onSurface = Ink,
    surfaceVariant = PaperDark,
    onSurfaceVariant = Muted,
    surfaceContainer = Color(0xFFF1ECE3),
    surfaceContainerHigh = Color(0xFFEDE7DC),
    surfaceContainerLow = Color(0xFFFFFCF7),
    error = Danger,
)

@Composable
fun ProtokolantTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = colors, content = content)
}
