// Dark-first night-sky theme. Accent #8c9cff is the default color of the Ciel service on the Plooum website.
package fr.plooum.sky.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Night = Color(0xFF070B1A)
val Panel = Color(0xFF10162B)
val PanelHigh = Color(0xFF182040)
val Line = Color(0xFF2A3358)
val TextMain = Color(0xFFE6E9F5)
val Muted = Color(0xFF9AA3C0)
val Accent = Color(0xFF8C9CFF)
val AccentSoft = Color(0x268C9CFF)
val Ok = Color(0xFF5FD49A)
val Warn = Color(0xFFF2A54A)
val Bad = Color(0xFFFF6B6B)
val InfoBlue = Color(0xFF6CC4FF)

private val Colors = darkColorScheme(
    primary = Accent,
    onPrimary = Night,
    primaryContainer = PanelHigh,
    onPrimaryContainer = TextMain,
    secondary = Accent,
    onSecondary = Night,
    background = Night,
    onBackground = TextMain,
    surface = Panel,
    onSurface = TextMain,
    surfaceVariant = PanelHigh,
    onSurfaceVariant = Muted,
    surfaceContainer = Panel,
    surfaceContainerHigh = PanelHigh,
    outline = Line,
    outlineVariant = Line,
    error = Bad,
)

@Composable
fun PlooumSkyTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = Colors, typography = Typography(), content = content)
}
